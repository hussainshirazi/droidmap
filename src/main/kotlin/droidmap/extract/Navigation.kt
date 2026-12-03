package droidmap.extract

import droidmap.Arg
import droidmap.Call
import droidmap.Code
import droidmap.Fn
import droidmap.Graph
import droidmap.KotlinReader
import droidmap.Project
import droidmap.Source
import droidmap.Type
import droidmap.WILD
import droidmap.arg
import droidmap.find
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiReferenceExpression
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

private val DEST_CALLS = setOf("composable", "dialog", "navigation", "bottomSheet", "activity", "entry")
private val START_ARGS = setOf("startDestination", "startKey", "startRoute")
private val BACKSTACK_STARTS = setOf("rememberNavBackStack", "NavBackStack")
/** How many helpers deep a route is followed: onClick = { openItem(id) } -> openItem -> goTo -> navigate. */
private const val MAX_HELPER_DEPTH = 5
/** XML elements with an android:id that are not destinations. */
private val NOT_DESTINATIONS = setOf("action", "argument", "deepLink", "include")
private val R_ID = Regex("""^(?:[\w.]+\.)?R\.id\.(\w+)$""")
/** A Safe Args call: `HomeFragmentDirections.actionHomeToDetail(...)`, also inside a chain such as `.setItemId(5)`. */
private val DIRECTIONS = Regex("""\b([A-Z]\w*Directions)\s*\.\s*(\w+)\s*\(""")

/** {name} in a string route: one of its arguments. */
private val ROUTE_ARG = Regex("""\{(\w+)\}""")

/** How Safe Args names generated code, compared without case or underscores: action_home_to_detail and actionHomeToDetail are one name. */
private fun safeArgsKey(name: String) = name.replace("_", "").lowercase()
const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
const val APP_NS = "http://schemas.android.com/apk/res-auto"
const val TOOLS_NS = "http://schemas.android.com/tools"

fun destId(key: String) = "nav.dest::$key"

/** (path segments with "*" for arguments, query keys). */
fun routeSig(route: String): Pair<List<String>, Set<String>> {
    val path = route.substringBefore('?')
    val query = route.substringAfter('?', "")
    val segs = path.split('/').map { if ('{' in it || WILD in it) "*" else it }
    val keys = query.split('&').map { it.substringBefore('=') }.filter { it.isNotEmpty() && WILD !in it }.toSet()
    return segs to keys
}

fun routeMatches(dest: String, nav: String): Boolean {
    val (ds, dk) = routeSig(dest)
    val (ns, nk) = routeSig(nav)
    if (ds.size != ns.size) return false
    if (ds.zip(ns).any { (a, b) -> a != "*" && b != "*" && a != b }) return false
    return dk.containsAll(nk)
}

fun display(route: String) = route.replace(WILD, '*')

/** The resource name of a navigation graph file: nav_graph for res/navigation/nav_graph.xml. */
fun navGraphName(rel: String) = rel.substringAfterLast('/').removeSuffix(".xml")

/** Parses an XML file, or records it as unresolved and returns null. */
fun readXml(p: Project, g: Graph, rel: String, kind: String): Element? = try {
    secureXml(p.read(rel))
} catch (e: Exception) {
    g.addUnresolved(kind, rel, rel, null, "skipped: ${e.message?.take(80) ?: "invalid XML"}")
    null
}

/** XML parsing with DOCTYPE (and so entity expansion) refused. */
fun secureXml(text: String): Element? {
    val f = DocumentBuilderFactory.newInstance()
    f.isNamespaceAware = true
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    f.setFeature("http://xml.org/sax/features/external-general-entities", false)
    f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    f.isXIncludeAware = false
    f.isExpandEntityReferences = false
    val b = f.newDocumentBuilder()
    b.setErrorHandler(null)
    return b.parse(InputSource(StringReader(text))).documentElement
}

fun Element.childElements(): List<Element> {
    val out = ArrayList<Element>()
    val nodes = childNodes
    for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.let { out.add(it) }
    return out
}

