package dev.ravindran.ythub.mobile

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable internal fun PlayerSettingsScreen(onStorage: () -> Unit = {}, audioOnly: Boolean = false) {
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    val playback by MusicPlayback.state.collectAsStateWithLifecycle()
    val scanning by MusicRepository.scanning.collectAsStateWithLifecycle()
    val downloads by DownloadStore.prefs.collectAsStateWithLifecycle()
    val prefs = state.settings
    val scope = rememberCoroutineScope()
    var confirmation by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }
    fun change(transform: (PlayerPreferences) -> PlayerPreferences) { MusicRepository.settings(transform(MusicRepository.state.value.settings)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = if (audioOnly) 32.dp else LocalMusicBottomPadding.current + 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!audioOnly) {
            Text(stringResource(R.string.ui_make_every_listen_yours), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
            MusicSettingsSection(stringResource(R.string.ui_playback), stringResource(R.string.ui_speed_position_and_skip_controls), true) {
                MusicToggle(stringResource(R.string.ui_remember_playback_position), prefs.rememberPosition) { value -> change { it.copy(rememberPosition = value) } }
                MusicToggle(stringResource(R.string.ui_restore_last_track_on_launch), prefs.restoreTrack) { value -> change { it.copy(restoreTrack = value) } }
                MusicChoice("Speed", "${prefs.speed}x", listOf("0.5", "0.75", "1.0", "1.25", "1.5", "1.75", "2.0"), { value -> change { it.copy(speed = value.toFloat()) } })
                MusicChoice("Skip forward", "${prefs.skipForward}s", listOf("5", "10", "15", "30", "60"), { value -> change { it.copy(skipForward = value.toInt()) } })
                MusicChoice("Skip backward", "${prefs.skipBackward}s", listOf("5", "10", "15", "30", "60"), { value -> change { it.copy(skipBackward = value.toInt()) } })
                MusicToggle(stringResource(R.string.ui_crossfade), prefs.crossfadeSeconds > 0) { enabled ->
                    change { it.copy(crossfadeSeconds = if (enabled) it.crossfadeSeconds.takeIf { s -> s > 0 } ?: 5 else 0) }
                }
                if (prefs.crossfadeSeconds > 0) {
                    Text("Crossfade duration · ${prefs.crossfadeSeconds}s", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = prefs.crossfadeSeconds.toFloat().coerceIn(1f, 12f),
                        onValueChange = { value -> change { it.copy(crossfadeSeconds = value.roundToInt().coerceIn(1, 12)) } },
                        valueRange = 1f..12f,
                        steps = 10,
                        modifier = Modifier.semantics { contentDescription = "Crossfade duration" }
                    )
                }
                Text(
                    if (prefs.crossfadeSeconds > 0) "Tracks overlap for ${prefs.crossfadeSeconds}s. Gapless playback is active when crossfade is off."
                    else "Gapless playback is active when supported by the audio format and decoder.",
                    style = MaterialTheme.typography.bodySmall
                )
                MusicToggle(stringResource(R.string.ui_skip_silence), prefs.skipSilence) { value -> change { it.copy(skipSilence = value) } }
                if (prefs.skipSilence) Text(stringResource(R.string.ui_long_silent_passages_are_shortened_including_int), style = MaterialTheme.typography.bodySmall)
                MusicToggle(stringResource(R.string.ui_volume_normalization_replaygain), prefs.replayGain) { value -> change { it.copy(replayGain = value) } }
                if (prefs.replayGain) Text(stringResource(R.string.ui_turns_down_loud_tracks_that_carry_replaygain_tag), style = MaterialTheme.typography.bodySmall)
            }
        }
        MusicSettingsSection(stringResource(R.string.ui_audio_effects), stringResource(R.string.ui_equalizer_and_bass_boost), audioOnly) {
            MusicToggle(stringResource(R.string.ui_equalizer), prefs.equalizer, playback.effectsAvailable) { value -> change { it.copy(equalizer = value) } }
            if (!playback.effectsAvailable) Text(stringResource(R.string.ui_start_a_track_to_detect_this_device_s_equalizer), style = MaterialTheme.typography.bodySmall)
            if (playback.effectsAvailable) {
                MusicChoice("Preset", prefs.preset, listOf("Flat", "Custom") + playback.equalizerPresets + prefs.eqPresets.keys, { value -> change { it.copy(preset = value) } })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { change { it.copy(preset = "Flat") } }) { Text(stringResource(R.string.ui_reset)) }
                    TextButton(onClick = { presetName = "" ; naming = true }, enabled = prefs.equalizer) { Text(stringResource(R.string.ui_save_preset)) }
                    if (prefs.preset in prefs.eqPresets) TextButton(onClick = { change { it.copy(eqPresets = it.eqPresets - it.preset, preset = "Flat") } }) { Text(stringResource(R.string.ui_delete_preset)) }
                }
                playback.equalizerBands.forEachIndexed { index, hz ->
                    val levels = if (prefs.preset == "Custom") EqBands.resample(prefs.bands, playback.equalizerBands.size) else List(playback.equalizerBands.size) { band -> playback.equalizerLevels.getOrElse(band) { 0 } }
                    Text("$hz Hz · ${levels[index] / 100f} dB", style = MaterialTheme.typography.labelMedium)
                    Slider(value = levels[index].toFloat().coerceIn(playback.equalizerRange.first.toFloat(), playback.equalizerRange.second.toFloat()), valueRange = playback.equalizerRange.first.toFloat()..playback.equalizerRange.second.toFloat(), enabled = prefs.equalizer,
                        onValueChange = { value -> change { it.copy(preset = "Custom", bands = levels.toMutableList().apply { set(index, value.toInt()) }) } }, modifier = Modifier.semantics { contentDescription = "$hz Hz equalizer gain" })
                }
            }
            Text("Bass boost${if (!playback.bassAvailable) " · unavailable on this device or route" else ""}")
            Slider(value = prefs.bass.toFloat(), onValueChange = { value -> change { it.copy(bass = value.toInt()) } }, valueRange = 0f..1000f, enabled = playback.bassAvailable, modifier = Modifier.semantics { contentDescription = "Bass boost strength" })
            Text(stringResource(R.string.ui_spatial_effects_are_unavailable_audio_routing_fo), style = MaterialTheme.typography.bodySmall)
        }
        if (!audioOnly) {
            MusicSettingsSection(stringResource(R.string.ui_queue_and_playlists), stringResource(R.string.ui_next_track_behavior_and_downloaded_playlists)) {
                MusicToggle(stringResource(R.string.ui_play_next_automatically), prefs.autoNext) { value -> change { it.copy(autoNext = value) } }
                MusicToggle(stringResource(R.string.ui_create_downloaded_playlists), prefs.downloadPlaylists) { value -> change { it.copy(downloadPlaylists = value) } }
                Text(stringResource(R.string.ui_save_and_reorder_the_current_queue_from_now_play), style = MaterialTheme.typography.bodySmall)
            }
            MusicSettingsSection(stringResource(R.string.ui_lyrics), stringResource(R.string.lyrics_settings_summary)) { LyricsLanguageChoices(prefs) }
            MusicSettingsSection(stringResource(R.string.ui_background_playback), stringResource(R.string.ui_keep_listening_when_you_leave_hertix)) {
                MusicToggle(stringResource(R.string.ui_continue_in_background), prefs.background) { value -> change { it.copy(background = value) } }
                Text(stringResource(R.string.ui_android_handles_interruptions_audio_focus_and_he), style = MaterialTheme.typography.bodySmall)
            }
            MusicSettingsSection(stringResource(R.string.ui_notifications), stringResource(R.string.ui_download_completion_and_playlist_readiness)) {
                MusicToggle(stringResource(R.string.ui_download_completion_notifications), downloads.notifications) { DownloadStore.savePrefs(DownloadStore.prefs.value.copy(notifications = it)) }
                MusicToggle(stringResource(R.string.ui_notify_when_playlist_is_ready), prefs.notifyPlaylist) { value -> change { it.copy(notifyPlaylist = value) } }
                Text(stringResource(R.string.ui_android_notification_permission_and_system_chann), style = MaterialTheme.typography.bodySmall)
            }
            MusicSettingsSection(stringResource(R.string.ui_library_and_scanning), stringResource(R.string.ui_import_behavior_and_library_appearance)) {
                MusicToggle(stringResource(R.string.ui_automatically_add_completed_audio), prefs.autoAdd) { value -> change { it.copy(autoAdd = value) } }
                MusicToggle(stringResource(R.string.ui_play_after_an_audio_download), prefs.autoPlayDownload) { value -> change { it.copy(autoPlayDownload = value) } }
                MusicChoice("Library layout", prefs.libraryLayout, listOf("Grid", "Compact"), { value -> change { it.copy(libraryLayout = value) } })
                OutlinedButton(onClick = { scope.launch { MusicRepository.rescan(true) } }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) { Text(if (scanning) "Scanning…" else "Rescan local library") }
                Text(stringResource(R.string.ui_import_audio_or_zip_playlists_from_library_scann), style = MaterialTheme.typography.bodySmall)
            }
            MusicSettingsSection(stringResource(R.string.ui_storage), stringResource(R.string.ui_artwork_cache_and_temporary_downloads)) {
                TextButton(onClick = onStorage) { Text(stringResource(R.string.ui_open_storage_overview)) }
                TextButton(onClick = { confirmation = "Clear artwork cache" }) { Text(stringResource(R.string.ui_clear_artwork_cache)) }
                TextButton(onClick = { confirmation = "Clear temporary files" }) { Text(stringResource(R.string.ui_clear_temporary_files)) }
            }
            MusicSettingsSection(stringResource(R.string.ui_privacy_and_data), stringResource(R.string.ui_local_listening_history_and_saved_preferences)) {
                MusicToggle(stringResource(R.string.ui_offer_to_download_copied_links), prefs.clipboardLinks) { value -> change { it.copy(clipboardLinks = value) } }
                Text(stringResource(R.string.ui_off_by_default_when_on_hertix_reads_the_clipboar), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.ui_your_library_playlists_and_listening_history_are), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { confirmation = "Clear playback history" }) { Text(stringResource(R.string.ui_clear_playback_history)) }
                TextButton(onClick = { confirmation = "Reset player preferences" }) { Text(stringResource(R.string.ui_reset_player_preferences)) }
            }
        }
    }
    if (naming) GlassConfirmDialog(onDismissRequest = { naming = false }, title = { Text(stringResource(R.string.ui_save_equalizer_preset)) },
        text = { OutlinedTextField(presetName, { presetName = it.take(24) }, label = { Text(stringResource(R.string.ui_preset_name)) }, singleLine = true) },
        dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.ui_cancel)) } },
        confirmButton = {
            val name = presetName.trim()
            TextButton(enabled = name.isNotEmpty() && name !in listOf("Flat", "Custom") && name !in playback.equalizerPresets, onClick = {
                change { it.copy(eqPresets = it.eqPresets + (name to playback.equalizerLevels), preset = name) }; naming = false
            }) { Text(stringResource(R.string.ui_save)) }
        })
    if (confirmation.isNotBlank()) GlassConfirmDialog(onDismissRequest = { confirmation = "" }, title = { Text("$confirmation?") }, text = { Text(stringResource(R.string.ui_your_songs_and_playlists_will_be_kept)) },
        dismissButton = { TextButton(onClick = { confirmation = "" }) { Text(stringResource(R.string.ui_cancel)) } }, confirmButton = { TextButton(onClick = {
            when (confirmation) {
                "Clear artwork cache" -> MusicRepository.clearArtwork()
                "Clear playback history" -> MusicRepository.update { it.copy(history = emptyMap(), listening = emptyMap()) }
                "Reset player preferences" -> MusicRepository.settings(PlayerPreferences())
                "Clear temporary files" -> scope.launch { runCatching { withContext(Dispatchers.IO) { DownloadStore.clearTemporary() } }.onFailure { MusicRepository.message.value = it.message } }
            }; confirmation = ""
        }) { Text(stringResource(R.string.ui_confirm)) } })
}
@Composable private fun MusicToggle(title: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 12.dp)); Switch(checked, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = title })
    }
}
