package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextStyle
import com.nuvio.app.core.ui.nuvio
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
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.watchStatsContent(isTablet: Boolean) {
    item {
        val auth by AuthRepository.state.collectAsStateWithLifecycle()
        val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
        val user = auth as? AuthState.Authenticated
        val profile = profiles.activeProfile?.takeIf { user != null && user.userId.isNotBlank() && it.userId == user.userId }
        if (profile == null) {
            StatsText(stringResource(when (auth) {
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
            StatsText(profile.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        }
        val snapshot = stats
        when {
            failed -> StatsText(stringResource(Res.string.stats_unavailable))
            snapshot == null -> LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.nuvio.colors.accent,
            )
            snapshot.items.isEmpty() -> StatsText(stringResource(Res.string.stats_empty))
            else -> WatchStatsDashboardBody(snapshot, isTablet)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                enabled = failed || snapshot != null,
                onClick = { refresh++ },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.nuvio.colors.textPrimary,
                    disabledContentColor = MaterialTheme.nuvio.colors.textSecondary,
                ),
            ) {
                Text(stringResource(Res.string.stats_refresh))
            }
        }
    }
}

@Composable
internal fun WatchStatsDashboardBody(snapshot: ProfileWatchStats, isTablet: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingsSection(stringResource(Res.string.stats_overview), isTablet) {
            ActivityOverview(snapshot)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 780.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        SeriesActivity(snapshot, isTablet)
                    }
                    Column(Modifier.weight(1f)) {
                        RecentHistory(snapshot, isTablet)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SeriesActivity(snapshot, isTablet)
                    RecentHistory(snapshot, isTablet)
                }
            }
        }
    }
}

@Composable
private fun StatsText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    secondary: Boolean = false,
    textAlign: TextAlign? = null,
) {
    val colors = MaterialTheme.nuvio.colors
    Text(
        text = text,
        modifier = modifier,
        style = style,
        textAlign = textAlign,
        color = if (secondary) colors.textSecondary else colors.textPrimary,
    )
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
                    val tokens = MaterialTheme.nuvio
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = tokens.colors.surface,
                        contentColor = tokens.colors.textPrimary,
                        shape = tokens.shapes.card,
                        border = BorderStroke(tokens.borders.hairline, tokens.colors.borderSubtle),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            StatsText(count.toString(), style = MaterialTheme.typography.headlineMedium)
                            StatsText(stringResource(label), style = MaterialTheme.typography.bodyMedium, secondary = true)
                        }
                    }
                }
            }
        }
        StatsText(stringResource(Res.string.stats_scope), style = MaterialTheme.typography.bodySmall, secondary = true)
    }
}

@Composable
private fun SeriesActivity(snapshot: ProfileWatchStats, isTablet: Boolean) {
    val series = remember(snapshot) { snapshot.seriesActivity }
    if (series.isEmpty()) {
        StatsText(stringResource(Res.string.stats_no_series))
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
                    StatsText(show.name.ifBlank { stringResource(Res.string.stats_untitled) }, Modifier.weight(1f))
                    StatsText(stringResource(Res.string.stats_episode_count, show.episodes), style = MaterialTheme.typography.bodySmall, secondary = true)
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
                    ranked.isEmpty() -> StatsText(stringResource(Res.string.stats_genres_empty))
                    else -> {
                        StatsText(stringResource(Res.string.stats_genres_sample, matched, sample.size), style = MaterialTheme.typography.bodySmall, secondary = true)
                        ranked.forEach { (label, count) ->
                            StatsText("$label · $count", style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(
                                progress = { count.toFloat() / matched },
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.nuvio.colors.accent,
                                trackColor = MaterialTheme.nuvio.colors.surfaceElevated,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentHistory(snapshot: ProfileWatchStats, isTablet: Boolean) {
    SettingsSection(stringResource(Res.string.stats_history), isTablet) {
        SettingsGroup(isTablet = isTablet) {
            snapshot.items.take(20).forEach { item ->
                val name = item.name.ifBlank { stringResource(Res.string.stats_untitled) }
                val episode = if (item.season != null && item.episode != null) " · S${item.season} E${item.episode}" else ""
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    StatsText(name + episode, style = MaterialTheme.typography.titleSmall)
                    StatsText(
                        stringResource(if (item.completed) Res.string.stats_completed else Res.string.stats_in_progress),
                        style = MaterialTheme.typography.bodySmall,
                        secondary = true,
                    )
                }
            }
        }
    }
}
