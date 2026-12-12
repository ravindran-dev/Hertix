@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.ravindran.ythub.mobile

import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

private fun qr(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 3))
    val scale = 4
    val size = matrix.width * scale
    val pixels = IntArray(size * size) { i -> if (matrix.get(i % size / scale, i / size / scale)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable internal fun SharePlaylistSheet(name: String, tracks: List<LocalTrack>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val link = remember(name, tracks) { PlaylistShare.encode(name, tracks) }
    val code = remember(link) { if (link.length <= PlaylistShare.QR_LIMIT) runCatching { qr(link) }.getOrNull() else null }
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Share “$name”", style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.ui_only_song_titles_artists_and_lengths_are_include), style = MaterialTheme.typography.bodySmall)
            if (code != null) Image(code.asImageBitmap(), "QR code for this playlist", Modifier.size(280.dp), filterQuality = FilterQuality.None)
            else Text(stringResource(R.string.ui_this_playlist_is_too_long_for_a_qr_code_share_th), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                context.startActivity(Intent.createChooser(send, "Share playlist"))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_share_link)) }
        }
    }
}

/** Preview first; importing always makes a new playlist and never overwrites one. */
@Composable internal fun ImportPlaylistDialog(initial: String, onDismiss: () -> Unit) {
    var text by remember(initial) { mutableStateOf(initial) }
    val shared = remember(text) { PlaylistShare.decode(text) }
    val matches = remember(shared) { shared?.let { PlaylistShare.match(it, MusicRepository.state.value.tracks) }.orEmpty() }
    val found = matches.filterNotNull().map { it.id }.distinct()
    GlassConfirmDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.ui_import_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shared == null) {
                    OutlinedTextField(text, { text = it.take(100_000) }, label = { Text(stringResource(R.string.ui_paste_a_hertix_playlist_link)) }, maxLines = 3)
                    if (text.isNotBlank()) Text(stringResource(R.string.ui_that_is_not_a_complete_hertix_playlist_link), color = MaterialTheme.colorScheme.error)
                } else {
                    Text("“${shared.name}” · ${shared.songs.size} songs")
                    Text("${found.size} are on this phone.")
                    val missing = shared.songs.filterIndexed { i, _ -> matches[i] == null }
                    if (missing.isNotEmpty()) Text(stringResource(R.string.ui_missing) + missing.take(5).joinToString { it.title } + if (missing.size > 5) " and ${missing.size - 5} more" else "", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(enabled = found.isNotEmpty(), onClick = { MusicRepository.playlist(shared!!.name, found); onDismiss() }) { Text(stringResource(R.string.ui_create_playlist)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } })
}
