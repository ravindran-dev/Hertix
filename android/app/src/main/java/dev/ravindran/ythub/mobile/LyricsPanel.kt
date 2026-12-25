@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
package dev.ravindran.ythub.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class TranslationState(val lines: List<String?> = emptyList(), val working: Boolean = false, val failed: Boolean = false, val nothing: Boolean = false)

/** Lines light up as they are sung. Dragging pauses following; tapping a line plays from it. */
@Composable internal fun LyricsPanel(track: LocalTrack) {
    val playingFlow = remember { MusicPlayback.state.map { it.playing }.distinctUntilChanged() }
    val playing by playingFlow.collectAsStateWithLifecycle(initialValue = remember { MusicPlayback.state.value.playing })
    val library by MusicRepository.state.collectAsStateWithLifecycle()
    val settings = library.settings
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val lyrics = library.tracks.firstOrNull { it.id == track.id }?.lyrics.orEmpty().ifBlank { track.lyrics }
    val lines = remember(lyrics) { parseLyrics(lyrics) }
    val timed = remember(lyrics) { LyricText.isTimed(lyrics) }
    val writing = settings.lyricsWriting
    val originalLines = remember(lyrics, timed) { if (timed) lines.map { it.text } else LyricText.plain(lyrics).lines() }
    val displayedLines = remember(originalLines, writing) { originalLines.map { LyricsLanguage.write(it, writing) } }
    val wifiOnly = DownloadStore.prefs.collectAsStateWithLifecycle().value.wifiOnly
    val translation by produceState(TranslationState(), originalLines, settings.lyricsTranslation) {
        val target = LyricsLanguage.translations[settings.lyricsTranslation]
        if (target == null || lyrics.isBlank()) { value = TranslationState(); return@produceState }
        value = TranslationState(working = true)
        value = try {
            val done = withContext(Dispatchers.Default) { LyricsTranslator.translate(originalLines, target, wifiOnly) { value = TranslationState(it, working = true) } }
            TranslationState(done, nothing = done.all { it == null })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { TranslationState(failed = true) }
    }

    val offset = library.lyricOffsets[track.id] ?: 0L
    val active by rememberActiveLine(track.id, lines, timed, offset, playing)
    val list = remember(track.id) { LazyListState() }
    var following by remember(track.id) { mutableStateOf(true) }
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) following = false }
    var placed by remember(track.id, lyrics) { mutableStateOf(false) }
    LaunchedEffect(active, following, timed, lyrics) {
        if (!timed || !following) return@LaunchedEffect
        // The page opens on the current line; from then on it glides.
        val row = active.coerceAtLeast(0)
        if (placed) list.animateScrollToItem(row) else { list.scrollToItem(row); placed = true }
    }
    val view = LocalView.current
    DisposableEffect(view, playing) { view.keepScreenOn = playing; onDispose { view.keepScreenOn = false } }

    var controls by remember { mutableStateOf("") } // "language", "timing" or closed
    var lyricCard by remember(track.id) { mutableStateOf(false) }
    var attempt by remember(track.id) { mutableIntStateOf(0) }
    var lookup by remember(track.id) { mutableStateOf("loading") }
    var lookupError by remember(track.id) { mutableStateOf("") }
    var switching by remember(track.id) { mutableStateOf(false) }
    var versionNote by remember(track.id) { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch {
        runCatching { MusicRepository.attachLyrics(track.id, uri) }.onFailure { MusicRepository.message.value = it.message }
    } }
    LaunchedEffect(track.id, lyrics, attempt) {
        if (lyrics.isNotBlank() && timed) { lookup = "available"; return@LaunchedEffect }
        lookup = if (lyrics.isBlank()) "loading" else "available"
        lookupError = ""
        try {
            val found = LyricsRepository.find(track, forceLookup = attempt > 0, nativeScript = LyricsLanguage.wantsNativeScript(writing))
            if (!found.isNullOrBlank()) MusicRepository.saveLyrics(track.id, found)
            lookup = if (found.isNullOrBlank() && lyrics.isBlank()) "missing" else "available"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (lyrics.isBlank()) { lookupError = failure.message ?: "Could not look up lyrics."; lookup = "error" }
        }
    }
    fun otherVersion() {
        switching = true; versionNote = R.string.lyrics_searching_other
        scope.launch {
            val other = try { LyricsRepository.another(track, lyrics) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            if (other != null) MusicRepository.saveLyrics(track.id, other, replace = true)
            versionNote = if (other != null) R.string.lyrics_changed else R.string.lyrics_no_other
            switching = false
        }
    }

    Box(Modifier.fillMaxWidth().height((LocalConfiguration.current.screenHeightDp * .88f).dp).testTag("lyrics-page")) {
        // A solid page tinted by the cover: the player behind would otherwise show through the words.
        ArtworkAtmosphere(track, Modifier.matchParentSize().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)), strong = true)
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TrackArtwork(track, Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LyricsToolButton(Icons.Rounded.Translate, stringResource(R.string.lyrics_language), controls == "language") { controls = if (controls == "language") "" else "language" }
                if (timed) LyricsToolButton(Icons.Rounded.Tune, stringResource(R.string.lyrics_timing_button), controls == "timing") { controls = if (controls == "timing") "" else "timing" }
            }
            if (controls == "language") LyricsCard { LyricsLanguageChoices(settings) }
            if (controls == "timing" && timed) LyricsCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { MusicRepository.lyricOffset(track.id, offset - 250) }) { Text(stringResource(R.string.ui_later)) }
                    TextButton(onClick = { MusicRepository.lyricOffset(track.id, 0) }, enabled = offset != 0L) { Text(stringResource(R.string.lyrics_timing, "${if (offset > 0) "+" else ""}${offset / 1000f}"), maxLines = 1) }
                    TextButton(onClick = { MusicRepository.lyricOffset(track.id, offset + 250) }) { Text(stringResource(R.string.ui_earlier)) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.stats_lyric_sync_hint), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(enabled = !switching, onClick = ::otherVersion) { Text(stringResource(R.string.stats_lyric_other)) }
                }
            }
            val note = if (lyrics.isBlank()) null else versionNote?.takeIf { controls == "timing" }?.let { stringResource(it) }
                ?: if (translation.working) stringResource(R.string.lyrics_translating)
                else if (translation.failed) stringResource(R.string.lyrics_translate_failed)
                else if (translation.nothing) stringResource(R.string.lyrics_nothing_to_translate)
                else if (!timed) stringResource(R.string.lyrics_untimed)
                else if (LyricsLanguage.wantsNativeScript(writing) && LyricScript.of(lyrics) == null && !LyricsLanguage.isEnglish(LyricText.plain(lyrics)))
                    stringResource(R.string.lyrics_latin_only, LyricsLanguage.label(writing)) else null
            if (note != null) Text(note, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                if (lyrics.isBlank()) LyricsLookupMessage(lookup, lookupError, Modifier.align(Alignment.Center)) { attempt++ }
                else {
                    LazyColumn(Modifier.fillMaxSize().fadingEdges().testTag("lyrics-lines"), state = list,
                        contentPadding = PaddingValues(top = if (timed) maxHeight * .30f else 20.dp, bottom = if (timed) maxHeight * .55f else 40.dp),
                        verticalArrangement = Arrangement.spacedBy(if (timed) 6.dp else 0.dp)) {
                        itemsIndexed(displayedLines) { i, line ->
                            if (!timed) Text(line, Modifier.fillMaxWidth().padding(vertical = 4.dp), fontSize = 19.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium)
                            else {
                                // Voices that share a start time are sung together, so they light up together.
                                val current = active >= 0 && lines[i].timeMs == lines[active].timeMs
                                TimedLyric(line, translation.lines.getOrNull(i), current, i < active,
                                    onHold = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); following = true; MusicRepository.lyricOffset(track.id, lines[i].timeMs - MusicPlayback.livePosition()) },
                                    onPlay = { following = true; MusicPlayback.seek((lines[i].timeMs - offset).coerceAtLeast(0)) })
                            }
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(timed && !following, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), enter = fadeIn(), exit = fadeOut()) {
                        Button(onClick = { following = true }) { Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp)); Text(stringResource(R.string.ui_current_line), Modifier.padding(start = 8.dp)) }
                    }
                }
            }
            PlayerSeekSection(track.id)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                GlassIconButton(Icons.Rounded.FileOpen, stringResource(R.string.ui_import_lyrics), { picker.launch(arrayOf("text/*", "application/octet-stream")) })
                GlassIconButton(Icons.Rounded.FastRewind, "Previous track", MusicPlayback::previous, glyph = 30.dp)
                GlassIconButton(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", MusicPlayback::toggle, Modifier.size(56.dp), glyph = 44.dp)
                GlassIconButton(Icons.Rounded.FastForward, "Next track", MusicPlayback::next, glyph = 30.dp)
                GlassIconButton(Icons.Rounded.Share, stringResource(R.string.ui_share_a_few_lines), { lyricCard = true }, enabled = lyrics.isNotBlank())
            }
        }
    }
    if (lyricCard) LyricCardSheet(track, displayedLines.filter { it.isNotBlank() }) { lyricCard = false }
}

