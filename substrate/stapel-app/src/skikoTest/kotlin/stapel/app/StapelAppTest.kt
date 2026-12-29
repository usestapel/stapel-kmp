package stapel.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import org.koin.core.error.DefinitionOverrideException
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.app.di.BrickSession
import stapel.app.di.StapelAppContent
import stapel.app.di.APP_LOG_TAG
import stapel.app.di.NavigatingBrick
import stapel.app.di.StapelBrick
import stapel.app.di.stapelApp
import stapel.cache.session.CacheSessionBinding
import stapel.i18n.I18nBundle
import stapel.navigation.DeepLinkConfig
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Presentation
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.navContribution
import stapel.navigation.StapelNavigator
import stapel.result.text.LocaleTag
import stapel.runtime.LocaleProvider
import stapel.runtime.PlatformContext
import stapel.session.TokenRefresher
import stapel.session.vault.TokenVault
import stapel.session.vault.InMemoryTokenVault
import stapel.shell.ShellTags
import stapel.shell.Slots
import stapel.shell.WideLayout
import stapel.testing.RecordingLogger
import stapel.testing.testEnvironment
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImages
import stapel.ui.StapelText
import stapel.ui.orElse
import stapel.ui.layoutDirectionOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Serializable
private data object HomeRoute : Route

@Serializable
private data object LoginRoute : Route

@Serializable
private data object PowerRoute : Route

@Serializable
private data class ParcelRoute(val id: String) : Route

@Serializable
private data object OfferRoute : Route

/** A minimal brick: a refresher for the session, a home and a sign-in screen, one top-bar embed, a bundle. */
private class DemoBrick(
    private val extra: List<Module> = emptyList(),
    private val owns: Boolean = true,
    override val key: String = "demo",
    private val refresher: Boolean = true,
) : NavigatingBrick {
    val auth = MutableStateFlow(NavAuthState.Anonymous)
    var restored = 0
    var attached: StapelNavigator? = null
    var seenImages: StapelImages? = null

    override val strings: List<I18nBundle> = listOf(I18nBundle("demo", mapOf("en" to { mapOf("demo.home" to "Demo home") })))

    override fun modules(): List<Module> =
        listOfNotNull(module { single<TokenRefresher> { TokenRefresher { error("no refresh here") } } }.takeIf { refresher }) + extra

    override fun navigation(context: BrickContext): NavContribution = navContribution("test:demo-$key", "0") {
        destination<HomeRoute>(
            id = "$key.home", path = "/home", labelKey = "demo.home", icon = NavIcons.Home,
            codec = PathCodec.constant(HomeRoute), requiresAuth = true, order = 0,
        ) { StapelText("home", Modifier.testTag("demo.home")) }
        destination<LoginRoute>(
            id = "$key.login", path = "/login", labelKey = "demo.login", icon = NavIcons.Login,
            codec = PathCodec.constant(LoginRoute), requiresAuth = false, menuVisibleDefault = false, order = 1,
        ) {
            seenImages = LocalStapelImages.current
            StapelText("login", Modifier.testTag("demo.login"))
        }
        embed(id = "$key.badge", slot = Slots.TopbarEnd, order = 5) { }
    }

    override fun attach(context: BrickContext, navigator: StapelNavigator) {
        attached = navigator
    }

    override fun session(context: BrickContext): BrickSession? = if (!owns) null else object : BrickSession {
        override val signIn = DestinationId("$key.login")
        override fun authState(): StateFlow<NavAuthState> = auth
        override suspend fun restore() {
            restored++
        }
    }
}

private val memoryVault = module { single<TokenVault> { InMemoryTokenVault() } }

