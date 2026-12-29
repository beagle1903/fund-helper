package com.burha.fundhelper.fakes

import com.burha.fundhelper.data.local.SnapshotDao
import com.burha.fundhelper.data.local.SnapshotEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeSnapshotDao : SnapshotDao {
    private val rows = MutableStateFlow<Map<String, SnapshotEntity>>(emptyMap())

    var getCalls: Int = 0
        private set
    var getByCodesCalls: Int = 0
        private set

    var rowsWritten: Int = 0
        private set

    /** Makes the next [get] return what it read only after this delay, then resets to 0. */
    var nextGetHoldMs: Long = 0L

    fun observeAll(): Flow<Map<String, SnapshotEntity>> = rows

    override suspend fun upsertAll(entities: List<SnapshotEntity>) {
        rowsWritten += entities.size
        rows.value = rows.value + entities.associateBy { it.code }
    }

    override fun observe(code: String): Flow<SnapshotEntity?> =
        rows.map { it[code] }

    override suspend fun get(code: String): SnapshotEntity? {
        getCalls += 1
        val row = rows.value[code]
        val holdMs = nextGetHoldMs
        nextGetHoldMs = 0L
        if (holdMs > 0L) delay(holdMs)
        return row
    }

    override suspend fun getByCodes(codes: List<String>): List<SnapshotEntity> {
        getByCodesCalls += 1
        val byCode = rows.value
        return codes.mapNotNull { byCode[it] }
    }
}
