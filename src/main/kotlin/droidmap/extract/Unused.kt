package droidmap.extract

import droidmap.Ann
import droidmap.Code
import droidmap.Fn
import droidmap.Graph
import droidmap.KotlinReader
import droidmap.Node
import droidmap.Param
import droidmap.Source
import droidmap.Type
import droidmap.TypeRef
import droidmap.classRefs
import droidmap.bool
import droidmap.has
import droidmap.int
import droidmap.isTestSet
import droidmap.str
import droidmap.strings
import org.jetbrains.kotlin.com.intellij.psi.JavaRecursiveElementVisitor
import org.jetbrains.kotlin.com.intellij.psi.PsiAnnotation
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiField
import org.jetbrains.kotlin.com.intellij.psi.PsiImportStatementBase
import org.jetbrains.kotlin.com.intellij.psi.PsiJavaCodeReferenceElement
import org.jetbrains.kotlin.com.intellij.psi.PsiMethod
import org.jetbrains.kotlin.com.intellij.psi.PsiPackageStatement
import org.jetbrains.kotlin.com.intellij.psi.PsiParameter
import org.jetbrains.kotlin.com.intellij.psi.PsiTypeParameterListOwner
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeParameterListOwner
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgument

/** Wrappers a request names a binding through: Dagger's and Metro's Provider and Lazy, Optional (@BindsOptionalOf), Function0. */
private val WRAPPERS = setOf("Provider", "Lazy", "Optional", "Function0")
private val MUTABLE = mapOf("MutableList" to "List", "MutableSet" to "Set", "MutableMap" to "Map", "MutableCollection" to "Collection")
/** A type variable in a key: the request is for some instance of a generic type. */
private const val VAR = "§"
private val DOTTED = Regex("(?:[A-Za-z_$][\\w$]*\\.)+([A-Za-z_$][\\w$]*)")
/** Classes whose constructor is injected without @Inject on it: Metro's and kotlin-inject's @Inject class, contributions, Koin Annotations. */
private val INJECTED_CLASSES = INJECT + CONTRIBUTIONS.keys + setOf("Single", "Factory", "Scoped", "KoinViewModel", "KoinWorker")
/** Types whose abstract members hand out bindings: components, entry points, Metro graphs and interfaces contributed to them. */
private val COMPONENTS = setOf("Component", "Subcomponent", "EntryPoint", "EarlyEntryPoint", "MergeComponent", "MergeSubcomponent",
    "ContributesSubcomponent", "DependencyGraph", "GraphExtension", "ContributesGraphExtension", "ContributesTo")
/** Koin Annotations on functions that define a binding (their parameters are asked for). */
private val KOIN_ANNOTATED = setOf("Single", "Factory", "Scoped", "Singleton")
/** Koin calls that get an instance (typed by their type argument, the property they are assigned to, or a class literal). */
private val KOIN_GETS = setOf("get", "getOrNull", "inject", "injectOrNull", "getAll", "koinInject", "koinViewModel", "koinActivityViewModel",
    "koinNavViewModel", "viewModel", "activityViewModel", "sharedViewModel", "getViewModel", "getActivityViewModel")
private val KOIN_UNTYPED = setOf("get", "getOrNull", "inject", "injectOrNull")
private val ROOM_METHODS = setOf("Query", "Insert", "Update", "Delete", "Upsert", "RawQuery", "Transaction")
/** DI modules: a ViewModel named in one is registered there, not used. */
private val MODULES = setOf("Module", "BindingContainer")

/**
 * Code that nothing uses: bindings nothing asks for, Room DAO methods nothing calls, ViewModels no screen gets. Each is
 * recorded as meta (di_unused_binding, room_dao_method_unused, viewmodel_unused) with how many test references it has.
 * Runs after the DI scans, ViewModelUses and RoomScan.
 */
class UnusedCode(private val code: Code, private val g: Graph) {
    private val index = code.index
    private val qualifiers = qualifierNames(code)
    private val aliases = code.sources.flatMap { s -> PsiTreeUtil.findChildrenOfType(s.psi, KtTypeAlias::class.java).mapNotNull { it.name } }.toSet()

    fun run() {
        bindings()
        daoMethods()
        viewModels()
    }

