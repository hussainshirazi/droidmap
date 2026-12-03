package droidmap

import droidmap.TestProject.Companion.APP
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Metro's graphs, bindings and contributions as graph nodes and edges. */
class MetroTest {
    @TempDir
    lateinit var tmp: Path

    private val project get() = TestProject(tmp)

    private val app = arrayOf(*APP,
        "app/src/main/kotlin/com/x/AppGraph.kt" to """
            package com.x
            import dev.zacsweers.metro.AppScope
            import dev.zacsweers.metro.DependencyGraph
            import dev.zacsweers.metro.Provides
            import dev.zacsweers.metro.Includes
            @DependencyGraph(AppScope::class)
            interface AppGraph : Accessors {
                val repo: Repo
                fun sessionFactory(): SessionGraph.Factory
                @DependencyGraph.Factory
                fun interface Factory {
                    fun create(@Provides config: Config, @Includes deps: Deps): AppGraph
                }
            }
            interface Accessors { val clock: Clock }
            class Config
            interface Deps
            interface Clock""",
        "app/src/main/kotlin/com/x/Session.kt" to """
            package com.x
            import dev.zacsweers.metro.GraphExtension
            import dev.zacsweers.metro.SessionScope
            @GraphExtension(SessionScope::class)
            interface SessionGraph {
                val tracker: Tracker
                @GraphExtension.Factory
                interface Factory { fun create(): SessionGraph }
            }""",
        "app/src/main/kotlin/com/x/Repo.kt" to """
            package com.x
            import dev.zacsweers.metro.AppScope
            import dev.zacsweers.metro.ContributesBinding
            import dev.zacsweers.metro.ContributesIntoSet
            import dev.zacsweers.metro.Inject
            import dev.zacsweers.metro.SingleIn
            import dev.zacsweers.metro.binding
            interface Repo
            interface Api
            interface Plugin
            @Inject @SingleIn(AppScope::class)
            class RealRepo(private val api: Api, private val clock: () -> Clock) : Repo
            @ContributesBinding(AppScope::class)
            class RepoBinding(private val api: Api) : Repo
            @ContributesBinding(AppScope::class, binding = binding<Tracker>())
            class RealTracker(private val repo: Repo) : Tracker, Plugin
            @ContributesIntoSet(AppScope::class)
            class LogPlugin : Plugin
            interface Tracker""",
        "app/src/main/kotlin/com/x/Bindings.kt" to """
            package com.x
            import dev.zacsweers.metro.AppScope
            import dev.zacsweers.metro.BindingContainer
            import dev.zacsweers.metro.Binds
            import dev.zacsweers.metro.ContributesTo
            import dev.zacsweers.metro.Provides
            @ContributesTo(AppScope::class)
            @BindingContainer
            interface Bindings {
                @Binds val RealRepo.bind: Repo
                companion object {
                    @Provides fun api(config: Config): Api = object : Api {}
                    @Provides fun clock(): Clock = object : Clock {}
                }
            }""")

    @Test
    fun graphsAccessorsAndBindingsAreEdges() {
        val g = buildGraph(project.write(*app).root, Config())
        val graph = g.nodes.getValue("class::com.x.AppGraph")
        assertEquals("metro_graph", graph.kind)
        assertEquals("AppScope", graph.attrs["scope"])
        assertEquals(true, g.nodes.getValue("class::com.x.SessionGraph").attrs["extension"])
        fun out(id: String, kind: String) = g.outEdges(id).filter { it.kind == kind }.map { it.target.removePrefix("class::com.x.") }.toSortedSet()
        // Its own accessors and its supertype's; the extension's factory stands for the extension.
        assertEquals(sortedSetOf("Clock", "Repo", "SessionGraph"), out(graph.id, "injects"))
        assertEquals(sortedSetOf("Deps"), out(graph.id, "requires"))
        assertEquals(sortedSetOf("AppGraph"), out("class::com.x.Config", "bound_by"))
        // An @Inject class (on the class), with a `() -> Clock` provider of Clock.
        assertEquals(sortedSetOf("Api", "Clock"), out("class::com.x.RealRepo", "injects"))
        assertEquals("SingleIn(AppScope)", g.nodes.getValue("class::com.x.RealRepo").attrs["scope"])
        // Repo is bound by the @Binds property and by the contributed class; Tracker by binding<Tracker>(), not by its other supertype.
        val repoBinders = g.outEdges("class::com.x.Repo").filter { it.kind == "bound_by" }.map { it.target }.toSortedSet()
        assertEquals(sortedSetOf("class::com.x.RepoBinding", "fun::com.x.Bindings.bind"), repoBinders)
        assertEquals(listOf("class::com.x.RealTracker"), g.outEdges("class::com.x.Tracker").filter { it.kind == "bound_by" }.map { it.target })
        assertTrue(g.outEdges("class::com.x.Plugin").none { it.target == "class::com.x.RealTracker" })
        assertEquals("IntoSet", g.outEdges("class::com.x.Plugin").single { it.kind == "bound_by" }.attrs["multibinding"])
        // Providers in a companion belong to the container around it; @Binds requires its receiver.
        val api = g.nodes.getValue("fun::com.x.Bindings.Companion.api")
        assertEquals("metro_provider", api.kind)
        assertEquals("Bindings.api", api.label)
        assertEquals(listOf("class::com.x.Bindings"), g.outEdges(api.id).filter { it.kind == "declared_in" }.map { it.target })
        assertEquals(listOf("class::com.x.RealRepo"), g.outEdges("fun::com.x.Bindings.bind").filter { it.kind == "requires" }.map { it.target })
    }

    @Test
    fun metroIsLeftToItsCompilerForMissingBindingsAndChecksSingleInstances() {
        val p = project.write(*app,
            "app/src/main/kotlin/com/x/Db.kt" to """
                package com.x
                import android.content.Context
                import androidx.room.Room
                import dev.zacsweers.metro.AppScope
                import dev.zacsweers.metro.BindingContainer
                import dev.zacsweers.metro.ContributesTo
                import dev.zacsweers.metro.Provides
                import dev.zacsweers.metro.SingleIn
                abstract class AppDatabase
                abstract class OtherDatabase
                @ContributesTo(AppScope::class)
                @BindingContainer
                object DbBindings {
                    @Provides fun db(context: Context): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "app.db").build()
                    @Provides @SingleIn(AppScope::class) fun other(context: Context): OtherDatabase = Room.databaseBuilder(context, OtherDatabase::class.java, "o.db").build()
                }
                class Missing(private val nobody: Unbound)
                interface Unbound
                @dev.zacsweers.metro.Inject class Needs(private val unbound: Unbound)""")
        assertEquals(emptyList(), p.messages("hilt-missing-binding", "hilt-duplicate-binding"))
        val f = p.messages("room-database-not-singleton")
        assertEquals(1, f.size, f.toString())
        assertTrue("DbBindings.db (a Metro @Provides without @SingleIn)" in f[0] && "Annotate the provider @SingleIn(AppScope::class)" in f[0], f[0])
    }
}
