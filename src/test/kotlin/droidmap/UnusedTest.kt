package droidmap

import droidmap.TestProject.Companion.APP
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Bindings nothing asks for, DAO methods nothing calls, ViewModels nothing gets. */
class UnusedTest {
    @TempDir
    lateinit var tmp: Path

    private val project get() = TestProject(tmp)

    private fun kt(name: String, text: String) = "app/src/main/kotlin/com/x/$name.kt" to "package com.x\n" + text.trimIndent()

    @Test
    fun hiltBindingsNothingAsksFor() {
        val p = project.write(*APP,
            kt("Di", """
                import dagger.Binds
                import dagger.Module
                import dagger.Provides
                import dagger.multibindings.IntoSet
                import javax.inject.Inject
                import javax.inject.Named
                import javax.inject.Provider
                import javax.inject.Qualifier
                @Qualifier annotation class Io
                @Qualifier annotation class Generated
                interface Repo
                class RealRepo @Inject constructor(@Named("base") val url: String) : Repo
                interface Store<T>
                class Client
                class Cache
                interface Plugin
                @Module object NetModule {
                    @Provides fun client(): Client = Client()
                    @Provides @Named("base") fun baseUrl(): String = "https://x"
                    @Provides @Named("unused") fun otherUrl(): String = "https://y"
                    @Provides @Io fun io(): Cache = Cache()
                    @Provides fun cache(): Cache = Cache()
                    @Provides @Generated fun generated(): Cache = Cache()
                    @Provides @IntoSet fun plugin(): Plugin = object : Plugin {}
                    @Provides fun stringStore(): Store<String> = object : Store<String> {}
                    @Provides fun intStore(): Store<Int> = object : Store<Int> {}
                    @Provides fun inferred() = ArrayList<String>()
                }
                @Module abstract class RepoModule {
                    @Binds abstract fun bindRepo(impl: RealRepo): Repo
                }
                class UsesClient @Inject constructor(private val client: Provider<Client>, @Io private val cache: dagger.Lazy<Cache>)
                class Screen { @Inject lateinit var stores: Store<String>; @Inject lateinit var list: ArrayList<Int> }"""),
            "app/src/test/kotlin/com/x/FakeModule.kt" to """
                package com.x
                @dagger.Module object FakeModule { @dagger.Provides fun fake(): Client = Client() }""")
        val f = p.messages("di-unused-binding")
        assertEquals(listOf(
            "di-unused-binding NetModule.cache provides Cache, but nothing in the project asks for it (no @Inject constructor or field, provider or " +
                "component accessor takes it): remove it, or baseline the finding if generated code or a library asks for it",
            "di-unused-binding NetModule.intStore provides Store<Int>, but nothing in the project asks for it (no @Inject constructor or field, provider or " +
                "component accessor takes it): remove it, or baseline the finding if generated code or a library asks for it",
            "di-unused-binding NetModule.otherUrl provides String @Named(unused), but nothing in the project asks for it (no @Inject constructor or field, " +
                "provider or component accessor takes it): remove it, or baseline the finding if generated code or a library asks for it",
            "di-unused-binding RepoModule.bindRepo binds Repo, but nothing in the project asks for it (no @Inject constructor or field, provider or " +
                "component accessor takes it): remove it, or baseline the finding if generated code or a library asks for it",
        ), f.sorted())
        // An entry point's accessor asks for Repo; a test asks for Cache.
        p.write(kt("Entry", """
            import dagger.hilt.EntryPoint
            @EntryPoint interface Entry { fun repo(): Repo }"""),
            "app/src/test/kotlin/com/x/CacheTest.kt" to """
                package com.x
                import javax.inject.Inject
                class CacheTest @Inject constructor(val cache: Cache)""")
        assertEquals(listOf("intStore", "otherUrl"), p.findings().filter { it.rule == "di-unused-binding" }.map { it.message.substringAfter("NetModule.").substringBefore(' ') }.sorted())
    }

    @Test
    fun metroAndKotlinInjectRequestsAndContributions() {
        val p = project.write(*APP,
            kt("Graph", """
                import dev.zacsweers.metro.AppScope
                import dev.zacsweers.metro.BindingContainer
                import dev.zacsweers.metro.ContributesBinding
                import dev.zacsweers.metro.ContributesTo
                import dev.zacsweers.metro.DependencyGraph
                import dev.zacsweers.metro.Inject
                import dev.zacsweers.metro.Provides
                @DependencyGraph(AppScope::class) interface AppGraph { val home: Home }
                @Inject class Home(private val clock: () -> Clock, private val repo: Repo)
                interface Clock
                interface Repo
                interface Logger
                interface Unused
                @ContributesBinding(AppScope::class) class RealRepo : Repo
                @ContributesBinding(AppScope::class) class RealLogger : Logger
                @ContributesBinding(AppScope::class) class RealUnused : Unused
                class Wants(@Inject val logger: RealLogger)
                @ContributesTo(AppScope::class) interface LoggerAccess { val logger: RealLogger }
                @BindingContainer object Clocks {
                    @Provides fun clock(): Clock = object : Clock {}
                    @Provides fun spare(): Logger = object : Logger {}
                }"""))
        val f = p.messages("di-unused-binding").sorted()
        assertEquals(2, f.size, f.toString())
        assertTrue(f[0].startsWith("di-unused-binding Clocks.spare provides Logger"), f[0])
        assertEquals("di-unused-binding RealUnused's @ContributesBinding binds it as Unused, but nothing in the project asks for Unused, nor for " +
            "RealUnused itself: remove the annotation, or baseline the finding if generated code or a library asks for it", f[1])
    }

