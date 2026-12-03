package droidmap

import droidmap.extract.navGraphName

/**
 * The rules that run over a built graph. Each finding names its rule, so it can be configured in
 * .droidmap.toml ([rules] rule-id = "error" | "warning" | "info" | "off").
 */
enum class Rule(val id: String, val severity: String, val description: String) {
    ROOM_MIGRATION_PATH("room-migration-path", "error", "Every known schema version has a migration path to the current version"),
    ROOM_MIGRATION_SQL("room-migration-sql", "error", "A manual migration's SQL, replayed on the schema files, runs and produces the tables Room expects for the new version"),
    ROOM_SCHEMA_MISSING("room-schema-missing", "warning", "Schema JSON is exported for the current version and every version before it"),
    ROOM_SCHEMA_STALE("room-schema-stale", "warning", "The entities match the schema JSON of the database's current version (else the version was not bumped)"),
    ROOM_SCHEMA_CHANGED("room-schema-changed", "warning", "With --base: no schema JSON of a version that existed there has changed (a shipped schema must never change)"),
    ROOM_MIGRATION_UNTESTED("room-migration-untested", "warning", "Every migration step is run by a MigrationTestHelper test"),
    ROOM_MIGRATION_UNUSED("room-migration-unused", "warning", "Every manual Migration is used by app code (for example in addMigrations), not only by tests"),
    ROOM_DESTRUCTIVE_FALLBACK("room-destructive-fallback", "warning", "fallbackToDestructiveMigration deletes user data when a migration is missing"),
    ROOM_INSERT_REPLACE("room-insert-replace", "off", "@Insert/@Upsert with OnConflictStrategy.REPLACE deletes and re-inserts rows"),
    NAV_UNKNOWN_TARGET("nav-unknown-target", "error", "navigate() to a route or key that no destination registers"),
    NAV_UNREACHABLE("nav-unreachable", "warning", "A destination that nothing navigates to, starts at, deep-links to, opens from a menu or references"),
    NAV_ARGUMENT_MISSING("nav-argument-missing", "warning", "A ViewModel reads a SavedStateHandle key that no destination showing it has as an argument, so it is always null there"),
    NAV_DEEPLINK_NOT_IN_MANIFEST("nav-deeplink-not-in-manifest", "warning", "A navigation deep link whose scheme and host no activity's intent filter accepts, so the link does not open the app"),
    HILT_APP_NOT_REGISTERED("hilt-app-not-registered", "error", "@AndroidEntryPoint classes without a @HiltAndroidApp Application that the manifest names: a crash when they open"),
    HILT_FRAGMENT_HOST("hilt-fragment-host", "error", "An @AndroidEntryPoint fragment hosted by an activity that is not @AndroidEntryPoint: a crash when the fragment is attached"),
    WORKMANAGER_SETUP("workmanager-setup", "warning", "@HiltWorker classes that nothing gives HiltWorkerFactory to, or a Configuration.Provider that the default WorkManager initializer bypasses"),
    HILT_MISSING_BINDING("hilt-missing-binding", "warning", "An injected project type with no @Inject constructor, @Provides or @Binds"),
    HILT_DUPLICATE_BINDING("hilt-duplicate-binding", "error", "The same type and qualifier is bound twice in one source set"),
    KOIN_MISSING_DEFINITION("koin-missing-definition", "warning", "A type Koin is asked for (get(), inject(), koinInject()) that no Koin definition provides"),
    GRADLE_UNKNOWN_PROJECT("gradle-unknown-project", "error", "A project dependency on a module that settings does not include"),
    GRADLE_FORBIDDEN_DEPENDENCY("gradle-forbidden-dependency", "error", "A module dependency banned by a [[gradle.forbid]] rule"),
    GRADLE_CYCLE("gradle-cycle", "error", "Modules that depend on each other in a cycle"),
    MANIFEST_PERMISSION("manifest-permission", "error", "A permission (in a source manifest, or added by a library to the merged one) that is not in [manifest] allowed_permissions"),
    MOSHI_MODEL_NOT_KEPT("moshi-model-not-kept", "warning", "A class Moshi reads by reflection (no @JsonClass(generateAdapter = true)), in a release build that R8 shrinks, with fields that no @Json(name), @Keep or keep rule protects"),
    GSON_MODEL_NOT_KEPT("gson-model-not-kept", "warning", "A class Gson reads by reflection, in a release build that R8 shrinks, with fields that no @SerializedName, @Keep or keep rule protects"),
    ROOM_ENUM_CONSTANT_REMOVED("room-enum-constant-removed", "error", "With --base: an enum constant removed or renamed while Room stores the enum by name, so rows saved with it crash when read"),
    ROOM_DATABASE_NOT_SINGLETON("room-database-not-singleton", "warning", "A Room database built in a DI provider that is not a singleton: each injection opens another instance, and their Flows miss each other's writes"),
    DATASTORE_DUPLICATE_FILE("datastore-duplicate-file", "error", "Two DataStores on one file (two delegates with one name, or one built in a provider that is not a singleton): IllegalStateException"),
    NAV_ROUTE_TYPE_UNSUPPORTED("nav-route-type-unsupported", "error", "A type-safe route property that Navigation has no NavType for, with no typeMap: IllegalArgumentException when it is registered or read"),
    HILT_VIEWMODEL_FACTORY("hilt-viewmodel-factory", "error", "A @HiltViewModel got without Hilt's factory (viewModel() in a navigation destination, by viewModels() outside an @AndroidEntryPoint): a crash when it is created"),
    COMPONENT_NOT_IN_MANIFEST("component-not-in-manifest", "error", "An activity, service or receiver that the code sends an explicit Intent to, but that no AndroidManifest.xml declares"),
    INTENT_EXTRA_MISSING("intent-extra-missing", "warning", "A component reads an Intent extra that none of the Intents sent to it put, so it is always null"),
    WORKER_INPUT_MISSING("worker-input-missing", "warning", "A worker reads an input key that none of its work requests put, so it is always null"),
    WORKMANAGER_WORKER_RENAMED("workmanager-worker-renamed", "warning", "With --base: a Worker renamed, moved or deleted while users have its periodic work saved, which then fails every time it runs"),
    NOTIFICATION_CHANNEL_MISSING("notification-channel-missing", "warning", "A notification built for a channel id that the app never creates: Android 8 and later do not show it"),
    DI_UNUSED_BINDING("di-unused-binding", "warning", "A @Provides, @Binds, contributed binding or Koin definition whose type nothing in the project asks for"),
    ROOM_DAO_METHOD_UNUSED("room-dao-method-unused", "warning", "A Room DAO method that no app code calls"),
    VIEWMODEL_UNUSED("viewmodel-unused", "warning", "A ViewModel that no screen, fragment or activity gets"),
    ;

