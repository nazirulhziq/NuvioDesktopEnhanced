package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.profiles.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class StatsTab(val label: StringResource) {
    Overview(Res.string.stats_overview),
    Series(Res.string.stats_series),
    History(Res.string.stats_history),
}

internal fun LazyListScope.watchStatsContent(isTablet: Boolean) {
    item {
        val auth by AuthRepository.state.collectAsStateWithLifecycle()
        val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
        val user = auth as? AuthState.Authenticated
        val profile = profiles.activeProfile?.takeIf { user != null && user.userId.isNotBlank() && it.userId == user.userId }
        if (profile == null) {
            Text(stringResource(when (auth) {
                AuthState.Loading -> Res.string.account_checking_login
                AuthState.Unauthenticated -> Res.string.stats_signed_out
                else -> Res.string.stats_no_profile
            }), modifier = Modifier.padding(16.dp))
        } else key(profile.userId, profile.profileIndex) { ProfileDashboard(profile, isTablet) }
    }
}

@Composable
private fun ProfileDashboard(profile: NuvioProfile, isTablet: Boolean) {
    val avatars by AvatarRepository.avatars.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { AvatarRepository.fetchAvatars() }
    var tab by rememberSaveable { mutableStateOf(StatsTab.Overview.ordinal) }
    var refresh by remember { mutableIntStateOf(0) }
    var stats by remember(refresh) { mutableStateOf<ProfileWatchStats?>(null) }
    var failed by remember(refresh) { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        try {
            stats = withContext(Dispatchers.Default) { savedProfileHistory(profile.profileIndex) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (isTablet) 18.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActiveProfileMiniAvatar(profile, avatars, selected = false, size = 88)
            Text(profile.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        }
        TabRow(selectedTabIndex = tab) {
            StatsTab.entries.forEachIndexed { index, destination ->
                Tab(selected = tab == index, onClick = { tab = index }, text = {
                    Text(stringResource(destination.label), maxLines = 1)
                })
            }
        }
        val snapshot = stats
        when {
            failed -> Text(stringResource(Res.string.stats_unavailable))
            snapshot == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            snapshot.items.isEmpty() -> Text(stringResource(Res.string.stats_empty))
            StatsTab.entries[tab] == StatsTab.History -> RecentHistory(snapshot, isTablet)
            StatsTab.entries[tab] == StatsTab.Series -> SeriesActivity(snapshot, isTablet)
            else -> ActivityOverview(snapshot)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = failed || snapshot != null, onClick = { refresh++ }) {
                Text(stringResource(Res.string.stats_refresh))
            }
        }
    }
}

@Composable
private fun ActivityOverview(snapshot: ProfileWatchStats) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(
            Res.string.stats_titles to snapshot.titles,
            Res.string.stats_movies to snapshot.movies,
            Res.string.stats_series to snapshot.series,
            Res.string.stats_episodes to snapshot.episodes,
            Res.string.stats_in_progress to snapshot.inProgress,
            Res.string.stats_completed to snapshot.completed,
        ).chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, count) ->
                    Card(Modifier.weight(1f)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(count.toString(), style = MaterialTheme.typography.headlineMedium)
                            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        Text(stringResource(Res.string.stats_scope), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SeriesActivity(snapshot: ProfileWatchStats, isTablet: Boolean) {
    val series = remember(snapshot) { snapshot.seriesActivity }
    if (series.isEmpty()) {
        Text(stringResource(Res.string.stats_no_series))
        return
    }
    SettingsSection(stringResource(Res.string.stats_top_series), isTablet) {
        SettingsGroup(isTablet = isTablet) {
            series.take(8).forEach { show ->
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(show.name.ifBlank { stringResource(Res.string.stats_untitled) }, Modifier.weight(1f))
                    Text(stringResource(Res.string.stats_episode_count, show.episodes), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    val sample = remember(snapshot) { snapshot.items.filter { it.type == "series" }.distinctBy { it.id }.take(12) }
    var genres by remember(sample) { mutableStateOf<List<Pair<String, Int>>?>(null) }
    var matched by remember(sample) { mutableIntStateOf(0) }
    LaunchedEffect(sample) {
        val labels = mutableMapOf<String, String>()
        val counts = mutableMapOf<String, Int>()
        var found = 0
        withTimeoutOrNull(12_000) {
            for (show in sample) {
                val details = MetaDetailsRepository.peek("series", show.id) ?: try {
                    withTimeoutOrNull(1_500) { MetaDetailsRepository.fetch("series", show.id, cacheResult = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val available = details?.genres.orEmpty().map(String::trim).filter(String::isNotBlank)
                    .distinctBy(String::lowercase)
                if (available.isNotEmpty()) found++
                for (label in available) {
                    val key = label.lowercase()
                    labels.getOrPut(key) { label }
                    counts[key] = (counts[key] ?: 0) + 1
                }
            }
        }
        matched = found
        genres = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5).map { labels.getValue(it.key) to it.value }
    }
    SettingsSection(stringResource(Res.string.stats_series_genres), isTablet) {
        SettingsGroup(isTablet = isTablet) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val ranked = genres
                when {
                    ranked == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    ranked.isEmpty() -> Text(stringResource(Res.string.stats_genres_empty))
                    else -> {
                        Text(stringResource(Res.string.stats_genres_sample, matched, sample.size), style = MaterialTheme.typography.bodySmall)
                        ranked.forEach { (label, count) ->
                            Text("$label · $count", style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(progress = { count.toFloat() / matched }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentHistory(snapshot: ProfileWatchStats, isTablet: Boolean) {
    SettingsSection(stringResource(Res.string.stats_recent_limit), isTablet) {
        SettingsGroup(isTablet = isTablet) {
            snapshot.items.take(20).forEach { item ->
                val name = item.name.ifBlank { stringResource(Res.string.stats_untitled) }
                val episode = if (item.season != null && item.episode != null) " · S${item.season} E${item.episode}" else ""
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(name + episode, style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(if (item.completed) Res.string.stats_completed else Res.string.stats_in_progress),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