@OptIn(ExperimentalTestApi::class)
class StapelAppTest {
    private fun app(vararg bricks: StapelBrick, logger: RecordingLogger = RecordingLogger(), extra: List<Module> = emptyList()) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        logger(logger)
        bricks(*bricks)
        modules(*extra.toTypedArray())
        overrides(memoryVault)
        global(false)
    }

    @Test
    fun theWideLayoutOfTheBuilderReachesTheShell() = runComposeUiTest {
        val brick = DemoBrick()
        brick.auth.value = NavAuthState.Member
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            logger(RecordingLogger())
            bricks(brick)
            navigation(wideLayout = WideLayout.FullScreen)
            overrides(memoryVault)
            global(false)
        }
        try {
            // A tablet's width: the default layout would have the rail here.
            setContent { Box(Modifier.requiredSize(900.dp, 700.dp)) { StapelAppContent(app) } }
            awaitUntil(10_000) { onAllNodes(hasTestTag("demo.home")).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodes(hasTestTag(ShellTags.Rail)).fetchSemanticsNodes().size)
            assertEquals(1, onAllNodes(hasTestTag(ShellTags.BottomBar)).fetchSemanticsNodes().size)
        } finally {
            app.close()
        }
    }

    @Test
    fun theBuilderWiresTheSubstrateTheBricksAndOneCacheSessionBinding() {
        app(DemoBrick()).use { app ->
            assertNotNull(app.koin.getOrNull<CacheSessionBinding>(), "the builder binds the cache to the session")
            assertEquals(listOf("demo.badge"), app.slots.filled[Slots.TopbarEnd]?.map { it.value })
            assertEquals(DestinationId("demo.login"), app.policy.signIn)
            assertEquals("Demo home", app.strings.t("demo.home"))
            // The shell's own words come with the app: never a raw key on the detail placeholder or the wait screen.
            for (key in listOf("shell.detail.empty", "shell.waiting", "shell.nav.more", "shell.nav.back")) {
                assertTrue(app.strings.t(key) != key, "$key has a text")
            }
            assertEquals(listOf("test:demo-demo"), app.contributions.map { it.manifest.artifact })
        }
    }

    @Test
    fun aBrickThatBindsTheCacheToTheSessionItselfIsRefused() {
        val duplicate = module {
            single(createdAtStart = true) { CacheSessionBinding(get(), get(), get(stapel.di.StapelQualifiers.AppScope)) }
        }
        assertFailsWith<DefinitionOverrideException> { app(DemoBrick(extra = listOf(duplicate))) }
    }

    @Test
    fun anEnvironmentIsRequiredAndOnlyOneBrickOwnsSignIn() {
        assertFailsWith<IllegalStateException> { stapelApp(PlatformContext()) { global(false) } }
        val e = assertFailsWith<IllegalArgumentException> { app(DemoBrick(), DemoBrick(key = "other", refresher = false)) }
        assertTrue("more than one brick owns sign-in" in e.message.orEmpty(), e.message)
    }

    @Test
    fun anInAppLocaleSwitchesTheAppStringsAndTheirDirectionAtOnce() = runComposeUiTest {
        app(DemoBrick()).use { app ->
            val locales = app.koin.get<LocaleProvider>()
            val device = locales.locale.value.value
            assertEquals(normalized(device), app.strings.locale.value, "the strings start in the effective locale")
            locales.setAppLocale(LocaleTag("ar"))
            awaitUntil(5_000) { app.strings.locale.value == "ar" }
            assertEquals(LayoutDirection.Rtl, layoutDirectionOf(app.strings.locale.value))
            locales.setAppLocale(null)
            awaitUntil(5_000) { app.strings.locale.value == normalized(device) }
        }
    }

    private fun normalized(tag: String): String = stapel.i18n.StapelStrings { initialLocale = tag }.locale.value

    @Test
    fun anAppThatShipsOneLanguageStaysOnIt() = runComposeUiTest {
        val env = testEnvironment().let {
            stapel.config.StapelEnvironment(it.name, it.posture, defaultEndpoint = it.defaultEndpoint, client = it.client, supportedLocales = listOf("ru"))
        }
        // Every switch the strings make goes through the loader, with the locale it resolved to.
        val loaded = MutableStateFlow(emptyList<String>())
        stapelApp(PlatformContext()) {
            environment(env)
            bricks(DemoBrick())
            overrides(memoryVault)
            strings { loader = stapel.i18n.LocaleLoader { tag -> loaded.update { it + tag }; emptyMap() } }
            global(false)
        }.use { app ->
            assertEquals("ru", app.strings.locale.value, "whatever the device's locale, the app's one language")
            awaitUntil(5_000) { loaded.value.size == 1 }
            app.koin.get<LocaleProvider>().setAppLocale(LocaleTag("ar"))
            awaitUntil(5_000) { loaded.value.size == 2 }
            assertEquals(listOf("ru", "ru"), loaded.value, "the device's and an in-app locale outside the set both resolve to it")
            assertEquals("ru", app.strings.locale.value)
        }
    }

    @Test
    fun anAppDestinationCarriesAnIconTheAppRegistered() = runComposeUiTest {
        val bolt = stapel.navigation.NavIcon("bolt")
        val asked = MutableStateFlow(emptySet<String>())
        val appIcons = stapel.ui.StapelIconSet { id ->
            if (id == bolt.key) {
                asked.update { it + id }
                stapel.ui.StapelIcons.resolve(stapel.ui.StapelIconIds.Plus.id)
            } else {
                null
            }
        }
        val power = { _: BrickContext ->
            navContribution("app:own", "0") {
                destination<PowerRoute>(
                    id = "app.power", path = "/power", labelKey = "app.power", icon = bolt,
                    codec = PathCodec.constant(PowerRoute), requiresAuth = false, order = 2,
                ) { StapelText("power", Modifier.testTag("app.power")) }
            }
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(DemoBrick(owns = false))
            screens(power)
            navigation(overrides = stapel.navigation.NavOverrides(icons = setOf(bolt)))
            theme { content -> stapel.ui.StapelTheme(skin = stapel.ui.skin.FoundationSkin, icons = appIcons.orElse(stapel.ui.StapelIcons), content = content) }
            overrides(memoryVault)
            global(false)
        }
        try {
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { bolt.key in asked.value }
            assertEquals(setOf("bolt"), asked.value, "the shell drew the app's destination with the app's glyph")
        } finally {
            app.close()
        }
    }

    @Test
    fun aPushTappedAtColdStartOpensUnderTheAppsOfferSheetAndALaterTapReplacesIt() = runComposeUiTest {
        val brick = DemoBrick()
        brick.auth.value = NavAuthState.Unresolved
        val own = { _: BrickContext ->
            navContribution("app:own", "0") {
                destination<ParcelRoute>(
                    id = "app.parcel", path = "parcels/:id", labelKey = "app.parcel", icon = NavIcons.Cart,
                    codec = PathCodec({ p, _ -> p["id"]?.let(::ParcelRoute) }, { RouteAddress(path = mapOf("id" to it.id)) }),
                    menuVisibleDefault = false, order = 2,
                ) { StapelText("parcel ${it.id}", Modifier.testTag("app.parcel.${it.id}")) }
                destination<OfferRoute>(
                    id = "app.offer", path = "offer", labelKey = "app.offer", icon = NavIcons.Apps, codec = PathCodec.constant(OfferRoute),
                    menuVisibleDefault = false, order = 3, presentation = Presentation.Sheet,
                ) { StapelText("turn on notifications?", Modifier.testTag("app.offer")) }
            }
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            logger(RecordingLogger())
            bricks(brick)
            screens(own)
            navigation(deepLinks = DeepLinkConfig(schemes = setOf("demo"), hosts = setOf("demo.example")))
            overrides(memoryVault)
            global(false)
        }
        fun shows(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            assertTrue(app.openUrl("demo://app/parcels/7"), "the tap that started the process, before any content")
            setContent { StapelAppContent(app) }
            waitForIdle()
            val navigator = assertNotNull(app.navigator.value)
            runOnIdle { navigator.navigate(OfferRoute) }
            brick.auth.value = NavAuthState.Member
            awaitUntil(10_000) { shows("app.offer") }
            assertEquals(listOf(HomeRoute, ParcelRoute("7"), OfferRoute), navigator.state.value.visible.map { it.route })
            runOnIdle { assertTrue(app.openUrl("demo://app/parcels/8")) }
            awaitUntil(10_000) { shows("app.parcel.8") && !shows("app.offer") }
            assertEquals(listOf(HomeRoute, ParcelRoute("8")), navigator.state.value.visible.map { it.route })
        } finally {
            app.close()
        }
    }

    @Test
    fun withoutASessionBrickNavigationIsSignedOut() {
        app(DemoBrick(owns = false)).use { app ->
            assertEquals(NavAuthState.Anonymous, app.navAuth.authState().value)
            assertEquals(null, app.policy.signIn)
        }
    }

    @Test
    fun theContentRestoresTheSessionLogsTheMarkersAndRoutesTheGuard() = runComposeUiTest {
        val logger = RecordingLogger()
        val brick = DemoBrick()
        val app = app(brick, logger = logger)
        try {
            app.openUrl("elsewhere://nowhere/login?token=secret")
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasTestTag("demo.login")).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, brick.restored)
            brick.auth.value = NavAuthState.Member
            awaitUntil(10_000) { onAllNodes(hasTestTag("demo.home")).fetchSemanticsNodes().isNotEmpty() }
            val messages = logger.records.filter { it.tag == APP_LOG_TAG }.map { it.message }
            assertTrue("stapel.app.ready" in messages, "$messages")
            assertTrue("stapel.nav demo.login" in messages && "stapel.nav demo.home" in messages, "$messages")
            assertNotNull(app.navigator.value)
            assertTrue(brick.attached === app.navigator.value, "the brick was not handed the navigator")
            // A link received before the navigator exists is queued, then handed to it (and refused: no deep-link config).
            assertTrue("stapel.link queued" in messages, "$messages")
            assertTrue("stapel.link refused" in messages, "$messages")
            assertTrue(messages.none { "secret" in it || "elsewhere" in it }, "a link's address is never logged: $messages")
        } finally {
            app.close()
        }
    }

    private class PageRecorder : stapel.runtime.Analytics {
        val pages = mutableListOf<String>()
        override fun track(event: String, props: Map<String, String>) {}
        override fun page(name: String, props: Map<String, String>) {
            pages += name
        }
        override fun identify(userHash: String?) {}
    }

    @Test
    fun aBoundAnalyticsRecordsAPageOnEveryTopDestinationChange() = runComposeUiTest {
        val recorder = PageRecorder()
        val brick = DemoBrick()
        val app = app(brick, extra = listOf(module { single<stapel.runtime.Analytics> { recorder } }))
        try {
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasTestTag("demo.login")).fetchSemanticsNodes().isNotEmpty() }
            brick.auth.value = NavAuthState.Member
            awaitUntil(10_000) { recorder.pages.contains("demo.home") }
            assertEquals(listOf("demo.login", "demo.home"), recorder.pages)
        } finally {
            app.close()
        }
    }

    @Test
    fun publicStartReachesTheNavigationPolicyAndIsOffByDefault() {
        app(DemoBrick()).use { assertFalse(it.policy.publicStart) }
        stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(DemoBrick())
            navigation(publicStart = true)
            overrides(memoryVault)
            global(false)
        }.use { assertTrue(it.policy.publicStart) }
    }

    @Test
    fun aBoundImageLoaderSeamReachesTheAppsScreens() = runComposeUiTest {
        val images = object : StapelImages {
            @Composable
            override fun painter(source: String): Painter? = null
        }
        val brick = DemoBrick()
        val app = app(brick, extra = listOf(module { single<StapelImages> { images } }))
        setContent { StapelAppContent(app) }
        awaitUntil { brick.seenImages != null }
        assertSame(images, brick.seenImages)
        app.close()
    }
}
