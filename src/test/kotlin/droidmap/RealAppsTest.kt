package droidmap

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Patterns met in large open-source apps (Bitwarden, Pocket Casts, Thunderbird, Wikipedia, DuckDuckGo,
 * NewPipe, Home Assistant), each of which gave a false finding before droidmap understood it.
 */
class RealAppsTest {
    @TempDir
    lateinit var tmp: Path

    private fun build(vararg files: Pair<String, String>): Pair<Graph, List<Finding>> {
        val root = TestProject(tmp).write(*files).root
        val g = buildGraph(root)
        return g to runChecks(g, Config.load(root))
    }

    private fun List<Finding>.of(vararg rules: String) = filter { it.rule in rules }.map { "${it.rule} ${it.message}" }

    private val app = arrayOf(
        "settings.gradle.kts" to """include(":app")""",
        "app/build.gradle.kts" to """plugins { id("com.android.application") }""",
    )

    private val hiltImports = """
        import dagger.Module
        import dagger.Provides
        import dagger.hilt.InstallIn
        import dagger.hilt.components.SingletonComponent
        import dagger.assisted.Assisted
        import dagger.assisted.AssistedFactory
        import dagger.assisted.AssistedInject
        import javax.inject.Inject"""

    @Test
    fun hiltKeysHaveTypeArgumentsButNoNullability() {
        val (_, f) = build(*app,
            "app/src/main/kotlin/com/x/Di.kt" to """
                package com.x
                $hiltImports

                interface Store<T>
                class A
                class B
                class Db { fun itemDao(): ItemDao = ItemDao() }
                class ItemDao
                class Missing
                class Gone

                @Module @InstallIn(SingletonComponent::class) object StoreModule {
                    @Provides fun a(): Store<A> = TODO()
                    @Provides fun b(): Store<B> = TODO()
                }
                @Module @InstallIn(SingletonComponent::class) object WatchModule {
                    @Provides fun a(): Store<A?> = TODO()
                }
                @Module @InstallIn(SingletonComponent::class) object DbModule {
                    @Provides fun db() = Db()
                    @Provides fun dao(db: Db) = db.itemDao()
                }
                class Repo @Inject constructor(dao: ItemDao, a: Store<A>, b: Store<B>)
                class Unbuilt @AssistedInject constructor(@Assisted id: Long, missing: Missing)
                class Job @AssistedInject constructor(@Assisted id: Long, gone: Gone)
                @AssistedFactory interface JobFactory { fun create(id: Long): Job }""")
        // Store<A> and Store<B> are two keys, Store<A?> is Store<A>; the DAO's type comes from the body; a class
        // only an @AssistedFactory makes is checked, one nothing makes is not.
        val found = f.of("hilt-duplicate-binding", "hilt-missing-binding")
        assertEquals(2, found.size, found.toString())
        assertTrue(found.any { it.startsWith("hilt-duplicate-binding") && "Store<com.x.A>" in it && "StoreModule.a" in it && "WatchModule.a" in it }, found.toString())
        assertTrue(found.any { it.startsWith("hilt-missing-binding") && "Gone" in it }, found.toString())
    }

    @Test
    fun hiltDuplicatesCountOnlyWithinOneApp() {
        fun project(wearDeps: String) = build(
            "settings.gradle.kts" to """include(":phone", ":wear", ":phonedi", ":weardi")""",
            "phone/build.gradle.kts" to """
                plugins { id("com.android.application") }
                dependencies { implementation(project(":phonedi")) }""",
            "wear/build.gradle.kts" to """
                plugins { id("com.android.application") }
                dependencies { $wearDeps }""",
            "phonedi/build.gradle.kts" to """plugins { id("com.android.library") }""",
            "weardi/build.gradle.kts" to """plugins { id("com.android.library") }""",
            "phonedi/src/main/kotlin/com/x/PhoneModule.kt" to """
                package com.x
                $hiltImports
                class Token
                @Module @InstallIn(SingletonComponent::class) object PhoneModule { @Provides fun token(): Token = Token() }
                class User @Inject constructor(t: Token)""",
            "weardi/src/main/kotlin/com/x/WearModule.kt" to """
                package com.x
                $hiltImports
                @Module @InstallIn(SingletonComponent::class) object WearModule { @Provides fun token(): Token = Token() }""",
        ).second.of("hilt-duplicate-binding")
        assertEquals(emptyList(), project("""implementation(project(":weardi"))"""))
        val both = project("""implementation(project(":weardi")); implementation(project(":phonedi"))""")
        assertTrue(both.size == 1 && "PhoneModule.token" in both[0] && "WearModule.token" in both[0], both.toString())
    }