    // ----- bindings -----
    /** What the project's code asks dependency injection for: type keys with the qualifiers they are asked with. */
    private val asked = HashMap<String, MutableSet<String?>>()
    /** Heads of generic types asked for with a type variable (`Store<T>`): any binding of that head may be asked for. */
    private val askedGeneric = HashSet<String>()
    /** Qualifier annotations that some request carries: a binding with any other qualifier is asked for by generated code or a library. */
    private val askingQualifiers = HashSet<String>()
    /** The classes Koin is asked for, by simple name (Koin keys are classes). */
    private val koinAsked = HashSet<String>()
    /** A Koin get() whose type can't be worked out: then any definition may be what it gets. */
    private var koinUnknown = false
    private val askedHeads by lazy { asked.keys.mapTo(HashSet()) { it.substringBefore('<') } + askedGeneric }

    private fun bindings() {
        val fnNames = code.sources.flatMap { s -> s.fns.mapNotNull { it.name } }.toHashSet()
        for (s in code.sources) requests(s, fnNames)
        for (s in code.sources) {
            if (s.isTest) continue
            for (f in s.fns) if (f.anns.has("Provides", "Binds")) {
                val declared = key(f.psi)
                // A type read from the body has no type arguments (`= SuspendProvider { }`): any request of that class may be for it.
                provider(f.fq, f.name, f.anns, declared ?: inferredReturns(index, f)?.let { refKey(it) }, declared != null, f.owner, f.src, f.line)
            }
            for (p in s.fields) if (!p.isParam && !p.isLocal && p.anns.has("Provides", "Binds")) provider(p.fq, p.name, p.anns, key(p.psi), true, p.owner, p.src, p.line)
            for (t in s.types) for (a in t.anns) if (a.name in CONTRIBUTIONS && CONTRIBUTIONS[a.name] == null) contribution(t, a)
        }
        if (!koinUnknown) for (n in g.byKind("koin_definition")) koinDefinition(n)
    }

    private fun requests(s: Source, fnNames: Set<String>) {
        inTest = s.isTest
        for (t in s.types) {
            val classInjected = t.anns.any { it.name in INJECTED_CLASSES }
            t.ctors.forEachIndexed { i, c -> if (c.anns.any { it.name in INJECT } || (classInjected && i == 0)) params(c.params) }
            for (f in t.fields) if (!f.isParam && f.anns.has("Inject")) ask(f.psi, f.anns)
            for (f in t.fns) if (f.anns.has("Inject")) params(f.params)
            if (t.anns.any { it.name in COMPONENTS }) for (x in lineage(index, t)) accessors(x)
        }
        for (f in s.fns) {
            if (declares(f.anns) || f.anns.any { it.name in KOIN_ANNOTATED }) {
                params(f.params)
                (f.psi as? KtNamedFunction)?.receiverTypeReference?.let { r -> add(ktKey(r, typeVariables(f.psi)), qualifier(f.anns)) }
            } else if (f.owner == null && f.anns.has("Inject")) params(f.params)
        }
        for (p in s.fields) if (!p.isParam && !p.isLocal && declares(p.anns)) {
            (p.psi as? KtProperty)?.receiverTypeReference?.let { r -> add(ktKey(r, typeVariables(p.psi)), qualifier(p.anns)) }
        }
        if (s.importsFrom("org.koin")) koinRequests(s, fnNames)
    }

    private fun params(ps: List<Param>) { for (p in ps) if (!p.anns.has("Assisted")) ask(p.psi, p.anns) }

    /** Abstract members that take nothing (an accessor's return type is asked for); member injection functions take their target. */
    private fun accessors(t: Type) {
        for (f in t.fns) if (isAccessor(f, t)) ask(f.psi, f.anns)
        for (p in t.fields) if (isAccessor(p, t)) ask(p.psi, p.anns)
    }

    private fun ask(decl: PsiElement, anns: List<Ann>) = add(key(decl), qualifier(anns))

    private fun add(key: String?, q: String?) {
        if (key == null || key == VAR) return
        // Tests are left out here: test sources can hold generated code's expected output (golden files).
        if (!inTest) q?.let { askingQualifiers.add(it.substringBefore('(')) }
        if (VAR in key) askedGeneric.add(key.substringBefore('<')) else asked.getOrPut(key) { HashSet() }.add(q)
    }

    private var inTest = false