    /** The rule's page on GitHub. */
    val url: String get() = "$RULES_URL/$id.md"

    /** The rule's page (docs/rules/<id>.md, packed into the jar): why it matters and how to fix it. */
    fun page(): String? = Rule::class.java.getResource("/rules/$id.md")?.readText()?.replace("\r\n", "\n")
}

const val RULES_URL = "https://github.com/hussainshirazi/droidmap/blob/main/docs/rules"

/** Rules by id, sorted. */
val RULES: Map<String, Rule> = Rule.entries.associateBy { it.id }.toSortedMap()
val SEVERITY_ORDER = mapOf("error" to 0, "warning" to 1, "info" to 2)

/**
 * A rule's finding. [key] names what it is about when one node can have several (each caller of an unknown route,
 * each fragment of an activity), so that a baseline (see [identity]) tells them apart; by default the node is.
 */
data class Finding(val rule: String, var severity: String, val message: String, val file: String?, val line: Int?, val node: String?,
                   val key: String? = null) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "rule" to rule, "severity" to severity, "message" to message, "file" to file, "line" to line, "node" to node)
}

internal fun finding(rule: Rule, message: String, file: String? = null, line: Int? = null, node: String? = null, key: String? = null) =
    Finding(rule.id, rule.severity, message, file, line, node, key)

fun runChecks(g: Graph, config: Config = Config()): List<Finding> {
    val all = room(g) + nav(g) + navArguments(g) + deepLinks(g) + di(g) + hiltApp(g) + fragmentHosts(g) + workManager(g) + gradle(g, config) + manifest(g, config) +
        gsonModels(g) + moshiModels(g) + wiring(g)
    val out = ArrayList<Finding>()
    for (f in all) {
        val sev = config.severities[f.rule] ?: f.severity
        if (sev == "off") continue
        if (sev in SEVERITY_ORDER) f.severity = sev
        out.add(f)
    }
    return out.sortedWith(compareBy<Finding>({ SEVERITY_ORDER[it.severity] ?: 9 }, { it.rule }, { it.file ?: "" }, { it.line ?: 0 }))
}

/** How many unresolved items of [kind] there are, as a hint for a finding: " (3 navigate calls could not be resolved)". */
private fun hint(g: Graph, kind: String, what: String): String {
    val n = g.unresolved.count { it.kind == kind }
    return if (n > 0) " ($n $what could not be resolved)" else ""
}

