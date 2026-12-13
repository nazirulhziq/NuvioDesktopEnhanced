package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.nuvio
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.nuvio.app.features.livetv.LiveTvUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@OptIn(ExperimentalTestApi::class)
class LiveTvAndWatchDashboardTest {
    @Test
    fun watchSettingsOpensLiveTvSourcesWithoutAPlaylist() = runDesktopComposeUiTest(width = 1024, height = 800) {
        var page by mutableStateOf(SettingsPage.Root)
        setContent {
            NuvioTheme(desktopUiScale = 1f) {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (page == SettingsPage.Root) {
                        settingsRootContent(isTablet = true, onPageClick = { page = it }, category = SettingsCategory.Watch)
                    } else if (page == SettingsPage.LiveTv) {
                        liveTvSettingsContent(isTablet = true, uiState = LiveTvUiState())
                    }
                }
            }
        }
        onNodeWithText("Live TV", substring = false).assertIsDisplayed().performClick()
        onNodeWithText("Live TV add-on sources", substring = false, ignoreCase = true).assertIsDisplayed()
        runOnIdle { assertEquals(SettingsPage.LiveTv, page) }
    }

    @Test
    fun dashboardShowsHistoryAndOverviewTogetherUsingThemeTextColor() =
        runDesktopComposeUiTest(width = 1024, height = 1000) {
            var expected = Color.Unspecified
            val stats = aggregateHistory(listOf(HistoryRecord("movie", "tt0000000", "Dashboard fixture", completed = true)))
            setContent {
                NuvioTheme(desktopUiScale = 1f) {
                    expected = MaterialTheme.nuvio.colors.textPrimary
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        WatchStatsDashboardBody(stats, isTablet = true)
                    }
                }
            }
            onNodeWithText("Overview", ignoreCase = true).assertIsDisplayed()
            onNodeWithText("Recent history", ignoreCase = true).assertIsDisplayed()
            val title = onNodeWithText("Dashboard fixture", substring = false)
            title.assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { query -> query(layouts) }
            assertEquals(expected, layouts.single().layoutInput.style.color)
            assertNotEquals(Color.Black, expected)
        }
}
