@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.ravindran.ythub.mobile

import androidx.compose.ui.res.stringResource
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Scan(val exact: List<List<LocalTrack>>, val likely: List<List<LocalTrack>>, val problems: List<Pair<LocalTrack, List<String>>>)

/** Review only: every removal is chosen and confirmed by the user. */
@Composable internal fun CleanupSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<LocalTrack, List<LocalTrack>>?>(null) }
    var editing by remember { mutableStateOf<LocalTrack?>(null) }
    var problem by remember { mutableStateOf("") }
    val scan by produceState<Scan?>(null, state.tracks) {
        value = withContext(Dispatchers.IO) {
            val exact = DuplicateFinder.exact(state.tracks) { t ->
                runCatching { context.contentResolver.openInputStream(Uri.parse(t.uri))?.use(TagEditor::sha256) }.getOrNull()
            }
            val exactIds = exact.map { group -> group.map { it.id }.toSet() }
            Scan(exact, DuplicateFinder.likely(state.tracks).filter { group -> exactIds.none { it.containsAll(group.map { t -> t.id }) } },
                state.tracks.mapNotNull { t -> DuplicateFinder.issues(t).takeIf { it.isNotEmpty() }?.let { t to it } })
        }
    }
    fun describe(t: LocalTrack) = "${t.format} · ${if (t.bitrate > 0) "${t.bitrate / 1000} kbps · " else ""}${bytesLabel(t.bytes)} · ${t.folder.ifBlank { t.filename }}"
    GlassSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 600.dp).navigationBarsPadding().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.ui_duplicates_and_cleanup), style = MaterialTheme.typography.titleLarge) }
            val result = scan
            if (result == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else {
                listOf("Identical files" to result.exact, "Probably the same song" to result.likely).forEach { (heading, groups) ->
                    item { Text("$heading · ${groups.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                    if (groups.isEmpty()) item { Text(stringResource(R.string.ui_none_found), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(groups) { group ->
                        Column {
                            Text(group.first().title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            group.forEach { track ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(describe(track), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    TextButton(onClick = { MusicPlayback.play(listOf(track.id)) }) { Text(stringResource(R.string.ui_play)) }
                                    TextButton(onClick = { pending = track to group.filterNot { it.id == track.id } }) { Text(stringResource(R.string.ui_keep)) }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                item { Text("Needs attention · ${result.problems.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(result.problems, key = { "problem-${it.first.id}" }) { (track, issues) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(issues.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (TagEditor.editable(track)) TextButton(onClick = { editing = track }) { Text(stringResource(R.string.ui_edit)) }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    pending?.let { (keep, others) ->
        GlassConfirmDialog(onDismissRequest = { pending = null; problem = "" }, title = { Text(stringResource(R.string.ui_keep_this_copy)) },
            text = { Text("${describe(keep)}\n\nPlaylists and favorites will point to it. The other ${others.size} can be hidden from the library, or their files deleted from this phone." + if (problem.isNotBlank()) "\n\n$problem" else "") },
            confirmButton = {
                TextButton(onClick = { MusicRepository.resolveDuplicates(keep.id, others.map { it.id }.toSet()); pending = null }) { Text(stringResource(R.string.ui_hide_others)) }
                TextButton(onClick = {
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) { others.filter { runCatching { context.contentResolver.delete(Uri.parse(it.uri), null, null) > 0 }.getOrDefault(false) } }
                        if (deleted.isNotEmpty()) MusicRepository.resolveDuplicates(keep.id, deleted.map { it.id }.toSet())
                        if (deleted.size == others.size) { pending = null; problem = "" }
                        else problem = "Android did not allow ${others.size - deleted.size} file(s) to be deleted. Use your file manager for those."
                    }
                }) { Text(stringResource(R.string.ui_delete_files), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pending = null; problem = "" }) { Text(stringResource(R.string.ui_cancel)) } })
    }
    editing?.let { TagEditorSheet(it) { editing = null } }
}

@Composable internal fun TagEditorSheet(track: LocalTrack, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(track.artist.takeUnless { it == "Unknown artist" }.orEmpty()) }
    var album by remember { mutableStateOf(track.album.takeUnless { it == "Unknown album" }.orEmpty()) }
    var loaded by remember { mutableStateOf<TagEditor.Current?>(null) }
    var albumArtist by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    var disc by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var cover by remember { mutableStateOf<ByteArray?>(null) }
    var coverMime by remember { mutableStateOf("image/jpeg") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(track.id) {
        runCatching { TagEditor.read(context, track) }.onSuccess {
            loaded = it; albumArtist = it.albumArtist; number = it.track; disc = it.disc; genre = it.genre; year = it.year
        }.onFailure { error = "Could not read this file" }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri).orEmpty()
                    require(mime == "image/jpeg" || mime == "image/png") { "Choose a JPEG or PNG image" }
                    val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    require(bytes.size <= 4 * 1024 * 1024) { "Choose an image under 4 MB" }
                    mime to bytes
                }
            }.onSuccess { coverMime = it.first; cover = it.second; error = "" }.onFailure { error = it.message.orEmpty() }
        }
    }
    GlassSheet(onDismissRequest = { if (!saving) onDismiss() }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(horizontal = 18.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ui_edit_song_info), style = MaterialTheme.typography.titleLarge)
            Text(track.filename, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            @Composable fun field(label: String, value: String, set: (String) -> Unit) =
                OutlinedTextField(value, set, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            field("Title", title) { title = it }
            field("Artist", artist) { artist = it }
            field("Album", album) { album = it }
            field("Album artist", albumArtist) { albumArtist = it }
            field("Track number", number) { number = it }
            field("Disc number", disc) { disc = it }
            field("Genre", genre) { genre = it }
            field("Year", year) { year = it }
            OutlinedButton(onClick = { picker.launch(arrayOf("image/jpeg", "image/png")) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (cover == null) "Replace artwork" else "New artwork selected")
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            Button(enabled = loaded != null && !saving, modifier = Modifier.fillMaxWidth(), onClick = {
                saving = true; error = ""
                // Only changed fields are sent, so everything else keeps its original frame.
                fun changed(now: String, before: String) = now.takeIf { it != before }
                val before = loaded!!
                val edit = TagEdit(changed(title, track.title), changed(artist, track.artist.takeUnless { it == "Unknown artist" }.orEmpty()),
                    changed(album, track.album.takeUnless { it == "Unknown album" }.orEmpty()), changed(albumArtist, before.albumArtist),
                    changed(number, before.track), changed(disc, before.disc), changed(genre, before.genre), changed(year, before.year), cover, coverMime)
                scope.launch {
                    runCatching { TagEditor.save(context, track, edit) }.onSuccess { onDismiss() }.onFailure { error = it.message ?: "Could not save"; saving = false }
                }
            }) { Text(if (saving) "Saving…" else "Save to file") }
        }
    }
}
