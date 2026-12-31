package dev.ravindran.ythub.mobile

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

internal data class YouTubeResult(
    val id: String,
    val type: String,
    val title: String,
    val channel: String,
    val thumbnail: String,
    val url: String,
    val durationSeconds: Long = 0,
    val viewsText: String = "",
    val itemCountText: String = "",
    val badge: String = ""
)

internal data class YouTubePlaylistPreview(
    val id: String,
    val title: String,
    val channel: String,
    val thumbnail: String,
    val itemCountText: String,
    val url: String,
    val tracks: List<YouTubeResult>
)

internal data class PreviewStreamInfo(
    val videoUrl: String,
    val audioUrl: String = "",
    val title: String = "",
    val channel: String = "",
    val thumbnail: String = "",
    val durationSeconds: Long = 0,
    val views: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val headers: Map<String, String> = emptyMap()
)

private val DURATION_REGEX = Regex("^(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})$")
private val EMBEDDED_DURATION_REGEX = Regex("(?:^|[·•])\\s*(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})\\s*$")
private val VIEWS_REGEX = Regex("([\\d.,]+\\s*[KMBkmb]?\\s*(?:views?|plays?))", RegexOption.IGNORE_CASE)
private val TRACK_COUNT_REGEX = Regex("([\\d,]+\\s*(?:songs?|tracks?|videos?|items?))", RegexOption.IGNORE_CASE)
private val GOOGLE_THUMB_SIZE_REGEX = Regex("=w\\d+-h\\d+[^?&#]*")
private val VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")

internal fun parseDurationSeconds(text: String): Long {
    val trimmed = text.trim()
    val match = DURATION_REGEX.find(trimmed) ?: EMBEDDED_DURATION_REGEX.find(trimmed) ?: return 0L
    val hours = match.groupValues[1].toLongOrNull() ?: 0L
    val minutes = match.groupValues[2].toLongOrNull() ?: 0L
    val seconds = match.groupValues[3].toLongOrNull() ?: 0L
    return hours * 3600L + minutes * 60L + seconds
}

internal fun highResYouTubeThumb(url: String, size: Int = 544): String {
    if (url.isBlank()) return ""
    return when {
        url.contains("googleusercontent.com") && GOOGLE_THUMB_SIZE_REGEX.containsMatchIn(url) ->
            url.replace(GOOGLE_THUMB_SIZE_REGEX, "=w$size-h$size-l90-rj")
        url.contains("i.ytimg.com") && url.contains("/mqdefault.jpg") ->
            url.replace("/mqdefault.jpg", "/hqdefault.jpg")
        url.contains("i.ytimg.com") && url.contains("/default.jpg") ->
            url.replace("/default.jpg", "/hqdefault.jpg")
        else -> url
    }
}

internal fun parsePlaylistId(urlOrId: String): String {
    val trimmed = urlOrId.trim()
    if (trimmed.isBlank()) return ""
    if (!trimmed.contains("://") && !trimmed.contains("list=")) {
        return trimmed.removePrefix("VL").takeIf { it.length >= 2 } ?: ""
    }
    return runCatching {
        val uri = java.net.URI(trimmed)
        uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { param ->
            val pair = param.split('=', limit = 2)
            if (pair.firstOrNull()?.equals("list", ignoreCase = true) == true) {
                pair.getOrNull(1)?.takeIf(String::isNotBlank)?.removePrefix("VL")
            } else null
        }.orEmpty()
    }.getOrDefault("")
}

internal fun normalizeYouTubeKey(url: String): String {
    val trimmed = url.trim()
    val playlistId = parsePlaylistId(trimmed)
    val videoId = runCatching {
        val uri = java.net.URI(trimmed)
        uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { param ->
            val pair = param.split('=', limit = 2)
            if (pair.firstOrNull()?.equals("v", ignoreCase = true) == true) pair.getOrNull(1) else null
        } ?: uri.path.orEmpty().substringAfterLast('/').takeIf { VIDEO_ID_REGEX.matches(it) }
    }.getOrNull()
    return when {
        !videoId.isNullOrBlank() -> "v:$videoId"
        playlistId.isNotBlank() -> "p:$playlistId"
        else -> trimmed.trimEnd('/')
    }
}

internal fun youtubeResultToMediaInfo(result: YouTubeResult): MediaInfo = MediaInfo(
    url = result.url,
    title = result.title,
    channel = result.channel,
    thumbnail = highResYouTubeThumb(result.thumbnail),
    duration = result.durationSeconds,
    playlist = result.type == "playlist",
    count = if (result.type == "playlist") 0 else 1
)