// ----- Room -----
private fun room(g: Graph): List<Finding> {
    val out = ArrayList<Finding>()
    val migrations = g.byKind("room_migration").groupBy { it.attrs.str("db") }
    val schemas = g.byKind("room_schema").groupBy({ it.attrs.str("db") }, { it.attrs.int("version")!! }).mapValues { it.value.toSet() }
    val fallbacks = g.meta.maps("room_destructive_fallback").groupBy { it.str("db") }
    for (db in g.byKind("room_database")) {
        val fq = db.id.substringAfter("::")
        val version = db.attrs.int("version") ?: continue
        val migs = migrations[fq] ?: emptyList()
        val known = (schemas[fq] ?: emptySet()) + migs.map { it.attrs.int("from_version")!! }
        val adj = migs.groupBy({ it.attrs.int("from_version")!! }, { it.attrs.int("to_version")!! })
        val stuck = known.filter { it < version }.sorted().filter { v ->
            val seen = hashSetOf(v)
            val todo = ArrayDeque(listOf(v))
            while (todo.isNotEmpty()) for (y in adj[todo.removeLast()] ?: emptyList()) if (seen.add(y)) todo.addLast(y)
            version !in seen
        }
        // A destructive fallback on this database's builder deletes those users' data instead of crashing: still a
        // finding, as a warning. Versions it names (fallbackToDestructiveMigrationFrom) are dropped on purpose.
        val own = fallbacks[fq].orEmpty()
        val dropped = own.flatMap { it.ints("from_versions") }.toSet()
        val gaps = stuck.filter { it !in dropped }
        if (gaps.isNotEmpty()) {
            val deletes = own.firstOrNull { it.str("call") == "fallbackToDestructiveMigration" }
            val them = if (gaps.size > 1) "those versions" else "it"
            val what = when {
                deletes != null -> "fallbackToDestructiveMigration() (${deletes.str("file")?.substringAfterLast('/')}:${deletes.int("line")}) " +
                    "deletes the database of users on $them when they update"
                fallbacks[null].isNullOrEmpty() -> "users on $them hit IllegalStateException"
                else -> "users on $them hit IllegalStateException (or lose their data, if one of the destructive fallbacks is this database's)"
            }
            out.add(finding(Rule.ROOM_MIGRATION_PATH,
                "${db.label} is at version $version but there is no migration path from ${plural(gaps.size, "version")} " +
                    "${gaps.joinToString(", ")}: $what", db.file, db.line, db.id).also { if (deletes != null) it.severity = "warning" })
        }
        if (db.attrs["export_schema"] != false) {
            val have = schemas[fq] ?: emptySet()
            if (have.isEmpty()) {
                out.add(finding(Rule.ROOM_SCHEMA_MISSING,
                    "${db.label} exports schemas but no <version>.json was found under a '$fq' folder: set " +
                        "room.schemaLocation (or the Room Gradle plugin's schemaDirectory) and commit the files", db.file, db.line, db.id))
            } else {
                val missing = ((have + version).min()..version).filter { it !in have }
                if (missing.isNotEmpty()) {
                    out.add(finding(Rule.ROOM_SCHEMA_MISSING,
                        "${db.label}: no schema JSON for ${plural(missing.size, "version")} ${missing.joinToString(", ")}" +
                            (if (version in missing) " (including the current version: build and commit it)" else ""),
                        db.file, db.line, db.id))
                }
            }
        }
        val drift = db.attrs.strings("schema_drift")
        if (drift.isNotEmpty()) {
            out.add(finding(Rule.ROOM_SCHEMA_STALE,
                "${db.label}'s entities no longer match $version.json, the schema of its current version ($version): " +
                    "${drift.joinToString(", ")}. Bump the version and add a migration; if version $version has not " +
                    "shipped yet, rebuild to regenerate $version.json and commit it.", db.file, db.line, db.id))
        }
        val untested = migs.filter { m -> g.inEdges(m.id).none { it.kind == "tests" } }
        if (untested.isNotEmpty()) {
            val steps = untested.map { it.attrs.int("from_version")!! to it.attrs.int("to_version")!! }
                .sortedWith(compareBy({ it.first }, { it.second }))
            out.add(finding(Rule.ROOM_MIGRATION_UNTESTED,
                "${db.label}: ${untested.size} of ${migs.size} migration steps have no MigrationTestHelper test " +
                    "(${steps.joinToString(", ") { "${it.first}->${it.second}" }})", db.file, db.line, db.id))
        }
    }
    for (n in g.byKind("room_migration")) migrationSql(n)?.let { out.add(it) }
    for (n in g.byKind("room_migration")) {
        if (n.attrs.str("style") == "manual" && n.attrs.int("references") == 0) {
            out.add(finding(Rule.ROOM_MIGRATION_UNUSED,
                "${n.attrs.str("name")} (${n.attrs.int("from_version")}->${n.attrs.int("to_version")}) is never used by app code " +
                    "(tests aside): is it passed to addMigrations()?", n.file, n.line, n.id))
        }
    }
    for (s in g.byKind("room_schema")) {
        val before = s.attrs.str("base_identity_hash") ?: continue
        if (before == s.attrs.str("identity_hash")) continue
        val v = s.attrs.int("version")
        out.add(finding(Rule.ROOM_SCHEMA_CHANGED,
            "${s.file} changed since ${g.meta["base"]}: the schema of version $v is different. If version $v has shipped, " +
                "phones that have it crash on update (\"Room cannot verify the data integrity\"): bump the version and add " +
                "a migration instead. If it has not shipped, this is expected.", s.file, null, s.id))
    }
    for (fb in g.meta.maps("room_destructive_fallback")) {
        val call = fb.str("call")
        val from = fb.ints("from_versions")
        val what = when {
            call == "fallbackToDestructiveMigrationOnDowngrade" -> "deletes the user's database when an older version of the app is installed over a newer one"
            call == "fallbackToDestructiveMigrationFrom" && from.isNotEmpty() ->
                "deletes the user's database when they update from ${plural(from.size, "version")} ${from.sorted().joinToString(", ")}"
            else -> "deletes the user's database whenever a migration is missing"
        }
        out.add(finding(Rule.ROOM_DESTRUCTIVE_FALLBACK, "$call() $what", fb.str("file"), fb.int("line"), key = call))
    }
    for (e in g.edgesOf("writes")) for (r in e.attrs.maps("replace")) {
        out.add(finding(Rule.ROOM_INSERT_REPLACE,
            "${r.str("function")} uses OnConflictStrategy.REPLACE, which deletes the old row (and cascades) instead of updating it",
            r.str("file") ?: e.file, r.int("line"), e.source, key = "${e.target} ${r.str("function")}"))
    }
    return out
}

