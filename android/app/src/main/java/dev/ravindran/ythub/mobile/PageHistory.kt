package dev.ravindran.ythub.mobile

private val rootPages = setOf("Home", "Explore", "Library", "Downloads")

/**
 * The pages to step back through after opening [to] from [from]. Dock pages start a new path, and
 * reopening a page already on the path returns to that point, so Back can never go round in circles.
 */
internal fun openedFrom(path: List<String>, from: String, to: String): List<String> {
    val current = if (from in rootPages) listOf(from) else if (from == to) path else path + from
    val revisited = current.indexOf(to)
    return if (revisited >= 0) current.take(revisited) else current
}
