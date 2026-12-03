package droidmap

/** A step of a path through the app: a destination, and what leads there when it is not a navigate call made on the step before. */
class PathStep(val id: String, val label: String, val via: String? = null)

/** How to get to [screen] (a screen or a destination): the shortest [path] from a start destination, or null; and its deep links. */
class ScreenPath(val screen: String, val destination: String?, val path: List<PathStep>?, val deepLinks: List<String>) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "screen" to screen, "destination" to destination,
        "path" to path?.map { s -> linkedMapOf("destination" to s.label, "via" to s.via).filterValues { it != null } },
        "deep_links" to deepLinks.ifEmpty { null },
    )
}

/**
 * The ways through the app's navigation, for finding a screen by hand: from the start destinations, each step a navigate
 * call made on the destination before it (in its content, or in the screen it shows), an action of an XML graph, or the
 * start of a nested graph. A navigate call made outside any destination (an app bar around the NavHost, a menu) can be
 * made from anywhere, so its target is one step from the start.
 */
class Reach(private val g: Graph) {
    private val dests = g.byKind("nav_destination").filter { it.attrs.bool("registered") }.associateBy { it.id }
    /** Screen id -> the destinations that show it. */
    private val shownBy = HashMap<String, MutableList<String>>()
    /** Destination id -> where its navigate calls lead. */
    private val next = HashMap<String, MutableList<String>>()
    /** Destinations that a navigate call outside any destination opens, with what makes the call. */
    private val anywhere = LinkedHashMap<String, String>()
    private val starts: List<String>

    init {
        for (e in g.edgesOf("shows")) if (e.source in dests) shownBy.getOrPut(e.target) { ArrayList() }.add(e.source)
        for (e in g.edgesOf("navigates_to").sortedWith(compareBy({ it.file }, { it.line }))) {
            if (e.target !in dests) continue
            val froms = origins(e)
            if (froms.isEmpty()) anywhere.putIfAbsent(e.target, g.label(e.source))
            for (f in froms) next.getOrPut(f) { ArrayList() }.add(e.target)
        }
        val hostStarts = ArrayList<String>()
        for (e in g.edgesOf("starts_at")) {
            if (e.target !in dests) continue
            if (e.source in dests) next.getOrPut(e.source) { ArrayList() }.add(e.target) // entering a nested graph lands on its start
            else hostStarts.add(e.target)
        }
        for (d in dests.values) if (d.attrs.bool("menu_item")) anywhere.putIfAbsent(d.id, "a menu")
        starts = (dests.values.filter { it.attrs.bool("start") }.map { it.id } + hostStarts).distinct().sorted()
    }

    /**
     * The destinations a navigate call [e] is made on: the one whose content it is in, the one an XML action belongs to, or
     * those that show the screen it is in; none when it is made outside any destination.
     */
    fun origins(e: Edge): List<String> {
        val from = e.attrs.str("from")?.takeIf { it in dests }
        return when {
            from != null -> listOf(from)
            e.source in dests -> listOf(e.source)
            else -> shownBy[e.source].orEmpty()
        }
    }

    /** The destinations that show [id] (a screen), or [id] itself when it is a destination. */
    fun destinationsOf(id: String): List<String> = if (id in dests) listOf(id) else shownBy[id].orEmpty().distinct().sorted()

    /** The shortest path from a start destination to [target], or null when none is known. Nested graphs are left out of it. */
    fun pathTo(target: String): List<PathStep>? {
        if (target !in dests) return null
        val prev = HashMap<String, Pair<String?, String?>>() // destination -> (the one before, what leads there)
        val queue = ArrayDeque<String>()
        for (s in starts) { prev[s] = null to null; queue.add(s) }
        while (queue.isNotEmpty()) {
            val d = queue.removeFirst()
            if (d == target) break
            for (n in next[d].orEmpty()) if (n !in prev) { prev[n] = d to null; queue.add(n) }
            // Nobody is on a nested graph itself, only on its start, which is where the calls made anywhere are made from.
            if (dests.getValue(d).attrs.bool("graph")) continue
            for ((n, via) in anywhere) if (n !in prev) { prev[n] = d to via; queue.add(n) }
        }
        if (target !in prev) return null
        val out = ArrayList<PathStep>() // from the target back
        var at: String? = target
        while (at != null) {
            val (before, how) = prev.getValue(at)
            val n = dests.getValue(at)
            if (n.attrs.bool("graph") && out.isNotEmpty()) {
                // A nested graph is a container: the user sees its start destination, the step after it, which takes what led there.
                val after = out.last()
                if (how != null && after.via == null) out[out.size - 1] = PathStep(after.id, after.label, how)
            } else out.add(PathStep(at, n.label, how))
            at = before
        }
        return out.reversed()
    }

    /** How to get to each of [ids] (screens or destinations), in order; nodes that no destination shows are left out. */
    fun paths(ids: List<String>): List<ScreenPath> {
        val out = ArrayList<ScreenPath>()
        val done = HashSet<String>()
        for (id in ids) {
            val ds = destinationsOf(id).filter { done.add(it) }
            if (ds.isEmpty()) continue
            // The destination with the shortest path, and the deep links of all of them.
            val best = ds.map { it to pathTo(it) }.minByOrNull { it.second?.size ?: Int.MAX_VALUE }!!
            val links = ds.flatMap { dests.getValue(it).attrs.strings("deep_link_uris") }.distinct()
            out.add(ScreenPath(g.label(id), best.first.takeIf { it != id }?.let { g.label(it) }, best.second, links))
        }
        return out
    }
}

/** A screen's path as `home` → `detail/{id}`, with what leads to a step when that is not the step before, and its deep links. */
fun ScreenPath.describe(markdown: Boolean): String {
    fun code(s: String) = if (markdown) "`$s`" else s
    val path = this.path
    val steps = path?.joinToString(if (markdown) " → " else " -> ") { s -> code(s.label) + (s.via?.let { " (from ${code(it)})" } ?: "") }
    val way = when {
        path == null || steps == null -> "no path found: nothing droidmap can follow leads to ${code(destination ?: screen)}"
        path.size == 1 -> "$steps, a start destination"
        else -> steps
    }
    val links = deepLinks.take(2).joinToString(" or ") { code(it) }
    return if (links.isEmpty()) way else "$way; or open $links"
}
