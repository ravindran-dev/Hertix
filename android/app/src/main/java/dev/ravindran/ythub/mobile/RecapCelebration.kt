package dev.ravindran.ythub.mobile

import android.animation.ValueAnimator
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate

/** When the yearly recap is offered, and what it covers. */
internal object YearRecap {
    /** Offered through December, once per year. */
    private val homeCardUntil: LocalDate = LocalDate.of(2026, 12, 31)
    fun onHome(today: LocalDate) = today.year == homeCardUntil.year && !today.isAfter(homeCardUntil)

    fun due(today: LocalDate, seenYear: Int) = today.monthValue == 12 && seenYear < today.year

    /**
     * 2026 is the year the app's history began and time tracking did not, so it is told in plays.
     * Later years use the daily listening log from 1 January.
     */
    fun recap(state: MusicState, today: LocalDate): Recap =
        if (today.year == 2026) ListeningStats.allTime(state, today) else ListeningStats.recap(state, today.dayOfYear, today)
}

private val confetti = listOf(Color(0xFFFF5DA2), Color(0xFF8B5CF6), Color(0xFF45E0C0), Color(0xFFFFC857), Color(0xFF5AA9FF))

/** Falls once; positions are derived from the index so nothing is allocated per frame. */
@Composable private fun Confetti(modifier: Modifier) {
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) { time.animateTo(1f, tween(3_800, easing = LinearEasing)) }
    Canvas(modifier) {
        if (time.value >= 1f) return@Canvas
        repeat(90) { i ->
            val x = size.width * ((i * 0.6180339f) % 1f) + kotlin.math.sin(time.value * 12f + i) * 14.dp.toPx()
            val y = -40f + (size.height + 80f) * (time.value * (1.1f + (i % 7) * .12f) - (i % 11) * .03f)
            rotate(time.value * 720f + i * 37f, Offset(x, y)) {
                drawRect(confetti[i % confetti.size], Offset(x, y), Size(7.dp.toPx(), 12.dp.toPx()))
            }
        }
    }
}

/** Shown when the app opens, until the user plays it or closes it. */
@Composable internal fun RecapCelebration() {
    val context = LocalContext.current
    val ready by MusicRepository.ready.collectAsStateWithLifecycle()
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    val prefs = remember { context.getSharedPreferences("recap", Context.MODE_PRIVATE) }
    var seen by remember { mutableIntStateOf(prefs.getInt("seen", 0)) }
    var playing by remember { mutableStateOf<Recap?>(null) }
    val today = remember { LocalDate.now() }
    fun done() { seen = today.year; prefs.edit().putInt("seen", today.year).apply() }

    playing?.let { RecapStory(it, today.year.toString()) { playing = null } }
    if (!ready || !YearRecap.due(today, seen)) return
    val recap = remember(today, ready) { YearRecap.recap(state, today) }
    // A handful of plays is not a year worth celebrating.
    if (!recap.enough || recap.songCount < 5) return
    Dialog(onDismissRequest = ::done) {
        val entrance = remember { Animatable(if (ValueAnimator.areAnimatorsEnabled()) .7f else 1f) }
        LaunchedEffect(Unit) { entrance.animateTo(1f, spring(dampingRatio = .55f, stiffness = 300f)) }
        Box(Modifier.fillMaxWidth().graphicsLayer { scaleX = entrance.value; scaleY = entrance.value }
            .clip(RoundedCornerShape(32.dp)).background(Brush.verticalGradient(listOf(Color(0xFF6B35E8), Color(0xFF230F55), Color(0xFF0D0A1C))))) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(painterResource(R.drawable.hertix_symbol), null, Modifier.size(104.dp))
                Text("🎉 ${today.year}", color = Color.White, fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.stats_celebrate_title), color = Color.White, fontSize = 22.sp, lineHeight = 28.sp, textAlign = TextAlign.Center)
                Text(stringResource(R.string.stats_celebrate_body, recap.amount(recap.totalMs), recap.songCount), color = Color.White.copy(alpha = .75f), textAlign = TextAlign.Center)
                Button(onClick = { done(); playing = recap }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) { Text(stringResource(R.string.stats_play_recap)) }
                TextButton(onClick = ::done) { Text(stringResource(R.string.ui_not_now), color = Color.White.copy(alpha = .8f)) }
            }
            if (ValueAnimator.areAnimatorsEnabled()) Confetti(Modifier.matchParentSize())
        }
    }
}

/** The running 2026 recap on Home; it follows the play history live until 31 December 2026. */
@Composable internal fun YearRecapHomeCard() {
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    val today = LocalDate.now()
    var playing by rememberSaveable { mutableStateOf(false) }
    if (!YearRecap.onHome(today)) return
    val recap = remember(state.history, state.listening, state.tracks, today) { YearRecap.recap(state, today) }
    if (!recap.enough || recap.topSongs.isEmpty()) return
    val (top, plays) = recap.topSongs.first()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF6B35E8), Color(0xFF3A1680), Color(0xFF170B36))))
        .clickable { playing = true }.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.hertix_symbol), null, Modifier.size(30.dp))
            Text(stringResource(R.string.stats_year_card, today.year), color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        Text(recap.amount(recap.totalMs), color = Color.White, fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TrackArtwork(top, Modifier.size(52.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.stats_top_song), color = Color.White.copy(alpha = .65f), style = MaterialTheme.typography.labelSmall)
                Text(top.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(recap.amount(plays), color = Color.White.copy(alpha = .7f), style = MaterialTheme.typography.labelSmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.stats_updates_until), Modifier.weight(1f), color = Color.White.copy(alpha = .65f), style = MaterialTheme.typography.labelSmall)
            FilledTonalButton(onClick = { playing = true }) { Text(stringResource(R.string.stats_play_recap)) }
        }
    }
    if (playing) RecapStory(recap, today.year.toString()) { playing = false }
}
