package droidmap.extract

import droidmap.Fn
import droidmap.Graph
import droidmap.Source
import droidmap.Type
import droidmap.TypeRef
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction

/** [t] and its project supertypes, nearest first. */
fun lineage(index: droidmap.Index, t: Type): List<Type> {
    val out = arrayListOf(t)
    var i = 0
    while (i < out.size && out.size < 32) {
        val x = out[i++]
        for (s in x.supers) index.resolveType(s.type.name, x.src, null)?.let { a -> if (out.none { it === a }) out.add(a) }
    }
    return out
}

/** The simple names of every supertype of [t] and its project supertypes, framework ones included (Fragment, AppCompatActivity). */
fun superNames(index: droidmap.Index, t: Type): Set<String> = lineage(index, t).flatMap { x -> x.supers.map { it.type.simple } }.toSet()

/** The constants of an enum class, in order: Kotlin entries or Java enum constants. */
fun enumConstants(t: Type): List<String> = when (val psi = t.psi) {
    is org.jetbrains.kotlin.psi.KtClass -> psi.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtEnumEntry>().mapNotNull { it.name }
    is org.jetbrains.kotlin.com.intellij.psi.PsiClass -> psi.fields.filterIsInstance<org.jetbrains.kotlin.com.intellij.psi.PsiEnumConstant>().map { it.name }
    else -> emptyList()
}

/** An attribute that is set only when true, so graphs stay small. */
fun flag(b: Boolean): Boolean? = if (b) true else null

/** The project class `Name(...)` constructs, or `Outer.Name(...)` for a nested one. */
fun constructedType(index: droidmap.Index, name: String, receiver: String?, src: Source, at: PsiElement?): Type? =
    if (name.firstOrNull()?.isUpperCase() != true) null else index.resolveType(if (receiver == null) name else "$receiver.$name", src, at)

/**
 * What a function without a declared return type gives, when its body says it plainly: a constructor call
 * (`fun newInstance() = Counter()`), or a member of a parameter, `= param.member()` or `= param.member`
 * (a Room database's DAO, a Retrofit service). The type is named by its fully qualified name.
 */
fun inferredReturns(index: droidmap.Index, f: Fn): TypeRef? {
    val body = (f.psi as? KtNamedFunction)?.bodyExpression ?: return null
    val call = (body as? KtDotQualifiedExpression)?.selectorExpression as? KtCallExpression ?: body as? KtCallExpression
    val callee = (call?.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
    if (callee != null) constructedType(index, callee, (body as? KtDotQualifiedExpression)?.receiverExpression?.text, f.src, f.psi)?.let { return TypeRef(it.fq) }
    if (body !is KtDotQualifiedExpression) return null
    val prm = f.params.firstOrNull { it.name == body.receiverExpression.text } ?: return null
    val owner = prm.type?.takeUnless { it.fn }?.let { index.resolveType(it.unwrapped().name, f.src, f.psi) } ?: return null
    val ref = when (val sel = body.selectorExpression) {
        is KtCallExpression -> sel.calleeExpression?.text?.let { n -> owner.fns.firstOrNull { it.name == n && it.returns != null }?.returns }
        is KtNameReferenceExpression -> owner.fields.firstOrNull { it.name == sel.getReferencedName() }?.type
        else -> null
    } ?: return null
    // The member's type, named as its own file names it.
    return index.resolveType(ref.unwrapped().name, owner.src, owner.psi)?.let { TypeRef(it.fq, ref.args) } ?: ref
}

fun classId(fq: String) = "class::$fq"
fun funId(fq: String) = "fun::$fq"

fun nodeForClass(g: Graph, t: Type, kind: String, attrs: Map<String, Any?> = emptyMap()): String =
    g.addNode(classId(t.fq), kind, t.label, t.src.path, t.line, t.src.module, mapOf("source_set" to t.src.sourceSet, "end_line" to t.endLine) + attrs)

fun nodeForFun(g: Graph, f: Fn, kind: String, attrs: Map<String, Any?> = emptyMap()): String? {
    val fq = f.fq ?: return null
    return g.addNode(funId(fq), kind, f.name, f.src.path, f.line, f.src.module, mapOf("end_line" to f.endLine) + attrs)
}