    /** Whether a request for [head] (with any type arguments) carries qualifier [q]. */
    private fun isAskedClass(head: String, q: String?): Boolean =
        head in askedGeneric || asked.any { (k, qs) -> k.substringBefore('<') == head && (q in qs || "?" in qs || q == "?") }

    private fun isAsked(key: String, q: String?): Boolean {
        if (key.substringBefore('<') in askedGeneric) return true
        val qs = asked[key] ?: return false
        return q in qs || "?" in qs || q == "?"
    }

    /** The qualifier among [anns], written without packages (`Dispatcher(IO)` for `@Dispatcher(NiaDispatchers.IO)`); "?" when unknown. */
    private fun qualifier(anns: List<Ann>): String? {
        val q = qualifierOf(anns, qualifiers, code) ?: return null
        if ("(?)" in q) return "?"
        return DOTTED.replace(q.replace("::class", "").replace(".class", ""), "$1").filterNot { it.isWhitespace() }
    }

    /**
     * The key of what a declaration is or gives: a parameter's or property's type, a function's return type. Simple names
     * (`Repo`, `Set<Plugin>`), no nullability; a wrapper (`Provider<Repo>`, `Lazy<Repo>`, `() -> Repo`) names what it wraps.
     */
    private fun key(decl: PsiElement): String? = when (decl) {
        is KtParameter -> ktKey(decl.typeReference, typeVariables(decl))
        is KtProperty -> ktKey(decl.typeReference, typeVariables(decl))
        is KtNamedFunction -> ktKey(decl.typeReference, typeVariables(decl))
        is PsiParameter -> javaKey(decl.type.canonicalText, typeVariables(decl))
        is PsiField -> javaKey(decl.type.canonicalText, typeVariables(decl))
        is PsiMethod -> javaKey(decl.returnType?.canonicalText, typeVariables(decl))
        else -> null
    }

    private fun refKey(ref: TypeRef): String = (MUTABLE[ref.simple] ?: ref.simple) +
        if (ref.args.isEmpty()) "" else ref.args.joinToString(",", "<", ">") { refKey(it) }

    private fun typeVariables(el: PsiElement): Set<String> {
        val out = HashSet<String>()
        var p: PsiElement? = el
        while (p != null) {
            if (p is KtTypeParameterListOwner) p.typeParameters.mapNotNullTo(out) { it.name }
            if (p is PsiTypeParameterListOwner) p.typeParameters.mapNotNullTo(out) { it.name }
            p = p.parent
        }
        return out
    }

    private fun ktKey(ref: KtTypeReference?, vars: Set<String>): String? = ref?.typeElement?.let { ktKey(it, vars, true) }

    private fun ktKey(el: KtTypeElement, vars: Set<String>, top: Boolean): String? = when (el) {
        is KtNullableType -> el.innerType?.let { ktKey(it, vars, top) }
        is KtFunctionType -> {
            val r = el.returnTypeReference?.typeElement?.let { ktKey(it, vars, top) } ?: return null
            if (top) r else "()->$r" // at the top, a provider (Metro, kotlin-inject) or an assisted factory of its result
        }
        is KtUserType -> {
            val name = el.referencedName ?: return null
            val args = el.typeArguments
            when {
                top && name in WRAPPERS && args.size == 1 -> args[0].typeReference?.typeElement?.let { ktKey(it, vars, true) }
                name in vars && args.isEmpty() -> VAR
                else -> (MUTABLE[name] ?: name) + if (args.isEmpty()) "" else
                    args.joinToString(",", "<", ">") { a -> a.typeReference?.typeElement?.let { ktKey(it, vars, false) } ?: "*" }
            }
        }
        else -> null
    }

    private fun javaKey(text: String?, vars: Set<String>): String? {
        var t = text?.replace(Regex("@[\\w.]+(\\([^()]*\\))?\\s*"), "")?.replace(Regex("\\?\\s*(extends|super)\\s+"), "")?.replace("?", "*") ?: return null
        t = DOTTED.replace(t, "$1").filterNot { it.isWhitespace() }
        while (true) t = Regex("^(?:Provider|Lazy|Optional)<(.*)>$").matchEntire(t)?.groupValues?.get(1) ?: break
        for (v in vars) t = t.replace(Regex("(?<=^|[<,])${Regex.escape(v)}(?=$|[>,])"), VAR)
        return t.ifEmpty { null }
    }