fun Element.attr(ns: String, name: String): String? = getAttributeNS(ns, name).takeIf { it.isNotEmpty() }

/** Navigation: Compose Navigation (string and type-safe routes), Navigation 3 and XML graphs, and navigate() calls in Kotlin and Java. */
class NavScan(private val p: Project, private val code: Code, private val g: Graph) {
    private val index = code.index
    private val stringDests = LinkedHashMap<String, String>() // route pattern -> node id
    private val typeDests = LinkedHashMap<String, String>() // fq -> node id
    private val xmlIds = HashMap<String, String>()
    private val xmlActions = HashMap<String, String>()
    /** Safe Args: the Directions class of each destination (by [safeArgsKey]) to its actions (by [safeArgsKey]) and their targets. */
    private val directions = HashMap<String, HashMap<String, String>>()
    private val actionsByKey = HashMap<String, MutableSet<String>>()
    private val pendingStarts = ArrayList<Pair<String, Call>>()
    /** Each file's destination content lambdas, with the destination each one shows. */
    private val contents = HashMap<Source, MutableList<Pair<PsiElement, String>>>()
    private val files = code.sources.filter { !it.isTest }

    fun run() {
        val wrappers = destinationWrappers()
        for (s in files) {
            if (!s.isKotlin) continue
            val nav = usesNavigation(s)
            val koinEntries = s.importsFrom("org.koin.dsl.navigation3") // Koin's navigation<Key> { } is an entry
            for (call in s.calls) {
                if (call.isNew) continue
                if (koinEntries && call.name == "navigation" && call.typeArgs.isNotEmpty()) {
                    destination(s, call, "entry")
                    continue
                }
                if (nav && call.name.endsWith("NavigatorDestinationBuilder")) builtDestination(s, call)
                if (nav && call.name in DEST_CALLS) destination(s, call, call.name)
                else if (call.typeArgs.isNotEmpty()) wrappers[call.name]?.let { destination(s, call, it) }
            }
            if (s.importsFrom("androidx.navigation3")) handBuiltEntries(s)
        }
        xmlGraphs()
        menuItems()
        for (s in files) {
            navigateCalls(s)
            starts(s)
        }
        helperCalls()
        routeReferences()
        resourceIdUses()
    }

    /** XML destinations that a menu item opens by its id (bottom navigation or a drawer set up with setupWithNavController). */
    private fun menuItems() {
        if (xmlIds.isEmpty()) return
        for (rel in p.menuXmlPaths) {
            val items = readXml(p, g, rel, "menu_xml")?.getElementsByTagName("item") ?: continue
            for (i in 0 until items.length) {
                val key = (items.item(i) as Element).attr(ANDROID_NS, "id")?.substringAfter('/') ?: continue
                xmlIds[key]?.let { g.nodes.getValue(it).attrs["menu_item"] = true }
            }
        }
    }

    /** R.id.x in app code reaches an XML destination in ways other than navigate(), such as AppBarConfiguration(setOf(R.id.x)). */
    private fun resourceIdUses() {
        if (xmlIds.isEmpty()) return
        val counts = HashMap<String, Int>()
        for (s in files) for (key in s.resourceIds) counts.merge(key, 1, Int::plus)
        for ((key, nid) in xmlIds) counts[key]?.let { g.nodes.getValue(nid).attrs["references"] = it }
    }

    private fun fnNode(fn: Fn?): String? = fn?.let { nodeForFun(g, it, "function") }