internal fun youTubePlaylistToMediaInfo(preview: YouTubePlaylistPreview, selectedTracks: List<YouTubeResult> = preview.tracks): MediaInfo = MediaInfo(
    url = preview.url,
    title = preview.title,
    channel = preview.channel,
    thumbnail = highResYouTubeThumb(preview.thumbnail),
    duration = selectedTracks.sumOf { it.durationSeconds },
    playlist = true,
    entries = selectedTracks.map(::youtubeResultToMediaInfo),
    count = selectedTracks.size
)

/** YouTube Music WEB_REMIX discovery; this path uses no Data API key/quota. */
internal suspend fun searchYouTube(query: String, type: String = "all"): List<YouTubeResult> = withContext(Dispatchers.IO) {
    val cleanQuery = query.trim().replace(Regex("\\s+"), " ").take(100)
    require(cleanQuery.length >= 2) { "Enter at least 2 characters." }
    val filter = when (type) {
        "songs" -> "EgWKAQIIAWoKEAkQChAFEAMQBA=="
        "videos" -> "EgWKAQIQAWoKEAkQChAFEAMQBA=="
        "artists", "channels" -> "EgWKAQIgAWoKEAkQChAFEAMQBA=="
        "playlists" -> "EgWKAQIoAWoKEAkQChAFEAMQBA=="
        "all" -> null
        else -> error("Unsupported YouTube search type.")
    }
    try {
        parseYouTubeMusicResults(youTubeMusic("search", JSONObject().put("query", cleanQuery).apply { if (filter != null) put("params", filter) }), type)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (failure.message?.startsWith("YouTube Music") == true) throw failure
        throw IllegalStateException("YouTube Music search failed. Check your connection and try again.", failure)
    }
}

/** Fast playlist track listing via WEB_REMIX browse endpoint (no yt-dlp cold start). */
internal suspend fun fetchYouTubePlaylist(urlOrId: String, fallback: YouTubeResult? = null): YouTubePlaylistPreview = withContext(Dispatchers.IO) {
    val playlistId = parsePlaylistId(urlOrId)
    require(playlistId.isNotBlank()) { "Could not read this playlist ID." }
    val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
    val root = youTubeMusic("browse", JSONObject().put("browseId", browseId))
    parseYouTubePlaylistBrowse(root, playlistId, fallback)
}

/** Resolve YouTube Music's generated RD mixes through their seed song's radio queue. */
internal suspend fun fetchYouTubeRadioPlaylist(fallback: YouTubeResult): YouTubePlaylistPreview = withContext(Dispatchers.IO) {
    val searchText = listOf(fallback.title, fallback.channel).filter(String::isNotBlank).joinToString(" ")
    val titleKey = normalizeRadioTitle(fallback.title)
    val candidates = searchYouTube(searchText, "songs")
    val seed = candidates.firstOrNull { normalizeRadioTitle(it.title) == titleKey }
        ?: candidates.firstOrNull {
            val candidateTitle = normalizeRadioTitle(it.title)
            candidateTitle.contains(titleKey) || titleKey.contains(candidateTitle)
        }
        ?: error("Could not find the song behind this YouTube mix.")

    val radioId = "RDAMVM${seed.id}"
    val root = youTubeMusic(
        "next",
        JSONObject()
            .put("videoId", seed.id)
            .put("playlistId", radioId)
            .put("isAudioOnly", true),
    )
    val rows = mutableListOf<JSONObject>()
    collectObjects(root, "playlistPanelVideoRenderer", rows)
    val seen = HashSet<String>()
    val tracks = rows.mapNotNull { row ->
        val videoId = row.optString("videoId")
        val title = row.optJSONObject("title")?.let(::rendererText).orEmpty().trim()
        if (videoId.isBlank() || title.isBlank() || !seen.add(videoId)) return@mapNotNull null
        val thumbs = findArray(row, "thumbnails")
        val thumbnail = (0 until thumbs.length()).mapNotNull { thumbs.optJSONObject(it)?.optString("url") }
            .lastOrNull { it.startsWith("http") }.orEmpty()
        val channel = row.optJSONObject("shortBylineText")?.let(::rendererText)
            ?: row.optJSONObject("longBylineText")?.let(::rendererText)
            ?: ""
        val duration = row.optJSONObject("lengthText")?.let(::rendererText)?.let(::parseDurationSeconds) ?: 0L
        YouTubeResult(
            id = videoId,
            type = "video",
            title = title,
            channel = channel,
            thumbnail = highResYouTubeThumb(thumbnail, 360),
            url = "https://music.youtube.com/watch?v=$videoId",
            durationSeconds = duration,
            badge = "SONG",
        )
    }
    check(tracks.isNotEmpty()) { "YouTube did not return tracks for this mix." }
    YouTubePlaylistPreview(
        id = radioId,
        title = fallback.title,
        channel = fallback.channel,
        thumbnail = highResYouTubeThumb(fallback.thumbnail, 720),
        itemCountText = "${tracks.size} tracks",
        url = "https://music.youtube.com/playlist?list=$radioId",
        tracks = tracks,
    )
}