    /** `@Provides fun provideRepo(...): Repo` or `@Binds fun bind(impl: RepoImpl): Repo` that no request matches. */
    private fun provider(fq: String?, name: String?, anns: List<Ann>, key: String?, exact: Boolean, owner: Type?, src: Source, line: Int) {
        if (fq == null || name == null || key == null || !checkable(key) || anns.any { it.name in MULTIBINDING } || suppressed(anns)) return
        val container = containerOf(owner)
        if (container != null && (container.anns.has("TestInstallIn") || suppressed(container.anns))) return
        val q = qualifier(anns)
        if (q != null && (q == "?" || q.substringBefore('(') !in askingQualifiers)) return
        if (if (exact) isAsked(key, q) else isAskedClass(key.substringBefore('<'), q)) return
        val label = if (container != null) "${container.label}.$name" else name
        record(label, if (anns.has("Binds")) "binds" else "provides", key, q, src, line, funId(fq).takeIf { it in g.nodes }, fq)
    }

    /** `@ContributesBinding class RealRepo : Repo`: unused when nothing asks for Repo, nor for RealRepo itself. */
    private fun contribution(t: Type, a: Ann) {
        if (suppressed(t.anns)) return
        val q = qualifier(t.anns)
        if (q != null && (q == "?" || q.substringBefore('(') !in askingQualifiers)) return
        val self = t.name ?: return
        if (t.typeParams.isNotEmpty() || isAsked(self, q) || isAsked(self, null)) return
        for (ref in contributedTypes(t, a)) {
            val key = refKey(ref)
            if (!checkable(key) || isAsked(key, q)) continue
            record(t.label, "contributes", key, q, t.src, t.line, classId(t.fq).takeIf { it in g.nodes }, "${t.fq} -> $key")
        }
    }

    /** A key droidmap can match exactly: no function type, type variable or type alias (an alias and its expansion are one key). */
    private fun checkable(key: String) = "->" !in key && VAR !in key && key.split('<', '>', ',').none { it in aliases }

    private fun record(label: String, how: String, key: String, q: String?, src: Source, line: Int, node: String?, id: String) {
        g.addMeta("di_unused_binding", linkedMapOf("binding" to label, "how" to how, "type" to key, "qualifier" to q,
            "file" to src.path, "line" to line, "node" to node, "key" to id))
    }