/** What replaying a manual migration's SQL on the schema files found (see RoomSql). */
private fun migrationSql(n: Node): Finding? {
    val crash = n.attrs.str("sql_crash")
    val problems = n.attrs.strings("sql_problems")
    val notes = n.attrs.strings("sql_notes")
    val info = n.attrs.strings("sql_info")
    if (crash == null && problems.isEmpty() && notes.isEmpty()) {
        // Nothing that crashes: what it found is for the record.
        if (info.isEmpty()) return null
        return finding(Rule.ROOM_MIGRATION_SQL, "${n.attrs.str("name") ?: n.label} (${n.attrs.int("from_version")}->${n.attrs.int("to_version")}): " +
            info.joinToString("; "), n.file, n.line, n.id).also { it.severity = "info" }
    }
    val name = n.attrs.str("name") ?: n.label
    val from = n.attrs.int("from_version")
    val to = n.attrs.int("to_version")
    val shown = problems.take(5).joinToString("; ") + if (problems.size > 5) "; and ${problems.size - 5} more" else ""
    val text = when {
        crash != null -> "$name ($from->$to) fails at $crash, so users on version $from crash when they update"
        problems.isNotEmpty() -> "$name ($from->$to) does not produce the tables of version $to: $shown. Room compares the tables with " +
            "its schema after migrating and throws IllegalStateException (\"Migration didn't properly handle ...\"), so users on version $from " +
            "crash when they update"
        else -> "$name ($from->$to)"
    }
    val also = if (notes.isEmpty()) "" else (if (crash != null || problems.isNotEmpty()) ". Also: " else ": ") + notes.joinToString("; ")
    return finding(Rule.ROOM_MIGRATION_SQL, text + also, n.file, n.line, n.id)
}

// ----- navigation -----
private fun nav(g: Graph): List<Finding> {
    val out = ArrayList<Finding>()
    for (n in g.byKind("nav_destination")) {
        val incoming = g.inEdges(n.id)
        if (!n.attrs.bool("registered")) {
            // One finding for each function that navigates there (its calls may be on different destinations).
            for (e in incoming.distinctBy { it.source to it.kind }) if (e.kind == "navigates_to" || e.kind == "starts_at") {
                out.add(finding(Rule.NAV_UNKNOWN_TARGET,
                    "${g.label(e.source)} navigates to ${n.label}, but no destination registers it", e.file, e.line, n.id, key = "${e.source} -> ${n.id}"))
            }
            continue
        }
        val reached = incoming.any { it.kind == "navigates_to" || it.kind == "starts_at" }
        val entered = n.attrs.bool("deep_link") || n.attrs.bool("menu_item") || n.attrs.bool("start") || (n.attrs.int("references") ?: 0) > 0
        if (reached || entered || n.attrs.bool("graph")) continue
        out.add(finding(Rule.NAV_UNREACHABLE,
            "Nothing navigates to ${n.label}: it is not a start destination, deep link or menu item, and nothing else refers to it" +
                hint(g, "nav_target", "navigate calls"), n.file, n.line, n.id))
    }
    return out
}

/** A ViewModel reads a navigation argument by a name its destinations do not use. */
private fun navArguments(g: Graph): List<Finding> = g.meta.maps("nav_argument_missing").map { m ->
    val vm = m.str("viewmodel")!!.substringAfterLast('.')
    val key = m.str("key")
    val dests = m.strings("destinations")
    val args = m.strings("arguments")
    val where = if (dests.size == 1) "the destination that shows it, ${dests[0]}," else "none of the destinations that show it (${dests.joinToString(", ")})"
    val has = if (args.isEmpty()) "no arguments" else "the arguments ${args.joinToString(", ")}"
    finding(Rule.NAV_ARGUMENT_MISSING,
        "$vm reads \"$key\" from its SavedStateHandle, but $where has no argument named $key (it has $has), so the value is always null " +
            "(or the default): rename the key or the argument so that they match", m.str("file"), m.int("line"), "class::${m.str("viewmodel")}", key = key)
}