private fun normalizeRadioTitle(value: String): String = value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

internal fun parseYouTubePlaylistBrowse(root: JSONObject, playlistId: String, fallback: YouTubeResult? = null): YouTubePlaylistPreview {
    val headerList = mutableListOf<JSONObject>()
    collectObjects(root, "musicResponsiveHeaderRenderer", headerList)
    if (headerList.isEmpty()) collectObjects(root, "musicDetailHeaderRenderer", headerList)
    val header = headerList.firstOrNull()
    val headerTitle = header?.optJSONObject("title")?.let(::rendererText).orEmpty().ifBlank { fallback?.title.orEmpty() }.ifBlank { "YouTube Playlist" }
    val headerSub = buildList {
        header?.optJSONObject("straplineTextOne")?.let(::rendererText)?.takeIf(String::isNotBlank)?.let(::add)
        header?.optJSONObject("subtitle")?.let(::rendererText)?.takeIf(String::isNotBlank)?.let(::add)
        header?.optJSONObject("secondSubtitle")?.let(::rendererText)?.takeIf(String::isNotBlank)?.let(::add)
    }.joinToString(" · ")
    val channel = headerSub.split(Regex("[·•]")).map(String::trim)
        .firstOrNull { it.isNotBlank() && !it.equals("Playlist", true) && !it.matches(Regex("\\d{4}")) && !TRACK_COUNT_REGEX.containsMatchIn(it) && !VIEWS_REGEX.containsMatchIn(it) }
        ?: fallback?.channel.orEmpty()
    val headerThumbs = header?.let { findArray(it, "thumbnails") } ?: JSONArray()
    val headerThumb = (0 until headerThumbs.length()).mapNotNull { headerThumbs.optJSONObject(it)?.optString("url") }
        .lastOrNull { it.startsWith("http") }?.let { highResYouTubeThumb(it, 720) }
        ?: fallback?.thumbnail.orEmpty()

    val shelfList = mutableListOf<JSONObject>()
    collectObjects(root, "musicPlaylistShelfRenderer", shelfList)
    if (shelfList.isEmpty()) collectObjects(root, "musicShelfRenderer", shelfList)
    val rowParent: Any = shelfList.firstOrNull() ?: root
    val renderers = mutableListOf<JSONObject>()
    collectObjects(rowParent, "musicResponsiveListItemRenderer", renderers)
    val seen = HashSet<String>()
    val tracks = renderers.mapNotNull { row ->
        val columns = row.optJSONArray("flexColumns") ?: JSONArray()
        val texts = (0 until columns.length()).map { i ->
            columns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")?.let(::rendererText).orEmpty()
        }
        val fixedColumns = row.optJSONArray("fixedColumns") ?: JSONArray()
        val fixedTexts = (0 until fixedColumns.length()).map { i ->
            fixedColumns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                ?.optJSONObject("text")?.let(::rendererText).orEmpty()
        }
        val title = texts.firstOrNull().orEmpty().trim()
        val videoId = findString(row, "videoId")
        if (videoId.isBlank() || title.isBlank() || !seen.add(videoId)) return@mapNotNull null
        val thumbs = findArray(row, "thumbnails")
        val thumb = (0 until thumbs.length()).mapNotNull { thumbs.optJSONObject(it)?.optString("url") }
            .lastOrNull { it.startsWith("http") }?.let { highResYouTubeThumb(it, 360) }.orEmpty()
        val allMeta = (texts.drop(1) + fixedTexts).filter(String::isNotBlank)
        val duration = allMeta.firstNotNullOfOrNull { t -> parseDurationSeconds(t).takeIf { it > 0L } } ?: 0L
        val artist = allMeta.flatMap { it.split(Regex("[·•]")) }.map(String::trim)
            .firstOrNull { part ->
                part.isNotBlank() &&
                    !DURATION_REGEX.matches(part) &&
                    !VIEWS_REGEX.containsMatchIn(part) &&
                    !part.equals("Song", true) &&
                    !part.equals("Video", true)
            }.orEmpty()
        val views = allMeta.firstNotNullOfOrNull { t -> VIEWS_REGEX.find(t)?.groupValues?.getOrNull(1)?.trim() }.orEmpty()
        YouTubeResult(
            id = videoId,
            type = "video",
            title = title,
            channel = artist,
            thumbnail = thumb,
            url = "https://music.youtube.com/watch?v=$videoId",
            durationSeconds = duration,
            viewsText = views,
            badge = "SONG"
        )
    }
    val itemCount = TRACK_COUNT_REGEX.find(headerSub)?.groupValues?.getOrNull(1)?.trim()
        ?.takeIf(String::isNotBlank)
        ?: fallback?.itemCountText?.takeIf(String::isNotBlank)
        ?: if (tracks.isNotEmpty()) "${tracks.size} ${if (tracks.size == 1) "track" else "tracks"}" else ""
    val finalThumb = headerThumb.ifBlank { tracks.firstOrNull()?.thumbnail.orEmpty() }
    return YouTubePlaylistPreview(
        id = playlistId,
        title = headerTitle,
        channel = channel,
        thumbnail = finalThumb,
        itemCountText = itemCount,
        url = "https://music.youtube.com/playlist?list=$playlistId",
        tracks = tracks
    )
}

