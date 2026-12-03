package droidmap

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReachTest {
    @TempDir
    lateinit var tmp: Path

    private val nav = "app/src/main/kotlin/com/x/AppNav.kt"
    private val screens = "app/src/main/kotlin/com/x/Screens.kt"

    private fun graph(): Graph = buildGraph(TestProject(tmp).write(
        "settings.gradle.kts" to """include(":app")""",
        "app/build.gradle.kts" to """plugins { id("com.android.application") }""",
        nav to """
            package com.x
            import androidx.compose.runtime.Composable
            import androidx.navigation.NavHostController
            import androidx.navigation.compose.NavHost
            import androidx.navigation.compose.composable
            import androidx.navigation.compose.navigation
            import androidx.navigation.navDeepLink

            @Composable
            fun AppNav(nav: NavHostController) {
                TopBar(onSearch = { nav.navigate("search") })
                NavHost(nav, startDestination = "home") {
                    composable("home") { HomeScreen(nav, onOpen = { id -> nav.navigate("detail/${'$'}id") }) }
                    composable("detail/{id}", deepLinks = listOf(navDeepLink { uriPattern = "app://detail/{id}" })) { DetailScreen() }
                    navigation(startDestination = "settings/main", route = "settings") {
                        composable("settings/main") { SettingsScreen(onAbout = { nav.navigate("about") }) }
                    }
                    composable("about") { AboutScreen() }
                    composable("search") { SearchScreen() }
                    composable("orphan") { OrphanScreen() }
                }
            }""",
        screens to """
            package com.x
            import androidx.compose.runtime.Composable
            import androidx.navigation.NavHostController

            @Composable fun TopBar(onSearch: () -> Unit) {}
            @Composable fun HomeScreen(nav: NavHostController, onOpen: (Long) -> Unit) { Button(onClick = { nav.navigate("settings") }) }
            @Composable fun Button(onClick: () -> Unit) {}
            @Composable fun DetailScreen() {}
            @Composable fun SettingsScreen(onAbout: () -> Unit) {}
            @Composable fun AboutScreen() {}
            @Composable fun SearchScreen() {}
            @Composable fun OrphanScreen() {}""",
    ).root)

    private fun Reach.path(route: String) = pathTo("nav.dest::$route")?.joinToString(" -> ") { it.label + (it.via?.let { v -> " ($v)" } ?: "") }

    @Test
    fun pathsFromTheStart() {
        val r = Reach(graph())
        assertEquals("home", r.path("home"))
        // A navigate call in the destination's content.
        assertEquals("home -> detail/{id}", r.path("detail/{id}"))
        // One in the screen a destination shows, into a nested graph, which lands on its start.
        assertEquals("home -> settings/main", r.path("settings/main"))
        assertEquals("home -> settings/main -> about", r.path("about"))
        // One outside any destination can be made from anywhere.
        assertEquals("home -> search (AppNav)", r.path("search"))
        assertNull(r.path("orphan"))
    }

    @Test
    fun theDiffSaysHowToGetToTheChangedScreens() {
        val g = graph()
        val changes = Changes("main", listOf(FileChange(screens, emptyList(), whole = true)), emptyList())
        val report = diffReport(g, changes, emptyList(), setOf(screens, nav))
        val text = formatDiff(report, markdown = true)
        assertTrue("| `DetailScreen` | `home` → `detail/{id}`; or open `app://detail/{id}` |" in text, text)
        assertTrue("| `AboutScreen` | `home` → `settings/main` → `about` |" in text, text)
        assertTrue("| `SearchScreen` | `home` → `search` (from `AppNav`) |" in text, text)
        assertTrue("| `HomeScreen` | `home`, a start destination |" in text, text)
        assertTrue("| `OrphanScreen` | no path found: nothing droidmap can follow leads to `orphan` |" in text, text)
        assertTrue("How to get there" in formatDiff(report, markdown = false))
    }

    @Test
    fun aNestedGraphAsTheStart() {
        // Now in Android: the NavHost starts at a nested graph, and helpers navigate from outside any destination.
        val g = buildGraph(TestProject(tmp).write(
            "settings.gradle.kts" to """include(":app")""",
            "app/build.gradle.kts" to """plugins { id("com.android.application") }""",
            nav to """
                package com.x
                import androidx.compose.runtime.Composable
                import androidx.navigation.NavHostController
                import androidx.navigation.compose.NavHost
                import androidx.navigation.compose.composable
                import androidx.navigation.compose.navigation

                fun NavHostController.openTopic() = navigate("topic")

                @Composable
                fun AppNav(nav: NavHostController) {
                    NavHost(nav, startDestination = "base") {
                        navigation(startDestination = "foryou", route = "base") {
                            composable("foryou") { ForYouScreen() }
                        }
                        composable("topic") { TopicScreen() }
                    }
                }
                @Composable fun ForYouScreen() {}
                @Composable fun TopicScreen() {}""",
        ).root)
        val r = Reach(g)
        assertEquals("foryou", r.path("foryou"))
        assertEquals("foryou -> topic (openTopic)", r.path("topic"))
        // The graph's content is its destinations: ForYouScreen is shown by foryou alone.
        assertEquals(listOf("nav.dest::foryou"), r.destinationsOf(g.nodes.values.first { it.label == "ForYouScreen" }.id))
    }

    @Test
    fun showSaysHowToGetThere() {
        val g = graph()
        val about = show(g, g.nodes.values.first { it.label == "AboutScreen" }.id)
        assertTrue("how to get there: home -> settings/main -> about" in formatShow(about), formatShow(about))
        assertEquals(listOf("home", "settings/main", "about"), (about.toMap()["path"] as Map<*, *>)["path"].let { p ->
            (p as List<*>).map { (it as Map<*, *>)["destination"] } })
    }
}