    // ----- Koin -----
    private fun koinRequests(s: Source, fnNames: Set<String>) {
        for (c in s.calls) {
            if (c.name !in KOIN_GETS) continue
            val typed = c.typeArgs.firstOrNull() ?: c.assignedTo?.type
            val literals = c.args.flatMap { a -> classRefs(a.psi).map { it.first.substringAfterLast('.') } }
            if (typed != null || literals.isNotEmpty()) {
                typed?.let { koinAsked.add(it.unwrapped().simple) }
                koinAsked.addAll(literals)
                continue
            }
            if (c.receiver != null || c.name !in KOIN_UNTYPED) continue
            // An untyped get() passed to a call: the callee's parameters say what it gets.
            val arg = c.psi.parent as? KtValueArgument
            val outer = arg?.parent?.parent as? KtCallExpression
            val callee = (outer?.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
            if (outer == null || callee == null) { koinUnknown = true; continue }
            val receiver = (outer.parent as? org.jetbrains.kotlin.psi.KtDotQualifiedExpression)?.takeIf { it.selectorExpression === outer }?.receiverExpression?.text
            val made = constructedType(index, callee, receiver, s, outer)
            if (made != null) { made.ctors.flatMap { it.params }.forEach { p -> p.type?.let { koinAsked.add(it.unwrapped().simple) } }; continue }
            if (callee in fnNames) {
                // A function of the project: any with that name (the receiver isn't known).
                code.sources.flatMap { it.fns }.filter { it.name == callee }.flatMap { it.params }.forEach { p -> p.type?.let { koinAsked.add(it.unwrapped().simple) } }
            }
            // Otherwise a library's function, which takes a library's type.
        }
    }

    /** A Koin single, factory or scoped definition whose classes nothing gets from Koin. */
    private fun koinDefinition(n: Node) {
        val style = n.attrs.str("style")
        if (style !in setOf("single", "factory", "scoped", "singleton") || isTestSet(n.attrs.str("source_set"))) return
        val provides = n.attrs.strings("provides")
        if (provides.isEmpty() || libraryTypeBound(n)) return
        val requested = provides.any { fq ->
            fq.substringAfterLast('.').let { it in koinAsked || it in askedHeads } ||
                g.inEdges(classId(fq)).any { e -> e.source != n.id && !e.attrs.bool("constructs") && e.kind in setOf("injects", "requires", "uses_viewmodel") }
        }
        if (requested) return
        val file = n.file ?: return
        g.addMeta("di_unused_binding", linkedMapOf("binding" to n.label, "how" to "koin", "type" to provides.joinToString(", ") { it.substringAfterLast('.') },
            "file" to file, "line" to n.line, "node" to n.id, "key" to n.id))
    }

    /** Whether the definition is typed, or bound, as a library's type (`single<Interceptor> { ... }`, `bind<Interceptor>()`): its requests can't be seen. */
    private fun libraryTypeBound(n: Node): Boolean {
        val s = code.sources.firstOrNull { it.path == n.file } ?: return true
        val d = s.calls.firstOrNull { it.line == n.line && it.name.removeSuffix("Of") == n.attrs.str("style") } ?: return n.id.startsWith("koin.def::")
        if (d.typeArgs.any { index.resolveType(it.unwrapped().name, s, d.psi) == null }) return true
        var stmt: PsiElement = d.psi
        while (stmt.parent is KtBinaryExpression || stmt.parent is org.jetbrains.kotlin.psi.KtDotQualifiedExpression) stmt = stmt.parent
        val bound = s.calls.filter { (it.name == "bind" || it.name == "binds") && it.isInside(stmt) }
            .flatMap { c -> c.typeArgs.map { it.unwrapped().name } + c.args.flatMap { a -> classRefs(a.psi).map { it.first } } } +
            PsiTreeUtil.findChildrenOfType(stmt, KtBinaryExpression::class.java).filter { it.operationReference.getReferencedName() == "bind" }
                .flatMap { b -> classRefs(b.right).map { it.first } }
        return bound.any { index.resolveType(it, s, d.psi) == null }
    }

    // ----- Room DAO methods -----
    private fun daoMethods() {
        val app = code.references(false)
        val all = code.references(true)
        for (n in g.byKind("room_dao")) {
            val t = index.types[n.id.removePrefix("class::")] ?: continue
            if (t.src.isTest || suppressed(t.anns)) continue
            for (f in t.fns) {
                val name = f.name ?: continue
                if (f.anns.none { it.name in ROOM_METHODS } || f.anns.has("VisibleForTesting", "Override") || suppressed(f.anns)) continue
                if ((f.psi as? KtNamedFunction)?.hasModifier(KtTokens.OVERRIDE_KEYWORD) == true) continue
                val names = listOfNotNull(name, javaGetterProperty(f))
                if (names.any { (app[it] ?: 0) > 0 }) continue
                g.addMeta("room_dao_method_unused", linkedMapOf("dao" to t.label, "method" to name, "tests" to names.sumOf { all[it] ?: 0 },
                    "file" to t.src.path, "line" to f.line, "node" to n.id, "key" to "${t.fq}.$name"))
            }
        }
    }

    /** `items` for a Java `getItems()` without parameters, which Kotlin may read as a property. */
    private fun javaGetterProperty(f: Fn): String? {
        if (f.psi !is PsiMethod || f.params.isNotEmpty()) return null
        val m = Regex("^(?:get|is)([A-Z].*)").matchEntire(f.name ?: return null) ?: return null
        return m.groupValues[1].replaceFirstChar { it.lowercase() }
    }

    // ----- ViewModels -----
    private fun viewModels() {
        val vms = g.byKind("viewmodel").mapNotNull { n -> index.types[n.id.removePrefix("class::")]?.let { n to it } }
            .filter { (n, t) -> !t.src.isTest && !isAbstractClass(t) && !suppressed(t.anns) && g.inEdges(n.id).none { it.kind == "uses_viewmodel" } }
        if (vms.isEmpty()) return
        val byName = vms.groupBy { it.second.name }
        val subclassed = code.sources.flatMap { s -> s.types.flatMap { x -> x.supers.mapNotNull { index.resolveType(it.type.name, x.src, null)?.fq } } }.toHashSet()
        val koinRanges = g.byKind("koin_definition").groupBy { it.file }
        val used = HashSet<String>()
        for (s in code.sources) {
            if (s.isTest || byName.keys.none { it != null && it in s.names }) continue
            references(s, byName.keys.filterNotNull().toSet()) { name, el ->
                for ((_, t) in byName[name].orEmpty()) {
                    if (t.fq in used || (t.src === s && t.psi.textRange.contains(el.textRange))) continue
                    if (isRegistration(s, el, koinRanges[s.path].orEmpty())) continue
                    used.add(t.fq)
                }
            }
        }
        val got = gotAsViewModel()
        val all = code.references(true)
        val app = code.references(false)
        for ((n, t) in vms) {
            // Got through a type it extends: `koinViewModel<Contract.ViewModel>()` with `viewModel<Contract.ViewModel> { RealViewModel() }`.
            if (t.fq in used || t.fq in subclassed || lineage(index, t).any { it.fq in got }) continue
            g.addMeta("viewmodel_unused", linkedMapOf("viewmodel" to t.label, "tests" to (all[t.label] ?: 0) - (app[t.label] ?: 0),
                "file" to t.src.path, "line" to t.line, "node" to n.id, "key" to t.fq))
        }
    }

    /** Project types app code gets as a ViewModel: typed `viewModel<T>()`, `val vm: T by viewModels()`, `vm: T = koinViewModel()`. */
    private fun gotAsViewModel(): Set<String> {
        val out = HashSet<String>()
        for (s in code.sources) {
            if (s.isTest) continue
            for (c in s.calls) {
                if (c.name !in VM_CALLS && c.name !in VM_DELEGATES && c.name !in KOIN_GETS) continue
                val ref = c.typeArgs.firstOrNull() ?: c.assignedTo?.type ?: (c.psi.parent as? KtParameter)?.typeReference?.let { KotlinReader.typeRef(it) } ?: continue
                index.resolveType(ref.unwrapped().name, s, c.psi)?.let { out.add(it.fq) }
            }
        }
        return out
    }

    /** A reference that registers a ViewModel rather than using it: in an annotation, a DI module, or a Koin definition. */
    private fun isRegistration(s: Source, el: PsiElement, koin: List<Node>): Boolean {
        if (PsiTreeUtil.getParentOfType(el, KtAnnotationEntry::class.java) != null || PsiTreeUtil.getParentOfType(el, PsiAnnotation::class.java) != null) return true
        if (index.typesAround(el).any { it.anns.any { a -> a.name in MODULES } }) return true
        val line = s.line(el)
        return koin.any { (it.line ?: Int.MAX_VALUE) <= line && line <= (it.attrs.int("end_line") ?: -1) }
    }

    /** Calls [found] for each reference in [s] to one of [names] (imports and the package line left out). */
    private fun references(s: Source, names: Set<String>, found: (String, PsiElement) -> Unit) {
        if (s.isKotlin) s.psi.accept(object : KtTreeVisitorVoid() {
            override fun visitImportDirective(importDirective: KtImportDirective) {}
            override fun visitPackageDirective(directive: KtPackageDirective) {}
            override fun visitSimpleNameExpression(expression: org.jetbrains.kotlin.psi.KtSimpleNameExpression) {
                if (expression is KtNameReferenceExpression && expression.getReferencedName() in names) found(expression.getReferencedName(), expression)
                super.visitSimpleNameExpression(expression)
            }
        }) else s.psi.accept(object : JavaRecursiveElementVisitor() {
            override fun visitReferenceElement(reference: PsiJavaCodeReferenceElement) {
                val name = reference.referenceName
                if (name != null && name in names && PsiTreeUtil.getParentOfType(reference, PsiImportStatementBase::class.java, PsiPackageStatement::class.java) == null) {
                    found(name, reference)
                }
                super.visitReferenceElement(reference)
            }
        })
    }

    /** `@Suppress("unused")` or `@SuppressWarnings("unused")`: the author says it is meant to look unused. */
    private fun suppressed(anns: List<Ann>) = anns.any { (it.name == "Suppress" || it.name == "SuppressWarnings") && it.psi.text.contains("unused", ignoreCase = true) }
}