    @Test
    fun koinDefinitionsNothingGets() {
        val p = project.write(*APP,
            kt("Koin", """
                import org.koin.dsl.module
                import org.koin.core.module.dsl.singleOf
                import org.koin.androidx.viewmodel.dsl.viewModel
                class Api
                class Repo(val api: Api)
                class Orphan
                class Cache
                interface Interceptor
                class AuthInterceptor : okhttp3.Interceptor
                class Screen : org.koin.core.component.KoinComponent { private val repo: Repo by inject() }
                val appModule = module {
                    single { Api() }
                    single { Repo(get()) }
                    singleOf(::Orphan)
                    factory { Cache() }
                    single<okhttp3.Interceptor> { AuthInterceptor() }
                }
                fun use(c: org.koin.core.component.KoinComponent) { val cache: Cache = c.getKoin().get() }"""))
        val f = p.messages("di-unused-binding")
        assertEquals(1, f.size, f.toString())
        assertTrue(f[0].startsWith("di-unused-binding The Koin definition appModule.single Orphan provides Orphan, but nothing gets it from Koin"), f[0])
        // A get() whose type can't be worked out may get anything.
        p.write(kt("More", """
            import org.koin.dsl.module
            val more = module { single { get() } }"""))
        assertEquals(emptyList(), p.messages("di-unused-binding"))
    }

    @Test
    fun daoMethodsNothingCalls() {
        val p = project.write(*APP,
            kt("Dao", """
                import androidx.room.Dao
                import androidx.room.Insert
                import androidx.room.Query
                import androidx.annotation.VisibleForTesting
                @Dao interface ItemDao {
                    @Query("SELECT * FROM item") fun all(): List<Item>
                    @Query("SELECT * FROM item WHERE id = :id") fun byId(id: Long): Item
                    @Insert fun insert(item: Item)
                    @VisibleForTesting @Query("DELETE FROM item") fun clear()
                    @Query("SELECT COUNT(*) FROM item") fun count(): Int
                }
                class Item
                class Repo(private val dao: ItemDao) { fun items() = dao.all(); val loader = dao::insert }"""),
            "app/src/main/java/com/x/OldDao.java" to """
                package com.x;
                import androidx.room.Dao;
                import androidx.room.Query;
                @Dao public interface OldDao {
                    @Query("SELECT * FROM item") java.util.List<Item> getItems();
                    @Query("SELECT * FROM item") java.util.List<Item> getOthers();
                }""",
            kt("Old", "class Old(private val dao: OldDao) { val items = dao.items }"),
            "app/src/test/kotlin/com/x/ItemDaoTest.kt" to """
                package com.x
                class ItemDaoTest { fun t(dao: ItemDao) { dao.count() } }""")
        assertEquals(listOf(
            "room-dao-method-unused ItemDao.byId() is never called by app code: remove it, or annotate it @VisibleForTesting if tests need it",
            "room-dao-method-unused ItemDao.count() is never called by app code (only tests call it): remove it, or annotate it @VisibleForTesting if tests need it",
            "room-dao-method-unused OldDao.getOthers() is never called by app code: remove it, or annotate it @VisibleForTesting if tests need it",
        ), p.messages("room-dao-method-unused").sorted())
    }

    @Test
    fun viewModelsNothingGets() {
        val p = project.write(*APP,
            kt("Vms", """
                import androidx.lifecycle.ViewModel
                import androidx.lifecycle.ViewModelProvider
                import dagger.Binds
                import dagger.Module
                import dagger.multibindings.IntoMap
                abstract class BaseViewModel : ViewModel()
                class HomeViewModel : BaseViewModel()
                class DetailViewModel : ViewModel()
                class OldViewModel : BaseViewModel() { companion object { fun make() = OldViewModel() } }
                class TestedViewModel : ViewModel()
                interface ProfileContract { interface Model }
                class ProfileViewModel : ViewModel(), ProfileContract.Model
                class ListViewModel : ViewModel()
                annotation class ViewModelKey(val value: kotlin.reflect.KClass<*>)
                @Module abstract class VmModule {
                    @Binds @IntoMap @ViewModelKey(OldViewModel::class) abstract fun old(vm: OldViewModel): ViewModel
                }
                class HomeFragment : androidx.fragment.app.Fragment() { private val vm: HomeViewModel by viewModels() }
                class DetailActivity : androidx.activity.ComponentActivity() {
                    fun vm() = ViewModelProvider(this)[DetailViewModel::class.java]
                }
                fun ProfileScreen(model: ProfileContract.Model = viewModel()) {}
                class ListFragment : BaseListFragment<ListViewModel>()
                abstract class BaseListFragment<VM : ViewModel>"""),
            "app/src/test/kotlin/com/x/TestedViewModelTest.kt" to """
                package com.x
                class TestedViewModelTest { val vm = TestedViewModel() }""")
        assertEquals(listOf(
            "viewmodel-unused OldViewModel is never got by a screen, fragment or activity, nor named by app code outside its own class and its DI " +
                "registrations: remove it and its registrations",
            "viewmodel-unused TestedViewModel is never got by a screen, fragment or activity, nor named by app code outside its own class and its DI " +
                "registrations (only tests use it): remove it and its registrations",
        ), p.messages("viewmodel-unused").sorted())
    }
}
