package droidmap.extract

import droidmap.Ann
import droidmap.Code
import droidmap.Field
import droidmap.Fn
import droidmap.Graph
import droidmap.KotlinReader
import droidmap.Param
import droidmap.Source
import droidmap.Type
import droidmap.TypeKind
import droidmap.TypeRef
import droidmap.arg
import droidmap.classRefs
import droidmap.find
import droidmap.has
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/** Annotations that declare a binding rather than ask for one. */
internal fun declares(anns: List<Ann>) = anns.has("Provides", "Binds", "Multibinds", "OptionalBinding", "BindsOptionalOf")

/** Contributions that bind a class into the graphs of a scope, and the multibinding each makes (null: a plain binding). */
internal val CONTRIBUTIONS = mapOf("ContributesBinding" to null, "ContributesIntoSet" to "IntoSet", "ContributesIntoMap" to "IntoMap",
    "ContributesMultibinding" to "IntoSet") // the last is Anvil's, which Metro reads through its interop
/** Annotations that add a binding to a set or map (Dagger's, Hilt's and Metro's). */
internal val MULTIBINDING = setOf("IntoSet", "IntoMap", "ElementsIntoSet")
private val GRAPHS = setOf("DependencyGraph", "GraphExtension")
/** Annotations that make a class or constructor injected. */
internal val INJECT = setOf("Inject", "AssistedInject")

/** An abstract member that takes nothing and declares no binding: an accessor that asks for what it returns (components, graphs, entry points). */
internal fun isAccessor(f: Fn, owner: Type) = f.params.isEmpty() && isAbstractMember(f.psi, owner) && !declares(f.anns)
internal fun isAccessor(p: Field, owner: Type) = !p.isParam && isAbstractMember(p.psi, owner) && !declares(p.anns)

/** Where a member is declared: its class, or for a companion object's, the class around it. */
internal fun containerOf(owner: Type?): Type? = if (owner?.kind == TypeKind.COMPANION) owner.outer ?: owner else owner

/** Whether the project's app code uses Metro (dev.zacsweers.metro). */
fun metroInUse(code: Code) = code.sources.any { !it.isTest && it.importsFrom("dev.zacsweers.metro") }

/** The names of the project's scope annotations (annotation classes annotated @Scope), and javax's @Singleton. */
fun scopeNames(code: Code): Set<String> =
    setOf("Singleton") + code.sources.flatMap { s -> s.types.filter { it.kind == TypeKind.ANNOTATION && it.anns.has("Scope") }.mapNotNull { it.name } }

/** T of a `() -> T` parameter or property, which Metro injects as a provider of T; null for any other type. */
fun lambdaProvided(decl: PsiElement): TypeRef? {
    val ref = when (decl) {
        is KtParameter -> decl.typeReference
        is KtProperty -> decl.typeReference
        else -> null
    }
    val fn = ref?.typeElement as? KtFunctionType ?: return null
    if (fn.parameters.isNotEmpty() || fn.receiverTypeReference != null) return null
    return KotlinReader.typeRef(fn.returnTypeReference)
}