    /**
     * Project functions that register a destination for their own type parameter, such as
     * `inline fun <reified T : NavKey> EntryProviderScope<in T>.slideUpEntry(...) { entry<T>(...) }`, by the
     * destination call they make: `slideUpEntry<Home> { }` registers Home as `entry<Home> { }` does. Wrappers of
     * wrappers count too.
     */
    private fun destinationWrappers(): Map<String, String> {
        val out = HashMap<String, String>()
        val inner = files.filter { it.isKotlin }.flatMap { s -> s.calls.filter { it.typeArgs.size == 1 && typeParamOfFn(it) } }
        do {
            var more = false
            for (c in inner) {
                val name = c.fn?.name ?: continue
                if (name in out || name in DEST_CALLS) continue
                val kind = if (c.name in DEST_CALLS && usesNavigation(c.src)) c.name else out[c.name] ?: continue
                out[name] = kind
                more = true
            }
        } while (more)
        return out
    }

    private val nav3 by lazy { files.any { it.importsFrom("androidx.navigation3") || it.importsFrom("org.koin.dsl.navigation3") } }

    /** Navigation's own API, or Wear OS's (SwipeDismissableNavHost and its composable). */
    private fun usesNavigation(s: Source) = s.importsFrom("androidx.navigation") || s.importsFrom("androidx.wear.compose.navigation")

    /** A destination built by hand, `ActivityNavigatorDestinationBuilder(navigator, Route::class, ...)`, as `activity<Route> { }` builds one. */
    private fun builtDestination(s: Source, call: Call) {
        val route = call.args.firstNotNullOfOrNull { (it.expr as? KtClassLiteralExpression)?.receiverExpression?.text } ?: return
        val common = mapOf("api" to "compose", "registered" to true, "graph" to flag(false), "dialog" to flag(call.name.startsWith("Dialog")),
            "deep_link" to flag(false))
        registered(s, call, typedDestination(s, call, route, common))
    }

    /** The call's type argument is a type parameter of the function it is in (`entry<T>` inside `fun <T> x()`). */
    private fun typeParamOfFn(call: Call): Boolean =
        (call.fn?.psi as? KtNamedFunction)?.typeParameters?.any { it.name == call.typeArgs.firstOrNull()?.name } == true

