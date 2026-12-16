package dev.ravindran.ythub.mobile

import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AboutScreen(onDiagnostics: () -> Unit = {}, onBack: () -> Unit = {}, onUpdates: () -> Unit = {}) {
    var showingLicenses by remember { mutableStateOf(false) }
    BackHandler(enabled = !showingLicenses, onBack = onBack)
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassControlSurface(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp), tintAlpha = .24f) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Hertix ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.ui_music_library_playback_downloads_and_cloud_sync), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MusicActionRow(stringResource(R.string.ui_app_updates), Icons.Filled.SystemUpdate, onUpdates, subtitle = stringResource(R.string.ui_check_for_hertix_updates), forward = true)
                MusicActionRow(stringResource(R.string.ui_open_source_notices), Icons.Rounded.Description, { showingLicenses = true }, forward = true)
                MusicActionRow(stringResource(R.string.ui_diagnostics), Icons.Rounded.BugReport, onDiagnostics, subtitle = stringResource(R.string.ui_review_local_download_and_playback_events), forward = true)
            }
        }
    }
    if (showingLicenses) GlassConfirmDialog(onDismissRequest = { showingLicenses = false }, title = { Text(stringResource(R.string.ui_open_source_notices)) },
        text = { Text(stringResource(R.string.ui_hertix_android_is_released_under_the_gpl_3_0_lic)) },
        confirmButton = { TextButton(onClick = { showingLicenses = false }) { Text(stringResource(R.string.ui_done)) } })
}
