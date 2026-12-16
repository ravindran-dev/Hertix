package dev.ravindran.ythub.mobile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val accent = MobileUi.accent

@Composable private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    LiquidGlassPanel(modifier.fillMaxWidth(), backdrop = LocalAtmosphereLayer.current, radius = 26.dp, animateOnTouch = false) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/** A bar that grows to its share of the largest value. */
@Composable private fun ShareBar(fraction: Float) {
    val width by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(700), label = "Share bar")
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .1f))) {
        Box(Modifier.fillMaxWidth(width).fillMaxHeight().background(Brush.horizontalGradient(listOf(accent, accent.copy(alpha = .55f)))))
    }
}

@Composable internal fun AnalyticsScreen() {
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    var days by rememberSaveable { mutableIntStateOf(0) } // 0 = all time
    var story by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val recap = remember(state.listening, state.history, state.tracks, days, today) {
        if (days == 0) ListeningStats.allTime(state, today) else ListeningStats.recap(state, days, today)
    }
    val enough = recap.enough
    val period = stringResource(when (days) { 0 -> R.string.stats_all_time; 7 -> R.string.stats_week; 30 -> R.string.stats_month; else -> R.string.stats_year })
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to R.string.stats_all_time, 7 to R.string.stats_week, 30 to R.string.stats_month, 365 to R.string.stats_year).forEach { (value, label) ->
                FilterChip(selected = days == value, onClick = { days = value }, label = { Text(stringResource(label)) })
            }
        }
        // Headline
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Brush.linearGradient(listOf(Color(0xFF6B35E8), Color(0xFF2A1260)))).padding(20.dp)) {
            val minutes by animateFloatAsState((recap.totalMs / 60_000).toFloat(), tween(800), label = "Total time")
            Text(stringResource(if (recap.byPlays) R.string.stats_plays else R.string.stats_time_listened), color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.labelLarge)
            Text(if (recap.byPlays) recap.amount(recap.totalMs) else ListeningStats.duration(minutes.toLong() * 60_000), color = Color.White, fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold)
            if (recap.previousMs >= 60_000) {
                val change = ((recap.totalMs - recap.previousMs) * 100 / recap.previousMs).toInt()
                Text(stringResource(if (change >= 0) R.string.stats_up else R.string.stats_down, kotlin.math.abs(change)), color = Color.White.copy(alpha = .85f))
            }
            Text("${recap.from} – ${recap.to}", color = Color.White.copy(alpha = .6f), style = MaterialTheme.typography.labelSmall)
            if (enough) FilledTonalButton(onClick = { story = true }, modifier = Modifier.padding(top = 12.dp)) {
                Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.stats_play_recap))
            }
        }
        if (recap.byPlays) state.listening.keys.minOrNull().let { since ->
            Text(stringResource(R.string.stats_history_note) + (since?.let { " " + stringResource(R.string.stats_time_since, it) } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!enough) Text(stringResource(R.string.ui_not_enough_listening_recorded_in_this_period_yet))
        else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(recap.songCount to R.string.stats_songs, recap.artistCount to R.string.stats_artists, if (recap.byPlays) state.favorites.size to R.string.stats_favorites else recap.streak to R.string.stats_streak).forEach { (value, label) ->
                    LiquidGlassPanel(Modifier.weight(1f), backdrop = LocalAtmosphereLayer.current, radius = 22.dp, animateOnTouch = false) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("$value", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Text(stringResource(label), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                        }
                    }
                }
            }
            if (!recap.byPlays) ActivityChart(recap)
            Card {
                Text(stringResource(R.string.stats_top_songs), style = MaterialTheme.typography.titleMedium)
                val most = recap.topSongs.firstOrNull()?.second?.coerceAtLeast(1) ?: 1
                recap.topSongs.forEachIndexed { i, (track, ms) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = track.available) { MusicPlayback.play(recap.topSongs.map { it.first.id }, i) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("${i + 1}", Modifier.width(16.dp), fontWeight = FontWeight.Bold, color = if (i == 0) accent else MaterialTheme.colorScheme.onSurfaceVariant)
                        TrackArtwork(track, Modifier.size(48.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row { Text(track.title, Modifier.weight(1f).padding(end = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(recap.amount(ms), style = MaterialTheme.typography.labelSmall) }
                            ShareBar(ms.toFloat() / most)
                        }
                    }
                }
            }
            listOf(R.string.stats_top_artists to recap.artists, R.string.stats_top_albums to recap.albums).forEach { (heading, entries) ->
                if (entries.isNotEmpty()) Card {
                    Text(stringResource(heading), style = MaterialTheme.typography.titleMedium)
                    entries.forEach { (name, ms) ->
                        Row { Text(name, Modifier.weight(1f).padding(end = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(recap.amount(ms), style = MaterialTheme.typography.labelSmall) }
                        ShareBar(ms.toFloat() / entries.first().second.coerceAtLeast(1))
                    }
                }
            }
        }
        Text(stringResource(R.string.ui_counted_on_this_phone_only_from_time_actually_pl), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { confirmClear = true }, enabled = state.listening.isNotEmpty()) { Text(stringResource(R.string.ui_clear_listening_statistics)) }
        Spacer(Modifier.height(LocalMusicBottomPadding.current + 8.dp))
    }
    if (story && enough) RecapStory(recap, period) { story = false }
    if (confirmClear) GlassConfirmDialog(onDismissRequest = { confirmClear = false }, title = { Text(stringResource(R.string.ui_clear_listening_statistics_2)) }, text = { Text(stringResource(R.string.ui_songs_playlists_and_favorites_are_kept)) },
        confirmButton = { TextButton(onClick = { MusicRepository.update { it.copy(listening = emptyMap()) }; confirmClear = false }) { Text(stringResource(R.string.ui_clear)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.ui_cancel)) } })
}

/** Daily or monthly bars; tapping one names its value. */
@Composable private fun ActivityChart(recap: Recap) {
    var chosen by remember(recap) { mutableIntStateOf(recap.bars.indexOfLast { it.second > 0 }) }
    val most = recap.bars.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
    fun name(date: LocalDate) = if (recap.monthly) date.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        else date.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
    Card {
        Text(stringResource(R.string.stats_activity), style = MaterialTheme.typography.titleMedium)
        recap.bars.getOrNull(chosen)?.let { (date, ms) -> Text("${name(date)} · ${ListeningStats.duration(ms)}", style = MaterialTheme.typography.labelMedium, color = accent) }
        Row(Modifier.fillMaxWidth().height(120.dp), horizontalArrangement = Arrangement.spacedBy(if (recap.bars.size > 14) 2.dp else 8.dp), verticalAlignment = Alignment.Bottom) {
            recap.bars.forEachIndexed { i, (date, ms) ->
                val height by animateFloatAsState((ms.toFloat() / most).coerceAtLeast(.03f), tween(700), label = "Activity bar")
                val label = "${name(date)}, ${ListeningStats.duration(ms)}"
                Box(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = label }.clickable { chosen = i }, contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().fillMaxHeight(height).clip(RoundedCornerShape(6.dp))
                        .background(if (i == chosen) accent else accent.copy(alpha = if (ms > 0) .45f else .15f)))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            recap.bars.firstOrNull()?.let { Text(name(it.first), style = MaterialTheme.typography.labelSmall) }
            recap.bars.lastOrNull()?.let { Text(name(it.first), style = MaterialTheme.typography.labelSmall) }
        }
    }
}
