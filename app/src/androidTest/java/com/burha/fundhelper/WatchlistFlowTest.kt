package com.burha.fundhelper

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.burha.fundhelper.domain.ReturnKeys
import com.burha.fundhelper.fakes.InstrumentedFakeTefasClient
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class WatchlistFlowTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var tefas: InstrumentedFakeTefasClient

    private fun str(id: Int) = compose.activity.getString(id)

    @Test
    fun empty_watchlist_shows_empty_state() {
        compose.waitUntilAtLeastOneExists(hasText(str(R.string.watchlist_empty_title)), TIMEOUT_MS)
    }

    @Test
    fun search_then_follow_adds_fund_to_watchlist() {
        compose.onNodeWithText(str(R.string.watchlist_empty_cta)).performClick()

        compose.onNodeWithText(str(R.string.search_hint)).performTextInput("altın")
        compose.onNodeWithText(str(R.string.search_action)).performClick()

        compose.waitUntilAtLeastOneExists(hasText("AAA"), TIMEOUT_MS)
        compose.onAllNodesWithContentDescription(str(R.string.follow))[0].performClick()
        compose.waitUntilAtLeastOneExists(hasContentDescription(str(R.string.unfollow)), TIMEOUT_MS)

        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

        compose.waitUntilAtLeastOneExists(hasText("Test Altın Fonu"), TIMEOUT_MS)
    }

    @Test
    fun detail_lists_one_day_and_year_to_date_returns() {
        hiltRule.inject()
        val fund = InstrumentedFakeTefasClient.fund("AAA", "Test Altın Fonu", 1.5)
        tefas.catalog = listOf(fund.copy(returns = mapOf(ReturnKeys.M1 to 1.5, ReturnKeys.YTD to 8.0)))
        tefas.prices = listOf(fund.copy(returns = mapOf(ReturnKeys.D1 to 4.0)))

        compose.onNodeWithText(str(R.string.watchlist_empty_cta)).performClick()
        compose.onNodeWithText(str(R.string.search_hint)).performTextInput("altın")
        compose.onNodeWithText(str(R.string.search_action)).performClick()
        compose.waitUntilAtLeastOneExists(hasText("AAA"), TIMEOUT_MS)
        compose.onAllNodesWithContentDescription(str(R.string.follow))[0].performClick()
        compose.waitUntilAtLeastOneExists(hasContentDescription(str(R.string.unfollow)), TIMEOUT_MS)
        compose.onNodeWithText("Test Altın Fonu").performClick()

        compose.waitUntilAtLeastOneExists(hasText("1 gün 4%"), TIMEOUT_MS)
        compose.onNodeWithText("1 ay 1,5%").assertIsDisplayed()
        compose.onNodeWithText("Yılbaşından beri 8%").assertIsDisplayed()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