    @Test
    fun hiltKeysOfLibraryClassesWithOneName() {
        // Pocket Casts' Wear app: Horologist has a TokenBundleRepository for the phone and another for the watch.
        fun module(name: String, lib: String) = """
            package com.x
            $hiltImports
            import $lib.TokenBundleRepository
            import $lib.TokenBundleRepositoryImpl
            @Module @InstallIn(SingletonComponent::class) object $name { @Provides fun repo(): TokenBundleRepository<Token> = TokenBundleRepositoryImpl() }"""
        fun duplicates(phoneLib: String) = build(*app,
            "app/src/main/kotlin/com/x/Token.kt" to """
                package com.x
                class Token""",
            "app/src/main/kotlin/com/x/PhoneModule.kt" to module("PhoneModule", phoneLib),
            "app/src/main/kotlin/com/x/WatchModule.kt" to module("WatchModule", "com.google.horologist.auth.data.tokenshare"),
        ).second.of("hilt-duplicate-binding")
        assertEquals(emptyList(), duplicates("com.google.horologist.auth.data.phone.tokenshare"))
        assertEquals(1, duplicates("com.google.horologist.auth.data.tokenshare").size)
    }

    @Test
    fun koinDefinitionsMadeByFunctions() {
        val (_, f) = build(*app,
            "app/src/main/kotlin/com/x/vib/Vibrator.kt" to """
                package com.x.vib
                interface Vibrator
                internal class AndroidVibrator : Vibrator
                internal fun systemVibrator(): Vibrator = AndroidVibrator()""",
            "app/src/main/kotlin/com/x/text/Text.kt" to """
                package com.x.text
                class Counter { companion object { fun newInstance() = Counter() } }
                class Machine { class Factory }
                interface Clock
                object Clocks { fun system(): Clock = object : Clock {} }
                interface Reader
                interface Writer
                class Files : Reader, Writer
                interface Cache
                class Memory : Cache
                class Lonely""",
            "app/src/main/kotlin/com/x/ui/Screen.kt" to """
                package com.x.ui
                import com.x.vib.Vibrator
                import com.x.text.*
                class Screen(v: Vibrator, c: Counter, f: Machine.Factory, clock: Clock, r: Reader, w: Writer, cache: Cache)
                class Needs(l: Lonely)""",
            "app/src/main/kotlin/com/x/Di.kt" to """
                package com.x
                import com.x.vib.systemVibrator
                import com.x.text.Clocks
                import com.x.text.Counter
                import com.x.text.Files
                import com.x.text.Machine
                import com.x.text.Memory
                import com.x.text.Cache
                import com.x.text.Reader
                import com.x.text.Writer
                import com.x.ui.Needs
                import com.x.ui.Screen
                import org.koin.dsl.bind
                import org.koin.dsl.binds
                import org.koin.core.module.dsl.withOptions
                import org.koin.dsl.module

                val appModule = module {
                    factory { systemVibrator() }
                    factory { Counter.newInstance() }
                    factory { Machine.Factory() }
                    single { Clocks.system() }
                    single { Files() }.binds(arrayOf(Reader::class, Writer::class))
                    single { Memory() } withOptions { bind<Cache>() }
                    single { Screen(get(), get(), get(), get(), get(), get(), get()) }
                    single { Needs(get()) }
                }""")
        val found = f.of("koin-missing-definition")
        assertTrue(found.size == 1 && found[0].startsWith("koin-missing-definition Needs gets Lonely"), found.toString())
    }

