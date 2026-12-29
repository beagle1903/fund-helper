package com.burha.fundhelper.data

import com.burha.fundhelper.data.local.FollowDao
import com.burha.fundhelper.data.local.FollowEntity
import com.burha.fundhelper.data.local.SnapshotDao
import com.burha.fundhelper.data.local.SnapshotMapper
import com.burha.fundhelper.data.tefas.TefasClient
import com.burha.fundhelper.data.tefas.TefasFetchException
import com.burha.fundhelper.domain.Clock
import com.burha.fundhelper.domain.ExplanationMapper
import com.burha.fundhelper.domain.FundSnapshot
import com.burha.fundhelper.domain.ReturnKeys
import com.burha.fundhelper.domain.foldForSearch
import com.burha.fundhelper.domain.percentChange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.measureTimeMillis

data class WatchlistRow(
    val code: String,
    val name: String?,
    val price: Double?,
    val headlinePeriod: String?,
    val headlineReturn: Double?,
    val fetchedAt: Long?,
    val payChangePct: Double?,
    val investorChangePct: Double?,
)

data class FundDetail(
    val snapshot: FundSnapshot,
    val explanation: String,
    val isFollowed: Boolean,
)

sealed class SearchOutcome {
    data object EmptyQuery : SearchOutcome()
    data class Success(val matches: List<FundSnapshot>) : SearchOutcome()
    data class Failure(val message: String) : SearchOutcome()
}