/** One WEB_REMIX request. Call it off the main thread. */
internal fun youTubeMusic(endpoint: String, body: JSONObject, language: String = Locale.getDefault().language.ifBlank { "en" }): JSONObject {
    val version = "1.20250101.01.00"
    val locale = Locale.getDefault()
    val region = locale.country.ifBlank { "IN" }
    val payload = body.put("context", JSONObject()
        .put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", version).put("hl", language).put("gl", region))
        .put("user", JSONObject().put("lockedSafetyMode", false))
        .put("request", JSONObject().put("useSsl", true)))
    val connection = (URL("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 8_000
        readTimeout = 10_000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("Origin", "https://music.youtube.com")
        setRequestProperty("X-Origin", "https://music.youtube.com")
        setRequestProperty("Referer", "https://music.youtube.com/")
        setRequestProperty("X-YouTube-Client-Name", "67")
        setRequestProperty("X-YouTube-Client-Version", version)
        setRequestProperty("Accept-Language", if (language == locale.language) locale.toLanguageTag() else language)
        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
    }
    try {
        connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val status = connection.responseCode
        val responseText = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) error(if (status == 429) "YouTube Music search is temporarily busy. Try again shortly." else "YouTube Music search is temporarily unavailable ($status).")
        return JSONObject(responseText)
    } finally {
        connection.disconnect()
    }
}