    @Test
    fun roomDestructiveFallbacksBelongToTheirDatabase() {
        fun schemas(db: String, versions: IntRange) = versions.map {
            "app/schemas/com.x.$db/$it.json" to """{"formatVersion":1,"database":{"version":$it,"identityHash":"h$it","entities":[],"views":[]}}"""
        }.toTypedArray()
        val (_, f) = build(*app, *schemas("AppDb", 1..4), *schemas("CacheDb", 1..2),
            "app/src/main/kotlin/com/x/Db.kt" to """
                package com.x
                import androidx.room.Database
                import androidx.room.Room
                import androidx.room.RoomDatabase
                import androidx.room.migration.Migration

                @Database(entities = [], version = 4) abstract class AppDb : RoomDatabase()
                @Database(entities = [], version = 2) abstract class CacheDb : RoomDatabase()
                @Database(entities = [], version = 1, exportSchema = false) abstract class LogDb : RoomDatabase()
                val MIGRATION_3_4 = Migration(3, 4) {}

                fun app(c: Context) = Room.databaseBuilder(c, AppDb::class.java, "a").addMigrations(MIGRATION_3_4)
                    .fallbackToDestructiveMigrationFrom(1).build()
                fun cache(c: Context) = Room.databaseBuilder<CacheDb>(c, "c").fallbackToDestructiveMigration().build()
                fun log(c: Context) = Room.databaseBuilder(c, LogDb::class.java, "l").fallbackToDestructiveMigrationOnDowngrade().build()""",
            "app/src/test/kotlin/com/x/DbTest.kt" to """
                package com.x
                import androidx.room.Room
                fun inMemory(c: Context) = Room.inMemoryDatabaseBuilder(c, AppDb::class.java).fallbackToDestructiveMigration().build()""")
        val paths = f.filter { it.rule == "room-migration-path" }.associate { it.message.substringBefore(' ') to (it.severity to it.message) }
        // AppDb: version 1 is wiped on purpose, version 2 is stuck.
        val app = paths["AppDb"] ?: error(f.map { "${it.rule} ${it.message}" }.toString())
        assertTrue(app.first == "error" && "from version 2:" in app.second && "IllegalStateException" in app.second, app.toString())
        // CacheDb: its own fallback deletes the data of users on version 1.
        val cache = paths.getValue("CacheDb")
        assertTrue(cache.first == "warning" && "deletes the database of users on it" in cache.second, cache.toString())
        val fallbacks = f.of("room-destructive-fallback").sorted()
        assertEquals(3, fallbacks.size, fallbacks.toString()) // not the test's in-memory database
        assertTrue(fallbacks.any { "when they update from versions 1" in it || "when they update from version 1" in it }, fallbacks.toString())
        assertTrue(fallbacks.any { "an older version of the app is installed over a newer one" in it }, fallbacks.toString())
    }

    @Test
    fun roomMigrationsMadeByHelpersAndAddedElsewhere() {
        val (_, f) = build(*app,
            "app/src/main/kotlin/com/x/Db.kt" to """
                package com.x
                import androidx.room.Database
                import androidx.room.RoomDatabase
                @Database(entities = [], version = 4, exportSchema = false) abstract class AppDb : RoomDatabase()""",
            "app/src/main/kotlin/com/x/Migrations.kt" to """
                package com.x
                import androidx.room.migration.Migration
                import androidx.sqlite.db.SupportSQLiteDatabase
                fun added(from: Int, to: Int, sql: String) = Migration(from, to) { db -> db.execSQL(sql) }
                class Rebuild(from: Int, to: Int) : Migration(from, to) { override fun migrate(db: SupportSQLiteDatabase) {} }
                val FIRST = added(1, 2, "CREATE TABLE a (id INTEGER NOT NULL PRIMARY KEY)")""",
            "app/src/main/kotlin/com/x/DbModule.kt" to """
                package com.x
                import androidx.room.Room
                fun db(c: Context) = Room.databaseBuilder(c, AppDb::class.java, "a")
                    .addMigrations(FIRST, added(2, 3, "CREATE TABLE b (id INTEGER NOT NULL PRIMARY KEY)"), Rebuild(3, 4)).build()""")
        assertEquals(emptyList(), f.of("room-migration-path", "room-migration-unused"))
    }

