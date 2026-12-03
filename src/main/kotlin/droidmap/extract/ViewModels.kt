package droidmap.extract

import droidmap.Code
import droidmap.Graph
import droidmap.Type
import droidmap.TypeKind

private val VIEWMODEL_BASES = setOf("ViewModel", "AndroidViewModel")

/**
 * Jetpack ViewModels by their supertypes: a class that extends androidx.lifecycle's ViewModel or AndroidViewModel, itself
 * or through the project's own base classes. The DI scans mark the ViewModels they make (@HiltViewModel, Koin's
 * viewModel); this marks the rest, made by the default factory or a factory of the app's own. Abstract and sealed
 * classes are left out: they are never made themselves.
 */
class ViewModelClasses(private val code: Code, private val g: Graph) {
    fun run() {
        for (s in code.sources) {
            if (s.isTest) continue
            for (t in s.types) if (t.kind == TypeKind.CLASS && !isAbstractClass(t) && extendsViewModel(t)) nodeForClass(g, t, "viewmodel")
        }
    }

    private fun extendsViewModel(t: Type): Boolean = lineage(code.index, t).any { x ->
        x.supers.any { sup ->
            sup.type.simple in VIEWMODEL_BASES && code.index.resolveType(sup.type.name, x.src, null) == null && fromLifecycle(x, sup.type.name)
        }
    }

    /** Whether [name] in [t]'s file is androidx.lifecycle's: imported from there, written out, or star-imported. */
    private fun fromLifecycle(t: Type, name: String): Boolean {
        val fq = t.src.importedName(name)
        return fq.startsWith("androidx.lifecycle.") || (fq == name && t.src.starImports.any { it.startsWith("androidx.lifecycle") })
    }
}
