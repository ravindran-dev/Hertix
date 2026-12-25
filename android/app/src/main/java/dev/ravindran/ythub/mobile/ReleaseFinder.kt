package dev.ravindran.ythub.mobile

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Reads an artist's own YouTube Music page. Names are matched exactly, so a label or a namesake is never followed. */
internal object ReleaseFinder {
    private const val ARTIST_SEARCH = "EgWKAQIgAWoKEAkQChAFEAMQBA=="

    suspend fun artistChannel(name: String): String? = withContext(Dispatchers.IO) {
        val rows = mutableListOf<JSONObject>()
        collectObjects(youTubeMusic("search", JSONObject().put("query", name).put("params", ARTIST_SEARCH), "en"), "musicResponsiveListItemRenderer", rows)
        rows.firstNotNullOfOrNull { row ->
            val column = row.optJSONArray("flexColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
            val id = row.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            id.takeIf { it.startsWith("UC") && column != null && rendererText(column).trim().equals(name, ignoreCase = true) }
        }
    }

    /** The album and the single shelves, newest first. */
    suspend fun shelves(channel: String, artist: String): List<List<Release>> = withContext(Dispatchers.IO) {
        parseShelves(youTubeMusic("browse", JSONObject().put("browseId", channel), "en"), artist)
    }

    private fun parseShelves(page: JSONObject, artist: String): List<List<Release>> {
        val shelves = mutableListOf<JSONObject>()
        collectObjects(page, "musicCarouselShelfRenderer", shelves)
        return shelves.map { shelf ->
            val cards = mutableListOf<JSONObject>()
            collectObjects(shelf, "musicTwoRowItemRenderer", cards)
            cards.mapNotNull { card ->
                val id = card.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
                val title = card.optJSONObject("title")?.let(::rendererText).orEmpty().trim()
                val year = Regex("\\b(?:19|20)\\d{2}\\b").find(card.optJSONObject("subtitle")?.let(::rendererText).orEmpty())?.value?.toInt() ?: 0
                if (id.startsWith("MPREb") && title.isNotBlank()) Release(id, title, artist, year, findString(card, "playlistId")) else null
            }
        }.filter { it.isNotEmpty() }
    }

    /** A single opens as one song; anything longer opens as a playlist. */
    suspend fun link(release: Release): String? = withContext(Dispatchers.IO) {
        val rows = mutableListOf<JSONObject>()
        collectObjects(youTubeMusic("browse", JSONObject().put("browseId", release.id), "en"), "musicResponsiveListItemRenderer", rows)
        val songs = rows.map { findString(it, "videoId") }.filter(String::isNotBlank).distinct()
        when {
            songs.size == 1 -> "https://music.youtube.com/watch?v=${songs[0]}"
            release.playlistId.isNotBlank() -> "https://music.youtube.com/playlist?list=${release.playlistId}"
            else -> null
        }
    }
}
