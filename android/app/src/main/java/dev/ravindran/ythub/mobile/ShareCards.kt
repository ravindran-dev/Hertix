package dev.ravindran.ythub.mobile

import android.content.ClipData
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import java.io.File

/** Share images drawn on the device; nothing is sent anywhere until the user picks a target. */
internal object ShareCards {
    const val MAX_LYRIC_LINES = 4
    private const val WIDTH = 1080
    private const val MARGIN = 90f

    private data class Block(val text: String, val size: Float, val alpha: Int = 255, val bold: Boolean = false, val gap: Float = 24f)

    fun lyrics(lines: List<String>, title: String, artist: String): Bitmap = draw(
        lines.filter { it.isNotBlank() }.take(MAX_LYRIC_LINES).map { Block(it, 58f, bold = true) } +
            Block(title, 40f, gap = 8f, alpha = 230) + Block(artist, 32f, alpha = 170)
    )

    /** A tall poster: logo, headline, figures, then the ranked songs with their covers. Real data only. */
    fun recap(context: Context, recap: Recap, period: String): Bitmap {
        val height = 1920
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val smooth = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, WIDTH * .6f, height.toFloat(), intArrayOf(0xFF2A1063.toInt(), 0xFF140A2E.toInt(), 0xFF08070D.toInt()), null, Shader.TileMode.CLAMP)
        })
        // Two soft glows in the logo's colours.
        fun glow(x: Float, y: Float, radius: Float, color: Int) = canvas.drawCircle(x, y, radius, Paint().apply {
            shader = android.graphics.RadialGradient(x, y, radius, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
        glow(WIDTH - 60f, 120f, 620f, 0x99C93CF0.toInt()); glow(0f, 1250f, 650f, 0x664B2BE0)
        fun text(value: String, x: Float, y: Float, size: Float, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false, width: Float = WIDTH - x - 70f, align: Paint.Align = Paint.Align.LEFT) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color; textSize = size; textAlign = align; typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            }
            canvas.drawText(TextUtils.ellipsize(value, paint, width, TextUtils.TruncateAt.END).toString(), x, y, paint)
        }
        fun cover(track: LocalTrack, box: RectF, radius: Float) {
            canvas.save(); canvas.clipPath(Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) })
            val art = artwork(track.artwork, box.width().toInt())
            if (art != null) {
                val side = minOf(art.width, art.height)
                canvas.drawBitmap(art, android.graphics.Rect((art.width - side) / 2, (art.height - side) / 2, (art.width + side) / 2, (art.height + side) / 2), box, smooth)
            } else {
                canvas.drawRect(box, fill(0xFF3A2A70.toInt()))
                text(track.title.take(1).uppercase(), box.centerX(), box.centerY() + box.height() * .17f, box.height() * .5f, bold = true, width = box.width(), align = Paint.Align.CENTER)
            }
            canvas.restore()
        }
        val soft = 0xFFBFB6D9.toInt(); val accent = 0xFFD9A8FF.toInt()

        BitmapFactory.decodeResource(context.resources, R.drawable.hertix_symbol)?.let { canvas.drawBitmap(it, null, RectF(58f, 52f, 188f, 182f), smooth) }
        text("HERTIX", 205f, 122f, 58f, bold = true)
        text("$period recap", 207f, 166f, 32f, soft)
        text("${recap.from}  →  ${recap.to}", 70f, 250f, 30f, soft)

        val headline = if (recap.byPlays) recap.totalMs.toString() else ListeningStats.duration(recap.totalMs)
        text(headline, 70f, 385f, 138f, bold = true)
        text(if (recap.byPlays) "songs played in total" else "of music listened", 74f, 438f, 36f, accent)

        val figures = if (recap.byPlays) listOf(recap.songCount to "different songs", recap.artistCount to "artists", recap.artists.firstOrNull()?.second?.toInt() to "plays of top artist")
            else listOf(recap.songCount to "songs", recap.artistCount to "artists", recap.streak to "day streak")
        figures.forEachIndexed { i, (value, label) ->
            val left = 70f + i * 320f
            val box = RectF(left, 480f, left + 300f, 630f)
            canvas.drawRoundRect(box, 30f, 30f, fill(0x22FFFFFF))
            text((value ?: 0).toString(), box.centerX(), 562f, 62f, bold = true, width = 280f, align = Paint.Align.CENTER)
            text(label, box.centerX(), 605f, 27f, soft, width = 280f, align = Paint.Align.CENTER)
        }

        text("TOP SONGS", 70f, 710f, 30f, accent, bold = true)
        var y = 740f
        recap.topSongs.take(5).forEachIndexed { i, (track, amount) ->
            val size = if (i == 0) 190f else 116f
            canvas.drawRoundRect(RectF(50f, y, WIDTH - 50f, y + size + 20f), 30f, 30f, fill(if (i == 0) 0x33B865FF else 0x14FFFFFF))
            text("${i + 1}", 92f, y + size / 2 + 26f, 44f, if (i == 0) accent else soft, bold = true, width = 50f, align = Paint.Align.CENTER)
            cover(track, RectF(130f, y + 10f, 130f + size, y + 10f + size), 22f)
            val x = 130f + size + 28f
            val middle = y + 10f + size / 2
            text(track.title, x, middle - 4f, if (i == 0) 44f else 36f, bold = true)
            text("${track.artist} · ${recap.amount(amount)}", x, middle + 42f, if (i == 0) 32f else 28f, soft)
            y += size + 36f
        }

        val columnY = maxOf(y + 40f, 1590f)
        fun column(heading: String, entries: List<Pair<String, Long>>, x: Float) {
            if (entries.isEmpty()) return
            text(heading, x, columnY, 30f, accent, bold = true, width = 450f)
            entries.take(3).forEachIndexed { i, (name, _) -> text("${i + 1}  $name", x, columnY + 56f + i * 52f, 34f, width = 450f) }
        }
        column("TOP ARTISTS", recap.artists, 70f)
        column("TOP ALBUMS", recap.albums, 560f)
        canvas.drawRect(70f, height - 100f, WIDTH - 70f, height - 98f, fill(0x33FFFFFF))
        text("Made with HERTIX", WIDTH / 2f, height - 48f, 30f, soft, align = Paint.Align.CENTER)
        return bitmap
    }

    /** Saves to Pictures/Hertix; Android 10+ needs no permission for this. */
    @RequiresApi(29)
    fun download(context: Context, bitmap: Bitmap) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "hertix-recap-${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Hertix")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the file")
        try {
            write(context, bitmap, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (failure: Exception) { resolver.delete(uri, null, null); throw failure }
    }

    fun write(context: Context, bitmap: Bitmap, uri: Uri) {
        context.contentResolver.openOutputStream(uri)?.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Could not write the image" } } ?: error("Could not write the image")
    }

    fun artwork(path: String, size: Int): Bitmap? {
        if (path.isBlank()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun draw(blocks: List<Block>): Bitmap {
        val textWidth = (WIDTH - 2 * MARGIN).toInt()
        val laid = blocks.map { block ->
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt(); alpha = block.alpha; textSize = block.size
                typeface = if (block.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            block to StaticLayout.Builder.obtain(block.text, 0, block.text.length, paint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build()
        }
        val height = maxOf(WIDTH, (laid.sumOf { (b, l) -> (l.height + b.gap).toDouble() } + 3 * MARGIN).toInt())
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, WIDTH.toFloat(), height.toFloat(), 0xFF4A1FB8.toInt(), 0xFF0B0B10.toInt(), Shader.TileMode.CLAMP)
        })
        var y = MARGIN
        laid.forEach { (block, layout) ->
            canvas.save(); canvas.translate(MARGIN, y); layout.draw(canvas); canvas.restore()
            y += layout.height + block.gap
        }
        canvas.drawText("HERTIX", MARGIN, height - MARGIN * .7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB9A6FF.toInt(); textSize = 36f; typeface = Typeface.DEFAULT_BOLD })
        return bitmap
    }

    fun share(context: Context, bitmap: Bitmap) {
        val file = File(context.cacheDir, "share/hertix-card.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("", uri)
        context.startActivity(Intent.createChooser(send, "Share image").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