/** Reads the player's own clock every frame. Only a change of line recomposes the page. */
@Composable private fun rememberActiveLine(trackId: String, lines: List<LyricLine>, timed: Boolean, offset: Long, playing: Boolean): State<Int> {
    val published by remember { MusicPlayback.state.map { it.position }.distinctUntilChanged() }.collectAsStateWithLifecycle(initialValue = 0L)
    val paused = if (playing) 0L else published // a seek while paused must move the highlight too
    return produceState(-1, trackId, lines, timed, offset, playing, paused) {
        if (!timed) { value = -1; return@produceState }
        do { value = LyricText.lineAt(lines, MusicPlayback.livePosition() + offset); if (playing) withFrameMillis { } } while (playing)
    }
}

@Composable private fun TimedLyric(line: String, translated: String?, current: Boolean, sung: Boolean, onHold: () -> Unit, onPlay: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ink by animateColorAsState(scheme.onSurface.copy(alpha = if (current) 1f else if (sung) .42f else .56f), tween(180), label = "Lyric ink")
    val glow by animateColorAsState(MobileUi.accent.copy(alpha = if (!current) 0f else if (scheme.isLight) .12f else .30f), tween(180), label = "Lyric highlight")
    val size by animateFloatAsState(if (current) 1f else .94f, tween(220), label = "Lyric size")
    Column(Modifier.fillMaxWidth().graphicsLayer { scaleX = size; scaleY = size; transformOrigin = TransformOrigin(0f, .5f) }
        .clip(RoundedCornerShape(16.dp)).background(glow).semantics { selected = current }
        .combinedClickable(onLongClickLabel = stringResource(R.string.stats_lyric_sync_label), onLongClick = onHold, onClick = onPlay)
        .padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(line.ifBlank { "♪" }, color = ink, fontSize = 23.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
        if (!translated.isNullOrBlank()) Text(translated, Modifier.padding(top = 2.dp), color = ink, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

@Composable private fun LyricsToolButton(icon: ImageVector, label: String, open: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, colors = if (open) IconButtonDefaults.iconButtonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer)
        else IconButtonDefaults.iconButtonColors()) { Icon(icon, label, Modifier.size(23.dp)) }
}

@Composable private fun LyricsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(top = 10.dp), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = .8f), border = BorderStroke(.75.dp, MaterialTheme.colorScheme.glassLine(.12f))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), content = content)
    }
}

