package com.burha.fundhelper.ui.detail

import androidx.lifecycle.SavedStateHandle
import com.burha.fundhelper.data.AppEventLog
import com.burha.fundhelper.data.FundRepository
import com.burha.fundhelper.data.local.SnapshotMapper
import com.burha.fundhelper.domain.FundKind
import com.burha.fundhelper.domain.FundSnapshot
import com.burha.fundhelper.domain.ReturnKeys
import com.burha.fundhelper.fakes.FakeClock
import com.burha.fundhelper.fakes.FakeFollowBackup
import com.burha.fundhelper.fakes.FakeFollowDao
import com.burha.fundhelper.fakes.FakeSnapshotDao
import com.burha.fundhelper.fakes.FakeTefasClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelTest {

    private val aak = FundSnapshot(
        code = "AAK",
        name = "ATA PORTFÖY ÇOKLU VARLIK DEĞİŞKEN FON",
        kind = FundKind.YAT,
        price = null,
        priceDate = null,
        returns = mapOf(ReturnKeys.M1 to 1.25),
        fundType = "Değişken Şemsiye Fonu",
        risk = "4",
        fees = emptyList(),
        fetchedAt = 0L,
    )
    private val aal = aak.copy(code = "AAL", name = "ATA PORTFÖY PARA PİYASASI (TL) FONU")

    private val snapshots = FakeSnapshotDao()
    private val tefas = FakeTefasClient(catalog = listOf(aak, aal))
    private val clock = FakeClock()
    private val funds = FundRepository(
        FakeFollowDao(snapshots), snapshots, tefas, clock, FakeFollowBackup(), AppEventLog(clock),
    )

    private fun viewModel(code: String) =
        DetailViewModel(SavedStateHandle(mapOf("fundCode" to code)), funds)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun unfollowed_search_result_is_shown_and_writes_one_row() = runTest {
        funds.search("ata")
        assertEquals(0, snapshots.rowsWritten)
        val state = viewModel("AAK").state.value
        assertTrue(state.loaded)
        assertEquals(aak.name, state.detail?.snapshot?.name)
        assertEquals(false, state.detail?.isFollowed)
        assertEquals(1, snapshots.rowsWritten)
        assertEquals(1, tefas.catalogCalls)
    }

    @Test
    fun catalog_failure_without_stored_row_shows_not_found() = runTest {
        tefas.failCatalog = true
        val state = viewModel("AAK").state.value
        assertTrue(state.loaded)
        assertNull(state.detail)
        assertFalse(state.showError)
        assertEquals(0, snapshots.rowsWritten)
    }

    @Test
    fun stored_row_is_shown_without_a_tefas_call() = runTest {
        snapshots.upsertAll(listOf(SnapshotMapper.toEntity(aak)))
        val state = viewModel("AAK").state.value
        assertEquals(aak.name, state.detail?.snapshot?.name)
        assertEquals(0, tefas.catalogCalls)
    }
}