@Singleton
class FundRepository @Inject constructor(
    private val followDao: FollowDao,
    private val snapshotDao: SnapshotDao,
    private val tefas: TefasClient,
    private val clock: Clock,
    private val followBackup: FollowBackup,
    private val events: AppEventLog,
) {
    private var catalogMemory: List<FundSnapshot>? = null
    private val refreshMutex = Mutex()

    /**
     * Held around each read-merge-upsert of snapshots, because an upsert replaces the whole row.
     * Never hold it during a TEFAS call. [refreshFollowed] takes it inside [refreshMutex]; never
     * take [refreshMutex] while holding this one.
     */
    private val snapshotWriteMutex = Mutex()
    @Volatile private var lastRefresh: LastRefresh? = null

    fun observeWatchlist(): Flow<List<WatchlistRow>> = followDao.observeFollowed().map { rows ->
        rows.map { followed ->
            val snapshot = followed.snapshot?.let(SnapshotMapper::toDomain)
            val headline = snapshot?.returns?.let(ReturnKeys::headline)
            WatchlistRow(
                code = followed.follow.code,
                name = snapshot?.name,
                price = snapshot?.price,
                headlinePeriod = headline?.first,
                headlineReturn = headline?.second,
                fetchedAt = snapshot?.fetchedAt,
                payChangePct = percentChange(snapshot?.payCount, snapshot?.prevPayCount),
                investorChangePct = percentChange(snapshot?.investorCount, snapshot?.prevInvestorCount),
            )
        }
    }

    fun observeFund(code: String): Flow<FundDetail?> = combine(
        snapshotDao.observe(code),
        followDao.observeFollowed(),
    ) { entity, followed ->
        val snapshot = entity?.let(SnapshotMapper::toDomain) ?: return@combine null
        FundDetail(
            snapshot = snapshot,
            explanation = ExplanationMapper.explain(snapshot),
            isFollowed = followed.any { it.follow.code == code },
        )
    }

    /**
     * Makes sure Room has a row for [code], so [observeFund] can show a fund opened from search.
     * TEFAS is asked only when there is neither a stored row nor a catalog in memory. A stored
     * `fetchedAt` is kept: the catalog brings no price, so it must not look freshly fetched.
     */
    suspend fun ensureSnapshot(code: String) {
        if (catalogMemory == null && snapshotDao.get(code) != null) return
        val listing = try {
            loadCatalog(refetch = false).firstOrNull { it.code == code }
        } catch (_: TefasFetchException) {
            null // Already logged by loadCatalog; without a row, detail shows its not-found state.
        } ?: return
        snapshotWriteMutex.withLock {
            // Read after the load: a refresh may have stored a priced row in the meantime.
            val stored = snapshotDao.get(code)?.let(SnapshotMapper::toDomain)
            val merged = listing.mergedForDisplay(stored, clock.nowMillis())
            if (merged != stored) snapshotDao.upsertAll(listOf(SnapshotMapper.toEntity(merged)))
        }
    }

    suspend fun follow(code: String) {
        followDao.insert(FollowEntity(code))
        events.append(AppEventLevel.Info, AppEventKind.FollowAdded, detail = code)
        persistBackup()
        // Never a TEFAS call of its own: without a catalog, the next refresh writes the row.
        if (catalogMemory != null) ensureSnapshot(code)
    }

    suspend fun unfollow(code: String) {
        followDao.delete(code)
        events.append(AppEventLevel.Info, AppEventKind.FollowRemoved, detail = code)
        persistBackup()
    }

    suspend fun clearFollows() {
        followDao.deleteAll()
        events.append(AppEventLevel.Info, AppEventKind.FollowsCleared)
        persistBackup()
    }

    suspend fun followAll(codes: List<String>) {
        if (codes.isEmpty()) return
        try {
            val catalog = loadCatalog(refetch = false)
            val byCode = catalog.associateBy { it.code.uppercase(Locale.ROOT) }
            val resolved = codes.mapNotNull { token ->
                byCode[token.uppercase(Locale.ROOT)]
            }.distinctBy { it.code }
            if (resolved.isEmpty()) {
                events.append(AppEventLevel.Info, AppEventKind.FollowAll, count = 0)
                return
            }
            val now = clock.nowMillis()
            resolved.forEach { fund -> followDao.insert(FollowEntity(fund.code)) }
            snapshotWriteMutex.withLock {
                val merged = resolved.map { listing ->
                    val previous = snapshotDao.get(listing.code)?.let(SnapshotMapper::toDomain)
                    listing.copy(
                        price = listing.price ?: previous?.price,
                        priceDate = listing.priceDate ?: previous?.priceDate,
                        name = listing.name.takeIf { it.isNotBlank() } ?: previous?.name ?: listing.name,
                        fundType = listing.fundType ?: previous?.fundType,
                        risk = listing.risk ?: previous?.risk,
                        returns = listing.returns.takeIf { it.isNotEmpty() } ?: previous?.returns ?: listing.returns,
                        fetchedAt = now,
                    ).keepingPriceWindow(previous)
                }
                snapshotDao.upsertAll(merged.map(SnapshotMapper::toEntity))
            }
            events.append(
                AppEventLevel.Info,
                AppEventKind.FollowAll,
                detail = resolved.joinToString(", ") { it.code },
                count = resolved.size,
            )
            persistBackup()
        } catch (_: TefasFetchException) {
            // Unknown-or-failed codes are skipped; do not wipe; do not throw.
        }
    }

    suspend fun restoreFollowsIfNeeded() {
        if (followDao.getCodes().isNotEmpty()) return
        val codes = try {
            FollowBackupCodec.normalize(followBackup.readCodes())
        } catch (e: Exception) {
            events.append(AppEventLevel.Error, AppEventKind.BackupReadFailed, detail = e.message)
            return
        }
        if (codes.isEmpty()) return
        codes.forEach { code -> followDao.insert(FollowEntity(code)) }
        events.append(AppEventLevel.Info, AppEventKind.BackupRestored, count = codes.size)
        persistBackup()
    }

    suspend fun search(query: String, refetchCatalog: Boolean = false): SearchOutcome {
        val needle = query.trim()
        if (needle.isEmpty()) return SearchOutcome.EmptyQuery
        return try {
            val catalog = loadCatalog(refetchCatalog)
            val matches = catalog.filter { fund -> matchesQuery(fund, needle) }
            val merged = if (matches.isEmpty()) {
                emptyList()
            } else {
                val now = clock.nowMillis()
                val previousByCode = snapshotDao.getByCodes(matches.map { it.code })
                    .associateBy { it.code }
                matches.map { match ->
                    val previous = previousByCode[match.code]?.let(SnapshotMapper::toDomain)
                    match.mergedForDisplay(previous, now)
                }
            }
            events.append(
                AppEventLevel.Info,
                AppEventKind.SearchOk,
                detail = needle,
                count = matches.size,
            )
            SearchOutcome.Success(merged)
        } catch (e: TefasFetchException) {
            events.append(
                AppEventLevel.Error,
                AppEventKind.SearchFailed,
                detail = e.message ?: "TEFAS",
            )
            SearchOutcome.Failure(e.message ?: "TEFAS")
        }
    }

    suspend fun refreshFollowed(force: Boolean): Result<Unit> = refreshMutex.withLock {
        restoreFollowsIfNeeded()
        val codes = followDao.getCodes()
        if (codes.isEmpty()) return@withLock Result.success(Unit)
        val now = clock.nowMillis()
        val cached = lastRefresh
        if (!force && cached != null && cached.covers(codes, now)) {
            events.append(AppEventLevel.Info, AppEventKind.TefasRefreshSkipped)
            return@withLock cached.result
        }
        val result = try {
            val catalog = loadCatalog(refetch = true).associateBy { it.code }
            var prices: Map<String, FundSnapshot> = emptyMap()
            try {
                var priceRows: List<FundSnapshot> = emptyList()
                val durationMs = measureTimeMillis {
                    priceRows = tefas.fetchLatestYatPrices()
                }
                prices = priceRows.associateBy { it.code }
                events.append(
                    AppEventLevel.Info,
                    AppEventKind.TefasPricesOk,
                    count = priceRows.size,
                    durationMs = durationMs,
                )
            } catch (e: TefasFetchException) {
                events.append(
                    AppEventLevel.Error,
                    AppEventKind.TefasPricesError,
                    detail = e.message,
                )
                throw e
            }
            snapshotWriteMutex.withLock {
                val merged = codes.mapNotNull { code ->
                    val listing = catalog[code]
                    val priceRow = prices[code]
                    val previous = snapshotDao.get(code)?.let(SnapshotMapper::toDomain)
                    val base = listing ?: previous ?: priceRow ?: return@mapNotNull null
                    val catalogMerged = base.copy(
                        name = listing?.name?.takeIf { it.isNotBlank() } ?: base.name,
                        fundType = listing?.fundType ?: base.fundType,
                        risk = listing?.risk ?: base.risk,
                        returns = listing?.returns?.takeIf { it.isNotEmpty() } ?: base.returns,
                    )
                    val withWindow = if (priceRow != null) {
                        catalogMerged.replacingPriceWindow(priceRow)
                    } else {
                        catalogMerged.keepingPriceWindow(previous)
                    }
                    withWindow.copy(fetchedAt = now)
                }
                snapshotDao.upsertAll(merged.map(SnapshotMapper::toEntity))
            }
            Result.success(Unit)
        } catch (e: TefasFetchException) {
            Result.failure(e)
        }
        // Stamp when the refresh finished, not when it started: a slow failure (OkHttp
        // times out after 30 s) must still be shared with callers queued on the mutex.
        lastRefresh = LastRefresh(result, clock.nowMillis(), codes.toSet())
        result
    }

    private class LastRefresh(
        val result: Result<Unit>,
        val atMillis: Long,
        val codes: Set<String>,
    ) {
        /**
         * A success stands in for five minutes, but only for the codes it fetched, so a fund
         * followed since then still gets its price. A failure stands in only long enough for
         * overlapping callers to share it; after that the next caller tries TEFAS again.
         */
        fun covers(followed: List<String>, now: Long): Boolean {
            val age = now - atMillis
            return if (result.isSuccess) {
                age < FIVE_MINUTES_MS && codes.containsAll(followed)
            } else {
                age < FAILURE_DEDUPE_MS
            }
        }
    }

    private suspend fun loadCatalog(refetch: Boolean): List<FundSnapshot> {
        val cached = catalogMemory
        if (!refetch && cached != null) return cached
        return try {
            var fresh: List<FundSnapshot> = emptyList()
            val durationMs = measureTimeMillis {
                fresh = tefas.fetchYatCatalog()
            }
            catalogMemory = fresh
            events.append(
                AppEventLevel.Info,
                AppEventKind.TefasCatalogOk,
                count = fresh.size,
                durationMs = durationMs,
            )
            fresh
        } catch (e: TefasFetchException) {
            events.append(
                AppEventLevel.Error,
                AppEventKind.TefasCatalogError,
                detail = e.message,
            )
            throw e
        }
    }

    private suspend fun persistBackup() {
        try {
            followBackup.writeCodes(followDao.getCodes())
        } catch (e: Exception) {
            events.append(AppEventLevel.Error, AppEventKind.BackupWriteFailed, detail = e.message)
            // Room is the live list; a backup miss must not roll back follows.
        }
    }

    private fun matchesQuery(fund: FundSnapshot, raw: String): Boolean {
        val q = foldForSearch(raw)
        val code = foldForSearch(fund.code)
        val name = foldForSearch(fund.name)
        return code.startsWith(q) || name.contains(q)
    }

    private companion object {
        const val FIVE_MINUTES_MS = 5 * 60 * 1000L
        const val FAILURE_DEDUPE_MS = 10 * 1000L
    }
}

private fun FundSnapshot.replacingPriceWindow(from: FundSnapshot) = copy(
    returns = (returns - ReturnKeys.D1) + from.returns,
    price = from.price,
    priceDate = from.priceDate,
    payCount = from.payCount,
    prevPayCount = from.prevPayCount,
    investorCount = from.investorCount,
    prevInvestorCount = from.prevInvestorCount,
)

private fun FundSnapshot.mergedForDisplay(stored: FundSnapshot?, now: Long) =
    copy(fetchedAt = stored?.fetchedAt ?: now).keepingPriceWindow(stored)

private fun FundSnapshot.keepingPriceWindow(from: FundSnapshot?) = copy(
    returns = from?.returns?.get(ReturnKeys.D1)
        ?.let { mapOf(ReturnKeys.D1 to it) + returns }
        ?: returns,
    price = price ?: from?.price,
    priceDate = priceDate ?: from?.priceDate,
    payCount = payCount ?: from?.payCount,
    prevPayCount = prevPayCount ?: from?.prevPayCount,
    investorCount = investorCount ?: from?.investorCount,
    prevInvestorCount = prevInvestorCount ?: from?.prevInvestorCount,
)