    private fun destination(s: Source, call: Call, name: String) {
        val api = if (name == "entry") "nav3" else "compose"
        val typeArg = call.typeArgs.firstOrNull()
        if (name == "entry" && typeArg == null) return
        if (typeArg != null && typeParamOfFn(call)) return // a wrapper's own entry<T>: its callers name the destinations
        val nid: String
        val deepLinks = call.args.arg("deepLinks")
        val common = mapOf("api" to api, "registered" to true, "graph" to flag(name == "navigation"), "dialog" to flag(name == "dialog"),
            "deep_link" to flag(deepLinks != null), "deep_link_uris" to deepLinkUris(deepLinks?.expr).ifEmpty { null })
        if (typeArg != null) {
            nid = typedDestination(s, call, typeArg.name, common)
        } else {
            // navigation(startDestination, route) takes the route second.
            val arg = call.args.arg("route", if (name == "navigation") 1 else 0) ?: return
            val v = code.eval.eval(arg.expr)
            if (v !is String) {
                if (name in setOf("composable", "dialog", "navigation")) {
                    g.addUnresolved("nav_route", arg.text.take(120), s.path, call.line, "route is not a constant")
                }
                return
            }
            nid = destId(display(v))
            // A route held in a constant (composable(SPENDING)) can be reached through other uses
            // of that constant, such as a list of bottom-bar tabs.
            val constant = when (val e = arg.expr) {
                is KtNameReferenceExpression -> e.getReferencedName()
                is KtDotQualifiedExpression -> (e.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
                else -> null
            }
            g.addNode(nid, "nav_destination", display(v), s.path, call.line, s.module,
                mapOf("route" to display(v), "style" to "string", "route_constant" to constant, "end_line" to call.endLine,
                    "arguments" to stringArguments(v, call)) + common)
            stringDests[v] = nid
        }
        registered(s, call, nid, graph = name == "navigation")
        if (name == "navigation") pendingStarts.add(nid to call)
    }

    /** The arguments of a string route: its {placeholders} and the names of its navArgument(...) entries. */
    private fun stringArguments(route: String, call: Call): List<String> {
        val names = ROUTE_ARG.findAll(route).map { it.groupValues[1] }.toSortedSet()
        for (c in PsiTreeUtil.findChildrenOfType(call.args.arg("arguments")?.psi, KtCallExpression::class.java)) {
            if ((c.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() != "navArgument") continue
            (code.eval.eval(KotlinReader.args(c.valueArgumentList).arg("name", 0)?.expr) as? String)?.let { names.add(it) }
        }
        return names.toList()
    }

    /** The arguments of a type-safe route: its constructor's properties, under their @SerialName when they have one. */
    private fun typeArguments(d: Type): List<String> =
        (d.ctors.firstOrNull()?.params ?: emptyList()).mapNotNull { p ->
            p.anns.find("SerialName")?.let { a -> code.eval.eval(a.args.arg("value", 0)?.expr) as? String } ?: p.name
        }.sorted()

    /** [graph]: a nested graph, whose content is its destinations, so it shows no screen of its own. */
    private fun registered(s: Source, call: Call, nid: String, graph: Boolean = false) {
        fnNode(call.fn)?.let { g.addEdge(it, nid, "registers", s.path, call.line) }
        call.lambda?.let {
            contents.getOrPut(s) { ArrayList() }.add(it to nid)
            if (!graph) screen(s, it, nid)
        }
    }

    /**
     * The destination whose content [call] is made in (the innermost one), as in
     * `composable(HOME) { HomeScreen(onOpen = { navController.navigate(DETAIL) }) }`: the user is on that destination when it runs.
     */
    private fun madeIn(s: Source, call: Call): String? =
        contents[s]?.filter { (lambda, _) -> call.isInside(lambda) }?.minByOrNull { it.first.textLength }?.second

    /** The destination of a type route (`composable<Home>`, `entry<Home>`, or a NavEntry for Home). */
    private fun typedDestination(s: Source, call: Call, typeName: String, common: Map<String, Any?>): String {
        val d = index.resolveType(typeName, s, call.psi)
        val fq = d?.fq ?: typeName
        val nid = destId(fq)
        // Navigation 3 keeps a key's values on the key itself: only Navigation's own type-safe routes have arguments by name.
        val arguments = if (d != null && common["api"] == "compose") typeArguments(d) else null
        g.addNode(nid, "nav_destination", fq.substringAfterLast('.'), d?.src?.path ?: s.path, d?.line ?: call.line,
            d?.src?.module ?: s.module, mapOf("route" to fq, "style" to "type", "resolved" to flag(d != null), "end_line" to (d?.endLine ?: call.endLine),
                "arguments" to arguments) + common)
        typeDests[fq] = nid
        if (d != null) nodeForClass(g, d, "nav_route")
        if (d != null && common["api"] == "compose" && call.args.arg("typeMap") == null) {
            unsupportedRouteProperties(index, d).ifEmpty { null }?.let {
                g.addMeta("nav_route_type_unsupported", linkedMapOf("route" to d.label, "properties" to it, "via" to "${call.name}<${d.label}>()",
                    "file" to s.path, "line" to call.line))
            }
        }
        return nid
    }

    /**
     * Navigation 3 entries built by hand in an entry provider: `when (key) { is Home -> NavEntry(key) { HomeScreen() } }`,
     * or `Home -> NavEntry(key) { ... }` for an object key. A branch that matches anything else (`else ->`) is not followed.
     */
    private fun handBuiltEntries(s: Source) {
        for (call in s.calls) {
            if (call.name != "NavEntry" || call.receiver != null || call.isNew) continue
            val branch = PsiTreeUtil.getParentOfType(call.psi, KtWhenEntry::class.java) ?: continue
            if (branch.expression?.textRange?.contains(call.psi.textRange) != true) continue
            val key = branch.conditions.firstNotNullOfOrNull { c ->
                when (c) {
                    is KtWhenConditionIsPattern -> c.typeReference?.text?.takeIf { !c.isNegated }
                    is KtWhenConditionWithExpression -> c.expression?.text
                    else -> null
                }
            }?.filterNot { it.isWhitespace() }?.removeSuffix("?") ?: continue
            if (!key.substringAfterLast('.').first().isUpperCase()) continue
            registered(s, call, typedDestination(s, call, key, mapOf("api" to "nav3", "registered" to true)))
        }
    }

    /** The URI of each `navDeepLink { uriPattern = ... }` or `navDeepLink<Route>(basePath = ...)` under [el], when it is a constant. */
    private fun deepLinkUris(el: PsiElement?): List<String> {
        if (el == null) return emptyList()
        val out = ArrayList<String>()
        for (c in PsiTreeUtil.findChildrenOfType(el, KtCallExpression::class.java)) {
            if ((c.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() != "navDeepLink") continue
            val exprs = PsiTreeUtil.findChildrenOfType(c, KtBinaryExpression::class.java)
                .filter { it.operationReference.text == "=" && it.left?.text == "uriPattern" }.map { it.right } +
                listOfNotNull(KotlinReader.args(c.valueArgumentList).arg("basePath", 0)?.expr)
            for (e in exprs) (code.eval.eval(e) as? String)?.let { out.add(it) }
        }
        return out
    }

    /** The screen a destination shows: the first project composable its content lambda calls. */
    private fun screen(s: Source, lambda: PsiElement, nid: String) {
        for (c in s.calls) {
            if (!c.isInside(lambda) || c.receiver != null || !c.name.first().isUpperCase()) continue
            val f = index.resolveMember(c.name, s, c.psi) as? Fn ?: continue
            val sid = nodeForFun(g, f, "screen") ?: continue
            g.addEdge(nid, sid, "shows", s.path, c.line)
            return
        }
    }

    // ----- XML graphs -----
    /** An action or start destination in an XML graph: [from] (a destination id) to the XML id [target]. */
    private class XmlLink(val rel: String, val from: String?, val action: String?, val target: String, val directions: String? = null, val pops: Boolean = false)

    private fun xmlGraphs() {
        val actions = ArrayList<XmlLink>()
        val starts = ArrayList<XmlLink>()
        for (rel in p.navXmlPaths) {
            val root = readXml(p, g, rel, "nav_xml") ?: continue
            if (root.localName != "navigation" && root.tagName != "navigation") continue
            xmlElement(root, rel, p.moduleOf(rel), actions, starts, root = true)
        }
        // Linked once every file is read: an action can point into another graph file (<include>).
        for (a in actions) {
            val tid = xmlIds[a.target] ?: destId("@id/${a.target}").also {
                g.addNode(it, "nav_destination", "@id/${a.target}", a.rel, null, null,
                    mapOf("route" to "@id/${a.target}", "style" to "xml", "api" to "xml", "registered" to false))
            }
            if (!a.action.isNullOrEmpty()) {
                xmlActions[a.action] = tid
                val key = safeArgsKey(a.action)
                actionsByKey.getOrPut(key) { LinkedHashSet() }.add(tid)
                a.directions?.let { directions.getOrPut(safeArgsKey(it)) { HashMap() }[key] = tid }
            }
            if (a.from != null) g.addEdge(a.from, tid, "navigates_to", a.rel, null, mapOf("action" to a.action?.ifEmpty { null }, "pops" to flag(a.pops)))
        }
        // A root graph without an id has no node: its start destination is marked instead.
        for (s in starts) xmlIds[s.target]?.let { if (s.from != null) g.addEdge(s.from, it, "starts_at", s.rel) else g.nodes.getValue(it).attrs["start"] = true }
    }

    /**
     * The class Safe Args generates for the actions of [el]: its class name (or else its id, or for a root
     * graph without one, the file name) followed by Directions, as HomeFragmentDirections or NavGraphDirections.
     */
    private fun directionsClass(el: Element, rel: String, root: Boolean): String? {
        val base = el.attr(ANDROID_NS, "name")?.substringAfterLast('.')?.substringAfterLast('$')
            ?: (el.attr(ANDROID_NS, "id")?.substringAfter('/') ?: navGraphName(rel).takeIf { root })
                ?.split('_')?.joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
            ?: return null
        return base + "Directions"
    }

    private fun xmlElement(el: Element, rel: String, module: String?, actions: MutableList<XmlLink>, starts: MutableList<XmlLink>, root: Boolean = false) {
        if (el.localName == "include") el.attr(APP_NS, "graph")?.let {
            g.addMeta("nav_includes", mapOf("from" to navGraphName(rel), "graph" to it.substringAfter('/')))
        }
        val raw = el.attr(ANDROID_NS, "id")?.takeIf { el.localName !in NOT_DESTINATIONS }
        var nid: String? = null
        if (raw != null) {
            val key = raw.substringAfter('/')
            nid = destId("@id/$key")
            val name = el.attr(ANDROID_NS, "name")
            g.addNode(nid, "nav_destination", "@id/$key", rel, null, module,
                mapOf("route" to "@id/$key", "style" to "xml", "api" to "xml", "registered" to true,
                    "graph" to flag(el.localName == "navigation"), "dialog" to flag(el.localName == "dialog"),
                    "deep_link" to flag(el.childElements().any { it.localName == "deepLink" }), "class_name" to name,
                    "deep_link_uris" to el.childElements().filter { it.localName == "deepLink" }.mapNotNull { it.attr(APP_NS, "uri") }.ifEmpty { null },
                    "arguments" to el.childElements().filter { it.localName == "argument" }.mapNotNull { it.attr(ANDROID_NS, "name") }.sorted()))
            xmlIds[key] = nid
            if (name != null && name in index.types) g.addEdge(nid, classId(name), "shows", rel)
        }
        val start = el.attr(APP_NS, "startDestination")
        if (start != null) starts.add(XmlLink(rel, nid, null, start.substringAfter('/')))
        for (child in el.childElements()) {
            if (child.localName == "action") {
                // An action with only popUpTo goes back to that destination (unless it pops that one too).
                val pops = child.attr(APP_NS, "destination") == null
                val target = child.attr(APP_NS, "destination")
                    ?: child.attr(APP_NS, "popUpTo")?.takeIf { child.attr(APP_NS, "popUpToInclusive") != "true" } ?: continue
                actions.add(XmlLink(rel, nid, child.attr(ANDROID_NS, "id")?.substringAfter('/'), target.substringAfter('/'), directionsClass(el, rel, root), pops))
            } else {
                xmlElement(child, rel, module, actions, starts)
            }
        }
    }

    // ----- navigate calls -----
    private fun typeChain(e: KtExpression): String? = when (e) {
        is KtNameReferenceExpression -> e.getReferencedName()
        is KtCallExpression -> if ((e.parent as? KtQualifiedExpression)?.selectorExpression == e) null
            else (e.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        is KtClassLiteralExpression -> e.receiverExpression?.text?.filterNot { it.isWhitespace() }
        is KtDotQualifiedExpression -> {
            val r = e.receiverExpression
            val sel = e.selectorExpression
            val left = if (r is KtNameReferenceExpression || r is KtDotQualifiedExpression) typeChain(r) else null
            val right = when (sel) {
                is KtNameReferenceExpression -> sel.getReferencedName()
                is KtCallExpression -> (sel.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
                else -> null
            }
            if (left != null && right != null) "$left.$right" else null
        }
        else -> null
    }

    /** A navigation argument to a destination node id, or (null, why not). */
    private fun target(s: Source, e: PsiElement?): Pair<String?, String?> {
        if (e == null) return null to "empty"
        R_ID.find(e.text.filterNot { it.isWhitespace() })?.let { m ->
            val key = m.groupValues[1]
            val nid = xmlActions[key] ?: xmlIds[key]
            return if (nid != null) nid to null else null to "R.id.$key matches no navigation XML id"
        }
        safeArgs(s, e)?.let { return it }
        val chain = (e as? KtExpression)?.let { typeChain(it) }
        if (chain != null && chain.substringAfterLast('.').firstOrNull()?.isUpperCase() == true) {
            val d = index.resolveType(chain, s, e)
            if (d != null) {
                val nid = typeDests[d.fq] ?: destId(d.fq).also { id ->
                    g.addNode(id, "nav_destination", d.name, d.src.path, d.line, d.src.module,
                        mapOf("route" to d.fq, "style" to "type", "registered" to false))
                    typeDests[d.fq] = id
                }
                return nid to null
            }
        }
        val v = code.eval.eval(e)
        if (v is String) {
            val (segs, _) = routeSig(v)
            if (segs.all { it == "*" }) return null to "route is dynamic"
            stringDests[v]?.let { return it to null }
            stringDests.entries.firstOrNull { routeMatches(it.key, v) }?.let { return it.value to null }
            val nid = destId(display(v))
            g.addNode(nid, "nav_destination", display(v), s.path, s.line(e), s.module,
                mapOf("route" to display(v), "style" to "string", "registered" to false))
            return nid to null
        }
        return null to "route is dynamic"
    }

    /**
     * A Safe Args action, `navigate(HomeFragmentDirections.actionHomeToDetail(id))`, also through a local
     * (`val action = ...; navigate(action)`): the action's target in the XML graph, matched by the generated
     * names. An action that only an enclosing graph has (a global action) is matched by its name alone, when
     * that is unique. Null when [e] is not a Safe Args call.
     */
    private fun safeArgs(s: Source, e: PsiElement): Pair<String?, String?>? {
        val m = DIRECTIONS.find(e.text) ?: plainName(e)?.let { n -> index.local(n, e)?.initializer?.text?.let { DIRECTIONS.find(it) } } ?: return null
        val (cls, fn) = m.destructured
        val key = safeArgsKey(fn)
        val tid = directions[safeArgsKey(cls)]?.get(key) ?: actionsByKey[key]?.singleOrNull()
        return if (tid != null) tid to null else null to "$cls.$fn() matches no navigation XML action"
    }

    /** Functions that navigate to one of their own parameters: fun go(route: String) = navigate(route). */
    private class Helper(val fn: Fn, val param: String, val index: Int)
    private val helpers = ArrayList<Helper>()

    private fun navigateCalls(s: Source) {
        val navFile = usesNavigation(s)
        for (call in s.calls) {
            if (call.isNew || (call.name != "navigate" && call.name != "add")) continue
            val receiver = call.receiverName
            // backStack.add(Key) navigates in Navigation 3; in a project without it, a back stack is a list of its own.
            if (call.name == "add" && !(nav3 && receiver != null && "backstack" in receiver.lowercase())) continue
            val arg = call.args.arg("route", 0) ?: call.args.arg("key") ?: call.args.arg("resId") ?: continue
            val (nid, reason) = target(s, arg.expr)
            if (nid == null) {
                val helper = passedOn(call, arg.expr)
                if (helper != null) {
                    helpers.add(helper)
                } else if (navFile || (receiver != null && "nav" in receiver.lowercase())) {
                    g.addUnresolved("nav_target", arg.text.take(120), s.path, call.line, reason ?: "unknown")
                }
                continue
            }
            fnNode(call.fn)?.let { g.addEdge(it, nid, "navigates_to", s.path, call.line, mapOf("from" to madeIn(s, call))) }
        }
    }

    /** `route` in navigate(route): an unqualified name. */
    private fun plainName(e: PsiElement?): String? = when (e) {
        is KtNameReferenceExpression -> e.getReferencedName()
        is PsiReferenceExpression -> if (e.qualifierExpression == null) e.referenceName else null
        else -> null
    }

    /** A function that passes its parameter [e] on: (the function, the parameter's name, its position), or null. */
    private fun passedOn(call: Call, e: PsiElement?): Helper? {
        val fn = call.fn ?: return null
        val pname = plainName(e) ?: return null
        val pindex = fn.params.indexOfFirst { it.name == pname }
        return if (pindex >= 0 && index.local(pname, call.psi) == null) Helper(fn, pname, pindex) else null
    }

    /**
     * Calls to navigation helpers, resolved through the argument passed for the route parameter. A helper
     * that passes its own parameter to another helper is a helper too, followed up to [MAX_HELPER_DEPTH] levels.
     */
    private fun helperCalls() {
        val seen = helpers.mapTo(HashSet()) { it.fn }
        var level: List<Helper> = helpers
        var depth = 0
        while (level.isNotEmpty() && depth++ < MAX_HELPER_DEPTH) {
            val byName = level.groupBy { it.fn.name }
            val next = ArrayList<Helper>()
            for (s in files) for (call in s.calls) {
                val hs = byName[call.name] ?: continue
                if (call.isNew) continue
                val callee = index.resolveMember(call.name, s, call.psi) as? Fn
                val h = hs.firstOrNull { it.fn === callee } ?: hs.singleOrNull() ?: continue
                if (call.fn === h.fn) continue
                val arg = call.args.arg(h.param, h.index) ?: continue
                val (nid, reason) = target(s, arg.expr)
                if (nid == null) {
                    val outer = passedOn(call, arg.expr)
                    if (outer != null) { if (seen.add(outer.fn)) next.add(outer) }
                    else g.addUnresolved("nav_target", "${call.name}(${arg.text.take(100)})", s.path, call.line, reason ?: "unknown")
                    continue
                }
                fnNode(call.fn)?.let { g.addEdge(it, nid, "navigates_to", s.path, call.line, mapOf("via" to h.fn.name, "from" to madeIn(s, call))) }
            }
            level = next
        }
    }

    private fun starts(s: Source) {
        class Start(val arg: Arg, val call: Call, val at: PsiElement)
        val found = ArrayList<Start>()
        for (call in s.calls) {
            // NavHost(startDestination = ...), rememberNavBackStack(Home) and NavHost(navController, "home");
            // a graph's own start is linked with the graph below.
            if (call.name != "navigation") for (a in call.args) if (a.name in START_ARGS) found.add(Start(a, call, a.psi))
            if (call.name in BACKSTACK_STARTS) call.args.arg(null, 0)?.let { found.add(Start(it, call, call.psi)) }
            if (call.name == "NavHost" || call.name == "SwipeDismissableNavHost") {
                call.args.arg("startDestination", 1)?.takeIf { it.name == null }?.let { found.add(Start(it, call, call.psi)) }
            }
        }
        for (st in found) {
            val (nid, _) = target(s, st.arg.expr)
            val src = fnNode(st.call.fn)
            if (nid != null && src != null) g.addEdge(src, nid, "starts_at", s.path, s.line(st.at))
        }
        for ((nid, call) in pendingStarts) {
            if (call.src !== s) continue
            val a = call.args.arg("startDestination", 0) ?: continue
            val (tid, _) = target(s, a.expr)
            if (tid != null) g.addEdge(nid, tid, "starts_at", s.path, call.line)
        }
    }

    /** Uses of each type route (or route constant) outside its declaration and its registration. */
    private fun routeReferences() {
        val constants = stringDests.values.mapNotNull { nid -> g.nodes[nid]?.attrs?.get("route_constant")?.let { nid to it as String } }
        if (typeDests.isEmpty() && constants.isEmpty()) return
        val counts = code.references(includeTests = false)
        fun refs(nid: String, name: String) {
            val regs = g.inEdges(nid).count { it.kind == "registers" }
            g.nodes[nid]!!.attrs["references"] = maxOf(0, (counts[name] ?: 0) - regs)
        }
        for ((fq, nid) in typeDests) refs(nid, fq.substringAfterLast('.'))
        for ((nid, name) in constants) refs(nid, name)
    }
}