    @Test
    fun aSchemaFileChangedAfterItsVersionShipped() {
        val t = "\${TABLE_NAME}"
        fun schema(v: Int, cols: String) =
            """{"formatVersion":1,"database":{"version":$v,"identityHash":"h$v","entities":[{"tableName":"t","createSql":"CREATE TABLE IF NOT EXISTS `$t` ($cols)","fields":[],"indices":[],"foreignKeys":[]}],"views":[]}}"""
        val dir = "app/schemas/com.x.AppDb"
        val (_, f) = build(*app,
            "$dir/1.json" to schema(1, "`id` INTEGER NOT NULL, PRIMARY KEY(`id`)"),
            // 2.json has b, added to it after version 2 shipped: version 3 adds it.
            "$dir/2.json" to schema(2, "`id` INTEGER NOT NULL, `a` INTEGER NOT NULL DEFAULT 0, `b` TEXT, PRIMARY KEY(`id`)"),
            "$dir/3.json" to schema(3, "`id` INTEGER NOT NULL, `a` INTEGER NOT NULL DEFAULT 0, `b` TEXT, PRIMARY KEY(`id`)"),
            "app/src/main/kotlin/com/x/Db.kt" to """
                package com.x
                import androidx.room.Database
                import androidx.room.RoomDatabase
                import androidx.room.migration.Migration
                @Database(entities = [], version = 3) abstract class AppDb : RoomDatabase()
                val MIGRATION_1_2 = Migration(1, 2) { it.execSQL("ALTER TABLE t ADD COLUMN a INTEGER NOT NULL DEFAULT 0") }
                val MIGRATION_2_3 = Migration(2, 3) { it.execSQL("ALTER TABLE t ADD COLUMN b TEXT") }""")
        val sql = f.filter { it.rule == "room-migration-sql" }
        assertTrue(sql.size == 1 && sql[0].severity == "info" && "2.json was probably changed after version 2 shipped" in sql[0].message,
            sql.map { "${it.severity} ${it.message}" }.toString())
    }

    @Test
    fun navigationHostsAndWrappers() {
        val (g, f) = build(*app,
            "app/src/main/kotlin/com/x/Nav.kt" to """
                package com.x
                import androidx.navigation.NavGraphBuilder
                import androidx.navigation.compose.NavHost
                import androidx.navigation.compose.composable
                import androidx.wear.compose.navigation.SwipeDismissableNavHost
                import kotlinx.serialization.Serializable

                @Serializable object Home
                @Serializable data class Detail(val id: Long)
                inline fun <reified T : Any> NavGraphBuilder.screen(noinline content: @Composable () -> Unit) { composable<T> { content() } }

                fun PhoneNav(nav: NavHostController) {
                    NavHost(nav, startDestination = Home) { screen<Home> { }; screen<Detail> { } }
                }
                fun openDetail(nav: NavHostController) = nav.navigate(Detail(1))

                object Routes {
                    const val PLAYER = "player"
                    fun WearNav(nav: NavHostController) {
                        SwipeDismissableNavHost(nav, "list") { composable("list") { }; composable(this@Routes.PLAYER) { } }
                    }
                    fun play(nav: NavHostController) = nav.navigate(PLAYER)
                    fun wrong(nav: NavHostController) = nav.navigate("nowhere")
                }""")
        val destinations = g.nodes.values.filter { it.kind == "nav_destination" }.map { it.label }.toSet()
        assertTrue(destinations.containsAll(setOf("Home", "Detail", "list", "player")) && "T" !in destinations, destinations.toString())
        val nav = f.filter { it.rule.startsWith("nav-") }.map { "${it.rule} ${it.message.substringBefore(':')}" }
        assertTrue(nav.size == 1 && nav[0].startsWith("nav-unknown-target") && "nowhere" in nav[0], nav.toString())
    }

    @Test
    fun aNestedComponentInAManifestWhoseNamespaceIsAConstant() {
        val (_, f) = build(
            "settings.gradle.kts" to """include(":app")""",
            "buildSrc/src/main/kotlin/Config.kt" to """const val APP_ID = "com.x"""",
            "app/build.gradle.kts" to """
                plugins { id("com.android.application") }
                android { namespace = APP_ID }""",
            "app/src/main/AndroidManifest.xml" to """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                  <application><activity android:name=".Router"/><service android:name=".Router${'$'}Fetcher"/></application>
                </manifest>""",
            "app/src/main/kotlin/com/x/Router.kt" to """
                package com.x
                class Router : Activity() {
                    class Fetcher : Service()
                    fun fetch() { startService(Intent(this, Fetcher::class.java)) }
                }""")
        assertEquals(emptyList(), f.of("component-not-in-manifest"))
    }
}
