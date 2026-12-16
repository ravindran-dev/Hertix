package dev.ravindran.ythub.mobile

import android.animation.ValueAnimator
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

private const val SLIDE_MS = 4_500
private val backgrounds = listOf(
    listOf(Color(0xFF6B35E8), Color(0xFF1B0B45)), listOf(Color(0xFFB8327A), Color(0xFF2B0B2F)),
    listOf(Color(0xFF12706B), Color(0xFF07202F)), listOf(Color(0xFF9A4B1F), Color(0xFF2A0F16)),
    listOf(Color(0xFF3348B8), Color(0xFF0D0B1F)),
)
private enum class Slide { TIME, SONG, ARTIST, LIST, SHARE }

/** The recap played as a short story: it advances by itself, or by tapping either side. */
@Composable internal fun RecapStory(recap: Recap, period: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val slides = remember(recap) {
        listOfNotNull(Slide.TIME, Slide.SONG.takeIf { recap.topSongs.isNotEmpty() }, Slide.ARTIST.takeIf { recap.artists.isNotEmpty() },
            Slide.LIST.takeIf { recap.topSongs.size > 1 }, Slide.SHARE)
    }
    var index by remember { mutableIntStateOf(0) }
    val progress = remember { mutableFloatStateOf(0f) }
    // No automatic movement for screen readers or when the user has turned animations off.
    val automatic = remember {
        ValueAnimator.areAnimatorsEnabled() && context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled != true
    }
    var paused by remember { mutableStateOf(!automatic) }
    val card = remember(recap) { ShareCards.recap(context, recap, period) }
    var saved by remember { mutableStateOf(false) }
    fun report(result: Result<Unit>) = result.onSuccess { saved = true }.onFailure { MusicRepository.message.value = "Could not save the image: ${it.message}" }
    // Android 8 and 9 have no permission-free gallery write, so they pick the location instead.
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) report(runCatching { ShareCards.write(context, card, uri) })
    }
    fun go(to: Int) { if (to in slides.indices) { progress.floatValue = 0f; index = to } }
    LaunchedEffect(index, paused) {
        if (paused || index == slides.lastIndex) return@LaunchedEffect
        var last = withFrameMillis { it }
        while (progress.floatValue < 1f) {
            withFrameMillis { now -> progress.floatValue += (now - last) / SLIDE_MS.toFloat(); last = now }
        }
        go(index + 1)
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = 620.dp).fillMaxHeight(.86f).clip(RoundedCornerShape(32.dp))
            .background(Brush.verticalGradient(backgrounds[index % backgrounds.size]))) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                slides.indices.forEach { i ->
                    LinearProgressIndicator(progress = { if (i < index || i == index && i == slides.lastIndex) 1f else if (i == index) progress.floatValue else 0f },
                        modifier = Modifier.weight(1f).height(3.dp), color = Color.White, trackColor = Color.White.copy(alpha = .25f), drawStopIndicator = {}, gapSize = 0.dp)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("HERTIX", Modifier.weight(1f).padding(start = 12.dp), color = Color.White, fontWeight = FontWeight.Bold)
                IconButton(onClick = { paused = !paused }) { Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, stringResource(if (paused) R.string.stats_resume else R.string.ui_pause), tint = Color.White) }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.stats_close), tint = Color.White) }
            }
            AnimatedContent(index, Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                detectTapGestures { offset -> go(if (offset.x < size.width / 3) index - 1 else index + 1) }
            }, transitionSpec = { (fadeIn(tween(350)) + scaleIn(tween(450), initialScale = .9f)) togetherWith fadeOut(tween(150)) }, label = "Recap slide") { current ->
                Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
                    @Composable fun line(value: String, size: Int = 16, bold: Boolean = false, alpha: Float = 1f) =
                        Text(value, color = Color.White.copy(alpha = alpha), fontSize = size.sp, lineHeight = (size * 1.25f).sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                            textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    when (slides[current]) {
                        Slide.TIME -> {
                            line(stringResource(if (recap.byPlays) R.string.stats_you_played else R.string.stats_you_listened), alpha = .8f)
                            line(recap.amount(recap.totalMs), 56, bold = true)
                            line(if (recap.byPlays) stringResource(R.string.stats_different_songs, recap.songCount) else stringResource(R.string.stats_songs_days, recap.songCount, recap.days), alpha = .8f)
                        }
                        Slide.SONG -> recap.topSongs.first().let { (track, ms) ->
                            line(stringResource(R.string.stats_top_song), alpha = .8f)
                            TrackArtwork(track, Modifier.size(220.dp), RoundedCornerShape(24.dp))
                            line(track.title, 26, bold = true)
                            line("${track.artist} · ${recap.amount(ms)}", alpha = .8f)
                        }
                        Slide.ARTIST -> recap.artists.first().let { (artist, ms) ->
                            line(stringResource(R.string.stats_top_artist), alpha = .8f)
                            recap.topSongs.firstOrNull { it.first.artist == artist }?.let { TrackArtwork(it.first, Modifier.size(180.dp), RoundedCornerShape(50)) }
                            line(artist, 34, bold = true)
                            line(recap.amount(ms), 20, alpha = .85f)
                        }
                        Slide.LIST -> {
                            line(stringResource(R.string.stats_top_songs), 24, bold = true)
                            recap.topSongs.forEachIndexed { i, (track, _) ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("${i + 1}", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                    TrackArtwork(track, Modifier.size(46.dp))
                                    Text(track.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        Slide.SHARE -> {
                            Image(card.asImageBitmap(), stringResource(R.string.stats_preview), Modifier.weight(1f, fill = false).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Fit)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
                                Button(colors = colors, onClick = {
                                    if (Build.VERSION.SDK_INT >= 29) report(runCatching { ShareCards.download(context, card) })
                                    else saveAs.launch("hertix-recap.png")
                                }) { Text(stringResource(if (saved) R.string.stats_saved else R.string.stats_download)) }
                                Button(colors = colors, onClick = { runCatching { ShareCards.share(context, card) }.onFailure { MusicRepository.message.value = "Could not share: ${it.message}" } }) { Text(stringResource(R.string.ui_share)) }
                            }
                        }
                    }
                }
            }
        }
    }
}