/** What a contribution binds its class as: `binding = binding<Api>()`, Anvil's `boundType = Api::class`, or its one supertype. */
internal fun contributedTypes(t: Type, a: Ann): List<TypeRef> {
    for (arg in a.args) {
        val call = arg.expr as? KtCallExpression ?: continue
        if ((call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() == "binding") {
            return listOfNotNull(KotlinReader.typeRef(call.typeArguments.firstOrNull()?.typeReference))
        }
    }
    a.args.arg("boundType")?.let { b -> return classRefs(b.psi).map { TypeRef(it.first) } }
    val supers = t.supers.filter { it.type.simple != "Any" }
    return if (supers.size == 1) listOf(supers[0].type) else emptyList()
}

/** `@DependencyGraph.Factory` or `@GraphExtension.Factory`: the factory a graph is created with. */
fun isGraphFactory(t: Type) = t.anns.any { a -> a.name == "Factory" && annotationType(a).substringBefore('.') in GRAPHS }

/** The annotation's type as written: `GraphExtension.Factory` for `@GraphExtension.Factory`. */
private fun annotationType(a: Ann): String = (a.psi as? KtAnnotationEntry)?.typeReference?.text?.filterNot { it.isWhitespace() } ?: a.name

/** The scope a Metro annotation names, as its first argument or `scope =`: `AppScope` for `@ContributesBinding(AppScope::class)`. */
fun scopeArgument(a: Ann): String? = classRefs((a.args.arg("scope", 0))?.psi).firstOrNull()?.first?.substringAfterLast('.')

/**
 * Metro (a Kotlin compiler plugin): dependency graphs and graph extensions with their accessors and factories, `@Inject` and
 * `@AssistedInject` classes (the annotation on the class or a constructor) and their injected members, `@Provides` and `@Binds`
 * in binding containers, graphs and contributed interfaces, and the classes `@ContributesBinding`, `@ContributesIntoSet` and
 * `@ContributesIntoMap` bind (they are injectable without `@Inject`). Mapped onto the same edges as Hilt: a class `injects`
 * what its constructor takes, a bound type is `bound_by` its provider or contributed class, a provider `requires` its
 * parameters. Every Metro edge has a `metro` attribute: Metro's compiler reports missing and duplicate bindings, so the
 * Hilt rules leave them alone.
 */
class MetroScan(private val code: Code, private val g: Graph) {
    private val index = code.index
    private val qualifiers = qualifierNames(code)
    private val scopes = scopeNames(code)
    private val metro = mapOf("metro" to true)

    fun run() {
        if (!metroInUse(code)) return
        // Dagger also reads javax.inject's @Inject: in a project that uses both, only the files that import Metro are Metro's.
        val dagger = code.sources.any { !it.isTest && it.importsFrom("dagger") }
        val files = code.sources.filter { s ->
            s.isKotlin && (s.importsFrom("dev.zacsweers.metro") ||
                (!dagger && (s.importsFrom("javax.inject") || s.importsFrom("jakarta.inject") || s.importsFrom("com.squareup.anvil"))))
        }
        for (s in files) for (t in s.types) klass(t)
        for (s in files) {
            for (f in s.fns) {
                if (f.anns.has("Provides", "Binds")) provider(f)
                else if (f.owner == null && f.anns.has("Inject")) injectedFunction(f)
            }
            for (p in s.fields) if (!p.isParam && !p.isLocal && p.anns.has("Provides", "Binds")) provider(p)
        }
    }

    private fun qualifier(anns: List<Ann>) = qualifierOf(anns, qualifiers, code)

    /** `SingleIn(AppScope)` for `@SingleIn(AppScope::class)`, or a scope annotation's name. */
    private fun scopeOf(anns: List<Ann>): String? {
        anns.find("SingleIn")?.let { a -> return "SingleIn(${scopeArgument(a) ?: "?"})" }
        return anns.firstOrNull { it.name in scopes }?.name
    }

    /** The class's node; one that exists keeps its roles. */
    private fun classNode(t: Type) = classId(t.fq).takeIf { it in g.nodes } ?: nodeForClass(g, t, "class")

    private fun isGraph(t: Type?) = t != null && t.anns.any { it.name in GRAPHS }

    /** An `injects` edge from [from] to the project type [decl] asks for: [ref], or T of `Provider<T>`, `Lazy<T>` and `() -> T`. */
    private fun inject(from: String, ref: TypeRef?, decl: PsiElement, anns: List<Ann>, src: Source, line: Int) {
        val target = typeDecl(index, lambdaProvided(decl) ?: ref, src, decl) ?: return
        // A graph extension's factory stands for the graph it creates.
        val to = target.outer?.takeIf { isGraphFactory(target) && isGraph(it) } ?: target
        g.addEdge(from, classNode(to), "injects", src.path, line, mapOf("qualifier" to qualifier(anns)) + metro)
    }

    // ----- classes -----
    private fun klass(t: Type) {
        if (isGraph(t)) graph(t)
        if (isGraphFactory(t)) factory(t)
        if (t.anns.has("BindingContainer", "ContributesTo") && !isGraphFactory(t)) container(t)
        injectable(t)
    }

    /** A graph or graph extension: what its accessors (its own and its supertypes') ask for. */
    private fun graph(t: Type) {
        val a = t.anns.first { it.name in GRAPHS }
        val gid = nodeForClass(g, t, "metro_graph", mapOf("scope" to scopeArgument(a), "extension" to flag(a.name == "GraphExtension")) + metro)
        for (x in lineage(index, t)) accessors(gid, x)
    }

    /** Abstract members that take nothing, other than declarations: what a graph or contributed interface hands out. */
    private fun accessors(from: String, t: Type) {
        for (f in t.fns) if (f.returns != null && isAccessor(f, t)) inject(from, f.returns, f.psi, f.anns, f.src, f.line)
        for (p in t.fields) if (isAccessor(p, t)) inject(from, p.type, p.psi, p.anns, p.src, p.line)
    }

    /** A graph's factory: `create(@Provides x: X)` binds X in the graph, `create(@Includes deps: Deps)` adds what Deps hands out. */
    private fun factory(t: Type) {
        val made = t.fns.firstNotNullOfOrNull { typeDecl(index, it.returns, t.src, it.psi) }
        val graph = t.outer?.takeIf { isGraph(it) } ?: made?.takeIf { isGraph(it) } ?: return
        val gid = classNode(graph)
        if (t.anns.has("ContributesTo")) g.nodes[gid]?.attrs?.putIfAbsent("contributed_to", t.anns.find("ContributesTo")?.let { scopeArgument(it) })
        for (f in t.fns) for (prm in f.params) {
            val dep = typeDecl(index, prm.type, t.src, f.psi) ?: continue
            when {
                prm.anns.has("Provides") -> g.addEdge(classNode(dep), gid, "bound_by", t.src.path, prm.line, mapOf("qualifier" to qualifier(prm.anns), "instance" to true) + metro)
                prm.anns.has("Includes") -> g.addEdge(gid, classNode(dep), "requires", t.src.path, prm.line, mapOf("includes" to true) + metro)
            }
        }
    }

    /** A binding container, or an interface contributed to a scope's graphs (its accessors ask for bindings, as a Hilt entry point's do). */
    private fun container(t: Type) {
        val contributes = t.anns.find("ContributesTo")?.let { scopeArgument(it) }
        val attrs = mapOf("contributes_to" to contributes) + metro
        val companion = t.src.types.firstOrNull { it.outer === t && it.kind == TypeKind.COMPANION }
        val hasDeclarations = listOfNotNull(t, companion).any { x -> x.fns.any { declares(it.anns) } || x.fields.any { declares(it.anns) } }
        if (t.anns.has("BindingContainer") || hasDeclarations) nodeForClass(g, t, "metro_container", attrs)
        if (t.kind == TypeKind.INTERFACE || t.kind == TypeKind.CLASS) {
            val asks = t.fns.any { it.returns != null && isAccessor(it, t) } || t.fields.any { isAccessor(it, t) }
            if (asks) accessors(nodeForClass(g, t, "entry_point", attrs), t)
        }
    }

    /** An @Inject or @AssistedInject class, a contributed one, an @AssistedFactory, or a class with @Inject members. */
    private fun injectable(t: Type) {
        val contributions = t.anns.filter { it.name in CONTRIBUTIONS }
        val ctor = t.ctors.firstOrNull { it.anns.any { a -> a.name in INJECT } }
        val injected = t.kind == TypeKind.CLASS && (ctor != null || t.anns.any { it.name in INJECT } || contributions.isNotEmpty())
        val factory = t.anns.has("AssistedFactory")
        val members = t.fields.filter { !it.isParam && it.anns.has("Inject") } + t.fns.filter { it.anns.has("Inject") }
        if (!injected && !factory && contributions.isEmpty() && members.isEmpty()) return
        val assisted = t.anns.has("AssistedInject") || ctor?.anns?.has("AssistedInject") == true
        val cid = nodeForClass(g, t, if (injected || factory || contributions.isNotEmpty()) "injectable" else "class", mapOf(
            "scope" to scopeOf(t.anns), "assisted" to flag(assisted), "assisted_factory" to flag(factory),
            "contributes_to" to contributions.mapNotNull { scopeArgument(it) }.distinct().ifEmpty { null }) + metro)
        if (injected) for (prm in (ctor ?: t.ctors.firstOrNull())?.params.orEmpty()) {
            if (!prm.anns.has("Assisted")) inject(cid, prm.type, prm.psi, prm.anns, t.src, prm.line)
        }
        for (m in members) when (m) {
            is Field -> inject(cid, m.type, m.psi, m.anns, t.src, m.line)
            is Fn -> for (prm in m.params) inject(cid, prm.type, prm.psi, prm.anns, t.src, prm.line)
            else -> {}
        }
        // An assisted factory makes its class.
        if (factory) for (m in t.fns) typeDecl(index, m.returns, t.src, m.psi)?.let { g.addEdge(cid, classNode(it), "injects", t.src.path, m.line, metro) }
        for (c in contributions) contribute(t, cid, c)
    }

    /** The bindings a contribution adds, as attributes of the class and `bound_by` edges from the project types it binds. */
    private fun contribute(t: Type, cid: String, a: Ann) {
        val multi = CONTRIBUTIONS[a.name]
        val q = qualifier(t.anns)
        val bound = contributedTypes(t, a)
        val keys = bound.map { bindingKey(index, it, t.src, t.psi) }
        val n = g.nodes.getValue(cid)
        @Suppress("UNCHECKED_CAST")
        if (keys.isNotEmpty()) (n.attrs.getOrPut(if (multi == null) "binds" else "multibinds") { ArrayList<String>() } as MutableList<String>).addAll(keys)
        if (multi == null && q != null) n.attrs.putIfAbsent("binds_qualifier", q)
        for (ref in bound) {
            val sup = typeDecl(index, ref, t.src, t.psi) ?: continue
            g.addEdge(classNode(sup), cid, "bound_by", t.src.path, t.line, mapOf("qualifier" to q, "multibinding" to multi, "contributes_to" to scopeArgument(a)) + metro)
        }
    }

    // ----- @Provides and @Binds -----
    private fun provider(d: Fn) = provider(d.fq, d.name, d.anns, d.returns ?: inferredReturns(index, d), d.params, (d.psi as? KtNamedFunction)?.receiverTypeReference,
        d.owner, d.src, d.psi, d.line, d.endLine)

    private fun provider(d: Field) = provider(d.fq, d.name, d.anns, d.type, emptyList(), (d.psi as? KtProperty)?.receiverTypeReference, d.owner, d.src, d.psi, d.line, d.endLine)

    /**
     * A `@Provides` or `@Binds` function or property. `@Binds val Impl.bind: Api` and `@Binds fun Impl.bind(): Api` bind Api to
     * their receiver; `@Binds fun bind(impl: Impl): Api` to their parameter.
     */
    private fun provider(fq: String?, name: String?, anns: List<Ann>, declared: TypeRef?, params: List<Param>,
                         receiver: org.jetbrains.kotlin.psi.KtTypeReference?, owner: Type?, src: Source, at: PsiElement, line: Int, endLine: Int) {
        if (fq == null || name == null) return
        val container = containerOf(owner)
        val q = qualifier(anns)
        val multi = anns.firstOrNull { it.name in MULTIBINDING }?.name
        val returns = declared?.takeUnless { it.fn }?.unwrapped()
        val pid = funId(fq)
        g.addNode(pid, "metro_provider", if (container != null) "${container.label}.$name" else name, src.path, line, src.module, mapOf(
            "source_set" to src.sourceSet, "end_line" to endLine, "style" to if (anns.has("Binds")) "binds" else "provides",
            "returns" to returns?.let { bindingKey(index, it, src, at) }, "qualifier" to q, "scope" to scopeOf(anns), "multibinding" to multi,
            "metro_container" to container?.fq) + metro)
        if (container != null) {
            val cid = if (isGraph(container)) classNode(container) else nodeForClass(g, container, "metro_container", metro)
            g.addEdge(pid, cid, "declared_in", src.path, line, metro)
        }
        typeDecl(index, returns, src, at)?.let { g.addEdge(classNode(it), pid, "bound_by", src.path, line, mapOf("qualifier" to q, "multibinding" to multi) + metro) }
        receiver?.let { r -> typeDecl(index, KotlinReader.typeRef(r), src, at)?.let { g.addEdge(pid, classNode(it), "requires", src.path, line, metro) } }
        for (prm in params) {
            val dep = typeDecl(index, lambdaProvided(prm.psi) ?: prm.type, src, at) ?: continue
            g.addEdge(pid, classNode(dep), "requires", src.path, prm.line, mapOf("qualifier" to qualifier(prm.anns)) + metro)
        }
    }

    /** A top-level `@Inject fun`, which Metro turns into an injectable class: what its parameters ask for. */
    private fun injectedFunction(f: Fn) {
        val fid = nodeForFun(g, f, "function", metro) ?: return
        for (prm in f.params) if (!prm.anns.has("Assisted")) inject(fid, prm.type, prm.psi, prm.anns, f.src, prm.line)
    }
}
