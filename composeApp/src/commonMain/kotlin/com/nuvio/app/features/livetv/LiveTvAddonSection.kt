package com.nuvio.app.features.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.userId
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private val assignments = LiveTvAddonAssignments(LiveTvStorage::loadAddonSources, LiveTvStorage::saveAddonSources)
private val assignmentChanges = MutableStateFlow(0)

@Composable
private fun liveTvProfileScope(): String? {
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
    val active = profiles.activeProfile
    return liveTvAssignmentScope(auth.userId, active?.userId, active?.profileIndex)
}

@Composable
private fun selectedSources(profile: String?): Set<String> {
    val change by assignmentChanges.collectAsStateWithLifecycle()
    return remember(profile, change) { profile?.let(assignments::selected).orEmpty() }
}

@Composable
internal fun LiveTvAddonSection(onOpen: (LiveTvAddonCatalog) -> Unit, onManageSources: () -> Unit) {
    val selected = selectedSources(liveTvProfileScope())
    val installed by AddonRepository.uiState.collectAsStateWithLifecycle()
    val sources = remember(installed.addons, selected) {
        installed.addons.filter { it.enabled && it.manifestUrl in selected }
    }
    val visible = remember(sources) { sources.flatMap(::liveTvAddonCatalogs) }
    val loading = sources.any { it.isRefreshing }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        OutlinedButton(onClick = onManageSources) {
            Text(stringResource(Res.string.live_tv_manage_sources))
        }
        if (visible.isEmpty() && !loading) {
            Text(stringResource(Res.string.live_tv_addon_select))
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        sources.filter { it.errorMessage != null }.forEach { addon ->
            Text("${addon.displayTitle}: ${stringResource(Res.string.live_tv_addon_failed)}")
            TextButton(onClick = { AddonRepository.refreshAddon(addon.manifestUrl, forceRefresh = true) }) {
                Text(stringResource(Res.string.action_retry))
            }
        }
        visible.forEach { catalog ->
            OutlinedButton(onClick = { onOpen(catalog) }, modifier = Modifier.fillMaxWidth()) {
                Text("${catalog.addonName} · ${catalog.title}")
            }
        }
    }
}

@Composable
internal fun LiveTvAddonSourceSettings() {
    val profile = liveTvProfileScope()
    if (profile == null) {
        Text(stringResource(Res.string.live_tv_addon_profile), Modifier.padding(16.dp))
        return
    }
    val selected = selectedSources(profile)
    val installed by AddonRepository.uiState.collectAsStateWithLifecycle()
    val available = remember(installed.addons) {
        installed.addons.filter { liveTvAddonCatalogs(it).isNotEmpty() }.map { it.manifestUrl }.toSet()
    }
    val titles = remember(installed.addons) { installed.addons.associate { it.manifestUrl to it.displayTitle } }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.live_tv_addon_settings_description), style = MaterialTheme.typography.bodyMedium)
        if (available.isEmpty()) {
            Text(stringResource(Res.string.live_tv_addon_none))
        }
        (available + selected).forEach { url ->
            val checked = url in selected
            Row(
                Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch) { enabled ->
                    assignments.set(profile, url, enabled)
                    assignmentChanges.update { it + 1 }
                }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(titles[url] ?: stringResource(Res.string.live_tv_addon_removed), Modifier.weight(1f))
                Switch(checked, onCheckedChange = null)
            }
        }
    }
}