/** (scheme, host) of an absolute URI whose scheme and host are constant, lower case; null otherwise. */
private fun schemeAndHost(uri: String): Pair<String, String>? {
    val m = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]+)""").find(uri) ?: return null
    val (scheme, host) = m.destructured
    if ((scheme + host).any { it in "{}$*" || it == WILD }) return null
    return scheme.lowercase() to host.lowercase()
}

/** Whether an intent filter's data (its schemes and hosts, any of which may be a placeholder or a *. wildcard) accepts the URL. */
private fun accepts(filter: Map<String, Any?>, scheme: String, host: String): Boolean {
    fun any(v: String) = '$' in v
    val schemes = filter.strings("schemes")
    val hosts = filter.strings("hosts")
    if (schemes.none { any(it) || it.equals(scheme, ignoreCase = true) }) return false
    return hosts.isEmpty() || hosts.any { h -> any(h) || h.equals(host, ignoreCase = true) || (h.startsWith("*") && host.endsWith(h.drop(1).lowercase())) }
}

private fun deepLinks(g: Graph): List<Finding> {
    val filters = g.meta.maps("link_filters")
    // XML graphs the manifest names with <nav-graph> get their intent filters at build time, with the graphs they include.
    val covered = g.meta.maps("manifest_nav_graphs").mapNotNull { it.str("graph") }.toMutableSet()
    val includes = g.meta.maps("nav_includes").groupBy({ it.str("from") }, { it.str("graph") })
    val todo = ArrayDeque(covered.toList())
    while (todo.isNotEmpty()) for (inc in includes[todo.removeFirst()] ?: emptyList()) if (inc != null && covered.add(inc)) todo.addLast(inc)
    val out = ArrayList<Finding>()
    for (n in g.byKind("nav_destination")) {
        val xmlGraph = n.file?.takeIf { n.attrs.str("api") == "xml" }?.let { navGraphName(it) }
        if (xmlGraph != null && xmlGraph in covered) continue
        for (uri in n.attrs.strings("deep_link_uris")) {
            val (scheme, host) = schemeAndHost(uri) ?: continue
            if (filters.any { accepts(it, scheme, host) }) continue
            val fix = "add an <intent-filter> with <data android:scheme=\"$scheme\" android:host=\"$host\" /> to the activity that hosts it" +
                (if (xmlGraph != null) ", or <nav-graph android:value=\"@navigation/$xmlGraph\" />" else "")
            out.add(finding(Rule.NAV_DEEPLINK_NOT_IN_MANIFEST,
                "${n.label} has the deep link $uri, but no activity's intent filter accepts $scheme://$host, so the link opens a browser " +
                    "or nothing instead of the app (an explicit intent from inside the app still works): $fix", n.file, n.line, n.id, key = "${n.id} $uri"))
        }
    }
    return out
}

// ----- Hilt and Koin -----
private fun di(g: Graph): List<Finding> {
    val out = ArrayList<Finding>()
    // Koin Annotations classes outside every @ComponentScan, by the class and by each supertype they would provide.
    val unscanned = HashMap<String, Map<String, Any?>>()
    for (u in g.meta.maps("koin_unscanned")) {
        unscanned.putIfAbsent(u.str("class") ?: continue, u)
        for (sup in u["supertypes"] as? List<*> ?: emptyList<Any>()) unscanned.putIfAbsent(sup.toString(), u)
    }
    for (e in g.edges) {
        if ((e.kind != "injects" && e.kind != "requires") || e.attrs.bool("constructs")) continue // a Koin definition makes what it constructs
        if (e.attrs.bool("metro")) continue // Metro's compiler reports a missing binding itself
        val t = g.nodes[e.target] ?: continue
        if (t.file == null) continue // not a project class
        if (g.nodes[e.source]?.attrs?.bool("no_factory") == true) continue // an @AssistedInject class built by hand
        if (t.roles.any { it in setOf("injectable", "viewmodel", "hilt_module") } || t.attrs.bool("assisted_factory")) continue
        if (g.outEdges(t.id).any { it.kind == "bound_by" }) continue
        val u = unscanned[t.id.removePrefix("class::")]
        out.add(if (e.attrs.bool("koin") && u != null) {
            val cls = u.str("class")!!.substringAfterLast('.')
            val who = "$cls (@${u.str("annotation")})" + if (cls == t.label) "" else ", which would provide it,"
            finding(Rule.KOIN_MISSING_DEFINITION,
                "${g.label(e.source)} gets ${t.label} from Koin, but $who is in ${u.str("package")?.ifEmpty { "the default package" }}, " +
                    "which no @ComponentScan covers, so Koin never defines it (NoDefinitionFoundException at runtime): " +
                    "add the package to a module's @ComponentScan", e.file, e.line, t.id, key = "${e.source} -> ${t.id}")
        } else if (e.attrs.bool("koin")) {
            finding(Rule.KOIN_MISSING_DEFINITION,
                "${g.label(e.source)} gets ${t.label} from Koin, but no Koin definition provides it (NoDefinitionFoundException " +
                    "at runtime)" + hint(g, "koin_definition", "Koin definitions"), e.file, e.line, t.id, key = "${e.source} -> ${t.id}")
        } else {
            finding(Rule.HILT_MISSING_BINDING,
                "${g.label(e.source)} injects ${t.label}, but nothing binds it (no @Inject constructor, @Provides or @Binds in this project)",
                e.file, e.line, t.id, key = "${e.source} -> ${t.id}")
        })
    }
    val groups = LinkedHashMap<Pair<String, String?>, MutableList<Node>>()
    for (n in g.byKind("hilt_provider")) {
        val a = n.attrs
        if (a["multibinding"] != null || a.bool("test_install_in") || isTestSet(a.str("source_set"))) continue
        val returns = a.str("returns") ?: continue
        groups.getOrPut(returns to a.str("qualifier")) { ArrayList() }.add(n)
    }
    val apps = appsPackaging(g)
    for ((key, ns) in groups) {
        if (ns.size < 2) continue
        val clash = LinkedHashSet<List<Node>>()
        for (together in packagedTogether(ns, apps)) {
            val sets = together.groupBy { it.attrs.str("source_set") ?: "main" }
            clash.addAll(sets.values.filter { it.size > 1 })
            if ("main" in sets && sets.size > 1) clash.add(together)
        }
        for (c in clash) {
            out.add(finding(Rule.HILT_DUPLICATE_BINDING,
                "${key.first}${key.second?.let { " @$it" } ?: ""} is bound more than once: ${c.map { it.label }.sorted().joinToString(", ")}",
                c[0].file, c[0].line, c[0].id, key = "${key.first} ${key.second ?: ""}".trim()))
        }
    }
    return out
}

private fun appCode(n: Node) = !isTestSet(n.attrs.str("source_set"))

/** A module that builds an app: it applies the Android application plugin, or a convention plugin named for it. */
internal fun isAppModule(m: Node) = m.kind == "module" && m.attrs.strings("plugins").any { "application" in it }

/** A dependency that puts the module's code in the app: not a test, compile-only, annotation-processor or tooling one. */
private fun packages(e: Edge): Boolean {
    if (e.attrs.bool("test")) return false
    val c = e.attrs.str("configuration")?.lowercase() ?: return true
    return c.endsWith("implementation") || c.endsWith("api") || c.endsWith("runtimeonly")
}

/** For each module path, the app modules whose build includes it. A module no app includes is not in the map. */
internal fun appsPackaging(g: Graph): Map<String, Set<String>> {
    val out = HashMap<String, MutableSet<String>>()
    for (app in g.byKind("module").filter(::isAppModule)) {
        val seen = HashSet<String>()
        val todo = ArrayDeque(listOf(app.id))
        while (todo.isNotEmpty()) {
            val id = todo.removeFirst()
            if (!seen.add(id)) continue
            val m = g.nodes[id] ?: continue
            out.getOrPut(m.label) { HashSet() }.add(app.label)
            for (e in g.outEdges(id)) if (e.kind == "depends_on" && packages(e)) todo.add(e.target)
        }
    }
    return out
}

/**
 * The groups of [ns] that can end up in one app, largest first and none inside another: one per app that
 * includes them, those in modules no app includes counting for every app; all of them when there is no app.
 */
internal fun packagedTogether(ns: List<Node>, apps: Map<String, Set<String>>): List<List<Node>> {
    val all = apps.values.flatten().toSortedSet()
    val groups = all.map { app -> ns.filter { n -> apps[n.module]?.contains(app) != false } }.ifEmpty { listOf(ns) }
        .distinct().sortedByDescending { it.size }
    return groups.filterIndexed { i, gr -> groups.take(i).none { it.containsAll(gr) } }
}

/** Hilt needs its @HiltAndroidApp class (or a subclass) to be the Application the manifest names, or every @AndroidEntryPoint crashes. */
private fun hiltApp(g: Graph): List<Finding> {
    val entryPoints = g.nodes.values.filter { it.attrs.bool("android_entry_point") && !it.attrs.bool("hilt_app") && appCode(it) }.sortedBy { it.id }
    if (entryPoints.isEmpty()) return emptyList()
    val declared = g.edgesOf("declares").filter { it.attrs.str("type") == "application" && !isTestSet(it.attrs.str("source_set")) }
        .mapNotNull { g.nodes[it.target] }
    if (declared.any { '$' in it.label || '{' in it.label }) return emptyList() // a manifest placeholder: cannot tell
    val apps = g.nodes.values.filter { it.attrs.bool("hilt_app") && appCode(it) }.sortedBy { it.id }
    val crash = if (entryPoints.size == 1) "${entryPoints[0].label} (an @AndroidEntryPoint) fails with IllegalStateException when Android creates it"
        else "${entryPoints[0].label} and ${entryPoints.size - 1} other @AndroidEntryPoint classes fail with IllegalStateException when Android creates them"
    if (apps.isEmpty()) {
        // Only for an app: a library's entry points get their Application from the app that uses the library.
        val isApp = declared.isNotEmpty() || g.byKind("module").any(::isAppModule)
        if (!isApp) return emptyList()
        return listOf(finding(Rule.HILT_APP_NOT_REGISTERED,
            "No Application class is annotated @HiltAndroidApp, so $crash: annotate the Application and name it in the manifest's <application android:name>",
            entryPoints[0].file, entryPoints[0].line, entryPoints[0].id))
    }
    return apps.mapNotNull { app ->
        val fq = app.id.substringAfter("::")
        if (declared.any { it.id == app.id || fq in it.attrs.strings("supertypes") }) return@mapNotNull null
        val named = declared.map { it.label }.distinct().sorted()
        finding(Rule.HILT_APP_NOT_REGISTERED,
            "${app.label} is the @HiltAndroidApp Application, but no AndroidManifest.xml names it (or a subclass) in <application android:name>" +
                (if (named.isNotEmpty()) " (it names ${named.joinToString(", ")})" else "") + ", so $crash",
            app.file, app.line, app.id)
    }
}

/** Hilt attaches an @AndroidEntryPoint fragment only to an @AndroidEntryPoint activity. */
private fun fragmentHosts(g: Graph): List<Finding> = g.meta.maps("hilt_fragment_hosts").map { h ->
    val activity = h.str("activity")!!.substringAfterLast('.')
    val fragment = h.str("fragment")!!.substringAfterLast('.')
    finding(Rule.HILT_FRAGMENT_HOST,
        "$activity hosts $fragment (an @AndroidEntryPoint fragment) through ${h.str("via")}, but $activity is not @AndroidEntryPoint: " +
            "Hilt throws IllegalStateException (\"Hilt Fragments must be attached to an @AndroidEntryPoint Activity\") when $fragment " +
            "is attached. Annotate $activity with @AndroidEntryPoint", h.str("file"), h.int("line"), "class::${h.str("activity")}", key = "${h.str("activity")} ${h.str("fragment")}")
}

/** R8 renames fields, and Gson finds them by name. */
private fun gsonModels(g: Graph): List<Finding> = g.meta.maps("gson_unkept_models").map { m ->
    val fields = (m["fields"] as? List<*>)?.map { it.toString() } ?: emptyList()
    val shown = fields.take(4).joinToString(", ") + if (fields.size > 4) " and ${fields.size - 4} more" else ""
    finding(Rule.GSON_MODEL_NOT_KEPT,
        "${m.str("label")} is read by Gson through reflection (${m.str("used_in")}), and release builds are shrunk by R8 " +
            "(minifyEnabled in ${m.str("minify")}), but its fields $shown have no @SerializedName, and no @Keep or keep rule protects them: " +
            "R8 renames them, so in release builds they are left empty when JSON is read and written under the wrong names. " +
            "Add @SerializedName to each field, @Keep to the class, or a -keep rule", m.str("file"), m.int("line"), "class::${m.str("class")}")
}

/** Moshi's reflection (without code generation) finds fields by name too. */
private fun moshiModels(g: Graph): List<Finding> = g.meta.maps("moshi_unkept_models").map { m ->
    val fields = (m["fields"] as? List<*>)?.map { it.toString() } ?: emptyList()
    val shown = fields.take(4).joinToString(", ") + if (fields.size > 4) " and ${fields.size - 4} more" else ""
    finding(Rule.MOSHI_MODEL_NOT_KEPT,
        "${m.str("label")} is read by Moshi through reflection (${m.str("used_in")}; it has no @JsonClass(generateAdapter = true)), and release " +
            "builds are shrunk by R8 (minifyEnabled in ${m.str("minify")}), but its fields $shown have no @Json(name = ...), and no @Keep or keep " +
            "rule protects them: R8 renames them, so in release builds they are left empty when JSON is read and written under the wrong names. " +
            "Use Moshi's code generation (@JsonClass(generateAdapter = true) with the moshi-kotlin-codegen processor), or add @Json(name = ...) to " +
            "each field, @Keep to the class, or a -keep rule", m.str("file"), m.int("line"), "class::${m.str("class")}")
}

/** WorkManager makes @HiltWorker classes only through HiltWorkerFactory, and asks the Application for it only once its own initializer is removed. */
private fun workManager(g: Graph): List<Finding> {
    val out = ArrayList<Finding>()
    val workers = g.meta.maps("hilt_workers")
    if (workers.isNotEmpty() && g.meta["hilt_worker_factory_used"] == false) {
        val w = workers[0]
        out.add(finding(Rule.WORKMANAGER_SETUP,
            "${workers.mapNotNull { it.str("name") }.sorted().joinToString(", ")} ${if (workers.size > 1) "are @HiltWorkers" else "is a @HiltWorker"}, " +
                "but nothing in the app uses HiltWorkerFactory: WorkManager's default factory cannot call an @AssistedInject constructor, " +
                "so the work fails (\"Could not instantiate\"). Give WorkManager the factory: the Application implements Configuration.Provider " +
                "with setWorkerFactory(workerFactory)", w.str("file"), w.int("line"), key = "worker factory"))
    }
    if (g.meta["work_initializer_removed"] != true) for (p in g.meta.maps("work_config_providers")) {
        out.add(finding(Rule.WORKMANAGER_SETUP,
            "${p.str("name")} implements Configuration.Provider, but the manifest keeps WorkManager's default initializer, which starts " +
                "WorkManager with the default configuration first, so this one${if (workers.isNotEmpty()) " (and its worker factory)" else ""} " +
                "is never used: remove androidx.work.WorkManagerInitializer from androidx.startup.InitializationProvider with tools:node=\"remove\"",
            p.str("file"), p.int("line"), key = "initializer ${p.str("name")}"))
    }
    return out
}

// ----- Gradle -----
private fun gradle(g: Graph, config: Config): List<Finding> {
    val out = ArrayList<Finding>()
    val deps = g.edgesOf("depends_on")
    for (e in deps) {
        val t = g.nodes[e.target] ?: continue
        if (t.attrs.bool("missing")) {
            out.add(finding(Rule.GRADLE_UNKNOWN_PROJECT, "${g.label(e.source)} depends on ${t.label}, which settings does not include",
                e.file, e.line, e.target, key = "${e.source} -> ${e.target}"))
        }
    }
    for (rule in config.forbid) {
        val from = rule["from"] as? String ?: continue
        val to = rule["to"] as? String ?: continue
        for (e in deps) {
            if (e.attrs.bool("test") && rule["tests"] != true) continue
            val s = g.label(e.source)
            val t = g.label(e.target)
            if (s == t || !glob(s, from) || !glob(t, to)) continue
            if (rule["allow_same_parent"] == true && s.substringBeforeLast(':') == t.substringBeforeLast(':')) continue
            val reason = (rule["reason"] as? String)?.let { ": $it" } ?: ""
            val via = e.attrs.str("via")?.let { " (added by plugin $it)" } ?: ""
            out.add(finding(Rule.GRADLE_FORBIDDEN_DEPENDENCY,
                "$s depends on $t$via, which a forbid rule bans ($from -> $to)$reason", e.file, e.line, e.source, key = "$s -> $t"))
        }
    }
    out += cycles(g, deps.filter { !it.attrs.bool("test") })
    return out
}

/** Tarjan's strongly connected components, iterative. */
private fun cycles(g: Graph, edges: List<Edge>): List<Finding> {
    val adj = edges.groupBy({ it.source }, { it.target }).mapValues { it.value.toSortedSet().toList() }
    val index = HashMap<String, Int>()
    val low = HashMap<String, Int>()
    val onStack = HashSet<String>()
    val stack = ArrayDeque<String>()
    val comps = ArrayList<List<String>>()
    var counter = 0
    for (start in adj.keys.sorted()) {
        if (start in index) continue
        val work = ArrayDeque<Pair<String, Iterator<String>>>()
        fun push(v: String) {
            index[v] = counter; low[v] = counter; counter++
            stack.addLast(v); onStack.add(v)
            work.addLast(v to (adj[v] ?: emptyList()).iterator())
        }
        push(start)
        while (work.isNotEmpty()) {
            val (node, it) = work.last()
            var advanced = false
            while (it.hasNext()) {
                val w = it.next()
                if (w !in index) { push(w); advanced = true; break }
                if (w in onStack) low[node] = minOf(low[node]!!, index[w]!!)
            }
            if (advanced) continue
            work.removeLast()
            if (work.isNotEmpty()) { val parent = work.last().first; low[parent] = minOf(low[parent]!!, low[node]!!) }
            if (low[node] == index[node]) {
                val comp = ArrayList<String>()
                while (true) { val w = stack.removeLast(); onStack.remove(w); comp.add(w); if (w == node) break }
                if (comp.size > 1) comps.add(comp.sorted())
            }
        }
    }
    return comps.map { comp ->
        val first = g.nodes[comp[0]]!!
        finding(Rule.GRADLE_CYCLE, "Module cycle: ${comp.joinToString(" -> ") { g.label(it) }}", first.file, first.line, comp[0], key = comp.joinToString(" "))
    }
}

// ----- manifest -----
private fun manifest(g: Graph, config: Config): List<Finding> {
    val allowed = config.allowedPermissions?.toSet() ?: return emptyList()
    return g.edgesOf("uses_permission").filter { !it.attrs.bool("removed") && !isTestSet(it.attrs.str("source_set")) }
        .mapNotNull { e ->
            val name = e.target.substringAfter("::")
            when {
                name in allowed -> null
                e.attrs.bool("merged") -> finding(Rule.MANIFEST_PERMISSION,
                    "${g.label(e.source)}'s merged manifest (${e.attrs.strings("variants").joinToString(", ")}) has $name" +
                        (e.attrs.strings("added_by").takeIf { it.isNotEmpty() }?.let { ", added by ${it.joinToString(", ")}" } ?: "") +
                        ", which is not in allowed_permissions: remove it with tools:node=\"remove\" in the app's manifest, or allow it" +
                        (if (e.attrs.bool("stale")) " (the merged manifest is older than the build files: build again to refresh it)" else ""),
                    e.file, e.line, e.target, key = "${e.source} merged $name")
                else -> finding(Rule.MANIFEST_PERMISSION, "${g.label(e.source)} declares $name, which is not in allowed_permissions", e.file, e.line, e.target,
                    key = "${e.source} $name")
            }
        }
}