@Composable private fun LyricsLookupMessage(state: String, error: String, modifier: Modifier, onRetry: () -> Unit) {
    Column(modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            "missing", "error" -> {
                Icon(if (state == "error") Icons.Rounded.CloudOff else Icons.Rounded.Lyrics, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                Text(if (state == "error") error else stringResource(R.string.ui_lyrics_not_found_in_the_connected_catalogs), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(stringResource(R.string.ui_you_can_search_again_or_import_a_lyrics_file_for), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button(onClick = onRetry) { Text(stringResource(R.string.ui_search_again)) }
            }
            else -> {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.ui_searching_lyric_catalogs), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Lines dissolve at the top and bottom instead of being cut off. */
private fun Modifier.fadingEdges() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    drawRect(Brush.verticalGradient(0f to Color.Transparent, .08f to Color.Black, .88f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}

@Composable internal fun lyricsLabel(choice: String) = when (choice) {
    LyricsLanguage.ORIGINAL -> stringResource(R.string.lyrics_original)
    LyricsLanguage.OFF -> stringResource(R.string.lyrics_off)
    else -> LyricsLanguage.label(choice)
}

@Composable internal fun LyricsLanguageChoices(settings: PlayerPreferences) {
    @Composable fun choices(title: Int, options: List<String>, chosen: String, pick: (PlayerPreferences, String) -> PlayerPreferences) {
        Text(stringResource(title), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            options.forEach { option ->
                FilterChip(selected = option == chosen, onClick = { MusicRepository.settings(pick(MusicRepository.state.value.settings, option)) }, label = { Text(lyricsLabel(option), maxLines = 1) })
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        choices(R.string.lyrics_show_in, LyricsLanguage.writingChoices, settings.lyricsWriting) { now, value -> now.copy(lyricsWriting = value) }
        choices(R.string.lyrics_translation, LyricsLanguage.translationChoices, settings.lyricsTranslation) { now, value -> now.copy(lyricsTranslation = value) }
        Text("${stringResource(R.string.lyrics_every_song)} ${stringResource(R.string.lyrics_first_download)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
