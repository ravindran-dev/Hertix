package dev.ravindran.ythub.mobile

import java.time.LocalDate

data class Recap(
    val from: String, val to: String, val totalMs: Long, val days: Int,
    val tracks: List<Pair<String, Long>>, val artists: List<Pair<String, Long>>, val albums: List<Pair<String, Long>>,
    val busiestDay: String?,
    val topSongs: List<Pair<LocalTrack, Long>> = emptyList(),
    val songCount: Int = 0, val artistCount: Int = 0,
    /** Longest run of consecutive listening days inside the period. */
    val streak: Int = 0,
    /** Time heard in the period of the same length just before this one. */
    val previousMs: Long = 0,
    /** Chart bars, oldest first: one per day, or one per month for long periods. */
    val bars: List<Pair<LocalDate, Long>> = emptyList(), val monthly: Boolean = false,
    /** True for the all-time view, where every amount is a number of plays rather than milliseconds. */
    val byPlays: Boolean = false,
) {
    fun amount(value: Long) = if (byPlays) "$value ${if (value == 1L) "play" else "plays"}" else ListeningStats.duration(value)
    val enough get() = if (byPlays) totalMs > 0 else totalMs >= 60_000
}

/** Totals come only from time actually heard, stored per day on this device. */
internal object ListeningStats {
    private const val KEEP_DAYS = 400L

    fun add(log: Map<String, Map<String, Long>>, day: LocalDate, trackId: String, ms: Long): Map<String, Map<String, Long>> {
        val key = day.toString()
        val today = log[key].orEmpty()
        val cutoff = day.minusDays(KEEP_DAYS).toString()
        return log.filterKeys { it >= cutoff } + (key to today + (trackId to (today[trackId] ?: 0) + ms))
    }

    /** The last [days] days ending [today], inclusive. */
    fun recap(state: MusicState, days: Int, today: LocalDate): Recap {
        val from = today.minusDays(days - 1L).toString()
        val to = today.toString()
        val window = state.listening.filterKeys { it in from..to }
        val perTrack = mutableMapOf<String, Long>()
        window.values.forEach { day -> day.forEach { (id, ms) -> perTrack[id] = (perTrack[id] ?: 0) + ms } }
        val byId = state.tracks.associateBy { it.id }
        fun top(name: (LocalTrack) -> String, unknown: String) = perTrack.entries
            .mapNotNull { (id, ms) -> byId[id]?.let(name)?.takeIf { it.isNotBlank() && it != unknown }?.let { it to ms } }
            .groupBy({ it.first }, { it.second }).map { it.key to it.value.sum() }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first }).take(5)
        fun dayTotal(date: LocalDate) = window[date.toString()]?.values?.sum() ?: 0L
        val start = today.minusDays(days - 1L)
        val monthly = days > 31
        val bars = if (!monthly) (0 until days).map { start.plusDays(it.toLong()).let { d -> d to dayTotal(d) } }
        else (11 downTo 0).map { today.withDayOfMonth(1).minusMonths(it.toLong()) }.map { month ->
            val prefix = month.toString().take(7)
            month to window.filterKeys { it.startsWith(prefix) }.values.sumOf { it.values.sum() }
        }
        var run = 0; var streak = 0
        (0 until days).forEach { run = if (dayTotal(start.plusDays(it.toLong())) > 0) run + 1 else 0; streak = maxOf(streak, run) }
        val previous = state.listening.filterKeys { it >= start.minusDays(days.toLong()).toString() && it < from }.values.sumOf { it.values.sum() }
        val songs = perTrack.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .mapNotNull { (id, ms) -> byId[id]?.let { it to ms } }
        return Recap(
            from, to, perTrack.values.sum(), window.count { it.value.isNotEmpty() },
            songs.map { it.first.title to it.second }.take(5),
            top({ it.artist }, "Unknown artist"), top({ it.album }, "Unknown album"),
            window.maxByOrNull { it.value.values.sum() }?.takeIf { it.value.isNotEmpty() }?.key,
            songs.take(5), songs.size, songs.map { it.first.artist }.filter { it.isNotBlank() && it != "Unknown artist" }.distinct().size,
            streak, previous, bars, monthly,
        )
    }

    /**
     * Everything in the play history, which predates time tracking. It holds play counts only,
     * so nothing here is converted into an invented listening time.
     */
    fun allTime(state: MusicState, today: LocalDate, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Recap {
        val byId = state.tracks.associateBy { it.id }
        val played = state.history.filterValues { it.count > 0 }
        val songs = played.entries.mapNotNull { (id, record) -> byId[id]?.let { it to record.count.toLong() } }
            .sortedWith(compareByDescending<Pair<LocalTrack, Long>> { it.second }.thenBy { it.first.title })
        fun top(name: (LocalTrack) -> String, unknown: String) = songs.filter { name(it.first).isNotBlank() && name(it.first) != unknown }
            .groupBy({ name(it.first) }, { it.second }).map { it.key to it.value.sum() }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first }).take(5)
        val earliest = played.values.mapNotNull { it.lastPlayed.takeIf { at -> at > 0 } }.minOrNull()
        val from = earliest?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
        return Recap(
            from.toString(), today.toString(), played.values.sumOf { it.count.toLong() }, 0, // includes songs since removed from the library
            songs.take(5).map { it.first.title to it.second }, top({ it.artist }, "Unknown artist"), top({ it.album }, "Unknown album"), null,
            songs.take(5), played.size, songs.map { it.first.artist }.filter { it.isNotBlank() && it != "Unknown artist" }.distinct().size,
            byPlays = true,
        )
    }

    fun duration(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
    }
}
