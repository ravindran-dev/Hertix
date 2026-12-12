package dev.ravindran.ythub.mobile

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

data class SharedSong(val title: String, val artist: String, val seconds: Long)
data class SharedPlaylist(val name: String, val songs: List<SharedSong>)

/** A playlist as names only: no file paths, ids or account details ever leave the device. */
internal object PlaylistShare {
    const val PREFIX = "hertix://playlist?d="
    const val QR_LIMIT = 2_300
    private const val MAX_LINK = 100_000
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_SONGS = 500

    fun encode(name: String, tracks: List<LocalTrack>): String {
        val json = JsonObject().apply {
            addProperty("v", 1); addProperty("n", name.take(80))
            add("t", JsonArray().also { list -> tracks.take(MAX_SONGS).forEach { t ->
                list.add(JsonArray().apply { add(t.title.take(120)); add(t.artist.take(80)); add(t.durationMs / 1000) })
            } })
        }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(Gson().toJson(json).toByteArray()); deflater.finish()
        val out = ByteArrayOutputStream(); val buffer = ByteArray(4096)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    /** Null for anything that is not a well-formed, reasonably sized HERTIX playlist. */
    fun decode(text: String): SharedPlaylist? = runCatching {
        val start = text.indexOf(PREFIX)
        require(start >= 0 && text.length - start <= MAX_LINK)
        val data = text.substring(start + PREFIX.length).takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
        val inflater = Inflater()
        inflater.setInput(Base64.getUrlDecoder().decode(data))
        val out = ByteArrayOutputStream(); val buffer = ByteArray(4096)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            require(n > 0 || inflater.finished()) { "truncated" }
            out.write(buffer, 0, n)
            require(out.size() <= MAX_BYTES)
        }
        inflater.end()
        val json = JsonParser.parseString(out.toString("UTF-8")).asJsonObject
        require(json.get("v").asInt == 1)
        val name = json.get("n").asString.trim().take(80)
        val songs = json.getAsJsonArray("t").take(MAX_SONGS).map { it.asJsonArray }
            .map { SharedSong(it[0].asString.take(120), it[1].asString.take(80), it[2].asLong) }
        require(name.isNotEmpty() && songs.isNotEmpty())
        SharedPlaylist(name, songs)
    }.getOrNull()

    /** This device's copy of each song, or null where it has none. */
    fun match(shared: SharedPlaylist, library: List<LocalTrack>): List<LocalTrack?> {
        val byTitle = library.filter { it.available }.groupBy { DuplicateFinder.key(it.title) }
        return shared.songs.map { song ->
            byTitle[DuplicateFinder.key(song.title)].orEmpty()
                .filter { abs(it.durationMs / 1000 - song.seconds) <= 5 }
                .maxByOrNull { if (DuplicateFinder.key(it.artist) == DuplicateFinder.key(song.artist)) 1 else 0 }
        }
    }
}