internal fun parseYouTubeMusicResults(root: JSONObject, requestedType: String): List<YouTubeResult> {
    val renderers = mutableListOf<JSONObject>()
    collectObjects(root, "musicResponsiveListItemRenderer", renderers)
    val seen = HashSet<String>()
    return renderers.mapNotNull { row ->
        val columns = row.optJSONArray("flexColumns") ?: JSONArray()
        val texts = (0 until columns.length()).map { i ->
            columns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")?.let(::rendererText).orEmpty()
        }
        val fixedColumns = row.optJSONArray("fixedColumns") ?: JSONArray()
        val fixedTexts = (0 until fixedColumns.length()).map { i ->
            fixedColumns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                ?.optJSONObject("text")?.let(::rendererText).orEmpty()
        }
        val title = texts.firstOrNull().orEmpty().trim()
        val videoId = findString(row, "videoId")
        val playlistId = findString(row, "playlistId")
        val browseId = findString(row, "browseId")
        val id = videoId.ifBlank { playlistId.ifBlank { browseId } }
        if (id.isBlank() || title.isBlank() || !seen.add(id)) return@mapNotNull null
        val resultType = when {
            videoId.isNotBlank() -> "video"
            playlistId.isNotBlank() -> "playlist"
            else -> "channel"
        }
        if (requestedType == "playlists" && resultType != "playlist") return@mapNotNull null
        if ((requestedType == "artists" || requestedType == "channels") && resultType != "channel") return@mapNotNull null
        val thumbs = findArray(row, "thumbnails")
        val rawThumb = (0 until thumbs.length()).mapNotNull { thumbs.optJSONObject(it)?.optString("url") }
            .lastOrNull { it.startsWith("http") }.orEmpty()
        val thumbnail = highResYouTubeThumb(rawThumb, if (resultType == "playlist") 544 else 480)
        val rawMeta = (texts.drop(1) + fixedTexts).filter(String::isNotBlank)
        val parts = rawMeta.flatMap { it.split(Regex("[·•]")) }.map(String::trim).filter(String::isNotBlank)
        val durationSeconds = parts.firstNotNullOfOrNull { p -> parseDurationSeconds(p).takeIf { it > 0L } } ?: 0L
        val viewsText = parts.firstNotNullOfOrNull { p -> VIEWS_REGEX.find(p)?.groupValues?.getOrNull(1)?.trim() }.orEmpty()
        val itemCountText = if (resultType == "playlist") {
            parts.firstNotNullOfOrNull { p -> TRACK_COUNT_REGEX.find(p)?.groupValues?.getOrNull(1)?.trim() }.orEmpty()
        } else ""
        val typeHint = parts.firstOrNull {
            it.equals("Song", true) || it.equals("Video", true) || it.equals("Podcast", true) ||
                it.equals("Episode", true) || it.equals("Playlist", true) || it.equals("Artist", true) ||
                it.equals("Album", true)
        }.orEmpty()
        val cleanChannelParts = parts.filterNot { p ->
            DURATION_REGEX.matches(p) ||
                VIEWS_REGEX.containsMatchIn(p) ||
                (resultType == "playlist" && TRACK_COUNT_REGEX.containsMatchIn(p)) ||
                p.equals("Song", true) || p.equals("Video", true) ||
                p.equals("Playlist", true) || p.equals("Artist", true)
        }.distinct()
        val channel = cleanChannelParts.joinToString(" · ")
        val badge = when {
            resultType == "playlist" -> "PLAYLIST"
            resultType == "channel" -> "ARTIST"
            typeHint.equals("Song", true) || requestedType == "songs" -> "SONG"
            typeHint.equals("Video", true) || requestedType == "videos" -> "VIDEO"
            else -> "VIDEO"
        }
        val url = when (resultType) {
            "playlist" -> "https://music.youtube.com/playlist?list=$id"
            "channel" -> "https://music.youtube.com/channel/$id"
            else -> "https://music.youtube.com/watch?v=$id"
        }
        YouTubeResult(
            id = id,
            type = resultType,
            title = title,
            channel = channel,
            thumbnail = thumbnail,
            url = url,
            durationSeconds = durationSeconds,
            viewsText = viewsText,
            itemCountText = itemCountText,
            badge = badge
        )
    }
}

internal fun rendererText(value: JSONObject): String {
    value.optString("simpleText").takeIf(String::isNotBlank)?.let { return it }
    val runs = value.optJSONArray("runs") ?: return ""
    return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
}

internal fun collectObjects(root: Any?, key: String, output: MutableList<JSONObject>) {
    when (root) {
        is JSONObject -> {
            root.optJSONObject(key)?.let { output += it }
            val keys = root.keys()
            while (keys.hasNext()) collectObjects(root.opt(keys.next()), key, output)
        }
        is JSONArray -> for (index in 0 until root.length()) collectObjects(root.opt(index), key, output)
    }
}

internal fun findString(root: Any?, key: String): String {
    when (root) {
        is JSONObject -> {
            root.optString(key).takeIf { it.isNotBlank() && it != "null" }?.let { return it }
            val keys = root.keys()
            while (keys.hasNext()) findString(root.opt(keys.next()), key).takeIf(String::isNotBlank)?.let { return it }
        }
        is JSONArray -> for (index in 0 until root.length()) findString(root.opt(index), key).takeIf(String::isNotBlank)?.let { return it }
    }
    return ""
}

private fun findArray(root: Any?, key: String): JSONArray {
    when (root) {
        is JSONObject -> {
            root.optJSONArray(key)?.let { return it }
            val keys = root.keys()
            while (keys.hasNext()) findArray(root.opt(keys.next()), key).takeIf { it.length() > 0 }?.let { return it }
        }
        is JSONArray -> for (index in 0 until root.length()) findArray(root.opt(index), key).takeIf { it.length() > 0 }?.let { return it }
    }
    return JSONArray()
}

internal fun openYouTubeLink(context: android.content.Context, url: String) {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
