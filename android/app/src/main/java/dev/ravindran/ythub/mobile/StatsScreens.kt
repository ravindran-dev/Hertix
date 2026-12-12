@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.ravindran.ythub.mobile

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Shows exactly what will be shared before anything leaves the app. */
@Composable internal fun SharePreview(bitmap: android.graphics.Bitmap, context: android.content.Context, onDismiss: () -> Unit) {
    GlassConfirmDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.ui_share_this_image)) },
        text = { Image(bitmap.asImageBitmap(), "Preview of the image to share", Modifier.fillMaxWidth().heightIn(max = 420.dp), contentScale = ContentScale.Fit) },
        confirmButton = { TextButton(onClick = { runCatching { ShareCards.share(context, bitmap) }.onFailure { MusicRepository.message.value = "Could not share: ${it.message}" }; onDismiss() }) { Text(stringResource(R.string.ui_share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } })
}

/** Pick at most four lines; full lyrics are never exported. */
@Composable internal fun LyricCardSheet(track: LocalTrack, lines: List<String>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf(setOf<Int>()) }
    var preview by remember { mutableStateOf(false) }
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).navigationBarsPadding().padding(horizontal = 18.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Choose up to ${ShareCards.MAX_LYRIC_LINES} lines", style = MaterialTheme.typography.titleMedium)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                lines.forEachIndexed { i, line ->
                    FilterChip(selected = i in chosen, onClick = { chosen = if (i in chosen) chosen - i else if (chosen.size < ShareCards.MAX_LYRIC_LINES) chosen + i else chosen }, label = { Text(line) })
                }
            }
            Button(onClick = { preview = true }, enabled = chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_preview_card)) }
        }
    }
    if (preview) SharePreview(remember(chosen) { ShareCards.lyrics(chosen.sorted().map { lines[it] }, track.title, track.artist) }, context) { preview = false }
}
