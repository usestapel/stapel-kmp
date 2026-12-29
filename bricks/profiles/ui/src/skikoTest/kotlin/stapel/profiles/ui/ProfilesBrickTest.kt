package stapel.profiles.ui

import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.cache.session.CacheSessionBinding
import stapel.cdn.di.cdnModule
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.compose.navContribution
import stapel.navigation.resolveNav
import stapel.network.SessionMode
import stapel.profiles.StapelProfiles
import stapel.profiles.avatar.AvatarUploader
import stapel.profiles.avatar.MediaAvatarUploader
import stapel.profiles.di.AvatarUpload
import stapel.profiles.model.Language
import stapel.profiles.presentation.LanguageCatalogueState
import stapel.profiles.ui.di.ProfilesBrick
import stapel.runtime.PlatformContext
import stapel.session.SessionConfig
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@kotlinx.serialization.Serializable
private data object Security : Route

/** `ProfilesBrick()` is the whole profiles wiring of an app. */
class ProfilesBrickTest {
    private fun app(brick: ProfilesBrick = ProfilesBrick(), media: Boolean = true) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        session(SessionConfig(mode = SessionMode.BearerTokens))
        bricks(brick)
        if (media) modules(cdnModule())
        overrides(module {
            single<TokenVault> { InMemoryTokenVault() }
            single<ApiTransport> { FakeApiTransport() }
            // The sign-in owner (the auth brick) binds the refresher in an app; profiles needs a session, not its own.
            single<stapel.session.TokenRefresher> { stapel.session.TokenRefresher { stapel.session.RefreshOutcome.Transient("test") } }
        })
        global(false)
    }

    @Test
    fun theDescriptorAloneWiresTheDomainNavigationStringsAndErrorTexts() {
        app().use { app ->
            assertNotNull(app.koin.getOrNull<StapelProfiles>())
            assertIs<MediaAvatarUploader>(app.koin.get<AvatarUploader>())
            assertIs<ProfileThemePreferenceStore>(app.koin.get<stapel.ui.ThemePreferenceStore>(), "the app's theme is the profile's")
            assertNotNull(app.koin.getOrNull<CacheSessionBinding>(), "exactly one cache-session binding (the builder's)")
            assertEquals(listOf(PROFILES_UI_ARTIFACT), app.contributions.map { it.manifest.artifact })
            assertEquals(
                listOf("profiles.settings", "profiles.language", "profiles.notifications", "profiles.contacts", "profiles.connections", "profiles.public"),
                app.contributions.single().manifest.destinations.map { it.id.value },
            )
            assertTrue(app.strings.t(ProfilesStrings.NavSettings) != ProfilesStrings.NavSettings.key, "the profiles bundle is registered")
            val crop = stapel.image.editor.ImageEditorStrings.Crop
            assertTrue(app.strings.t(crop) != crop.key, "the picture editor's bundle is registered")
            assertTrue(app.contributions.single().manifest.destinations.single { it.id == ProfilesNavIds.Public }.pageSlots.contains(ProfilesNavIds.PageActions))
        }
        app(ProfilesBrick(avatarUpload = AvatarUpload.Off)).use { app ->
            assertSame(AvatarUploader.None, app.koin.get<AvatarUploader>())
            assertTrue(!app.koin.get<StapelProfiles>().canUploadAvatar)
        }
        app(media = false).use { app ->
            assertSame(AvatarUploader.None, app.koin.get<AvatarUploader>(), "no media library installed: no upload offered")
        }
    }

    @Test
    fun anotherLibrarysDestinationUnderSettingsBecomesASection() {
        // What auth.security does: it names profiles.settings as its parent by id.
        val security = navContribution("io.github.usestapel:other", "0") {
            destination<Security>(
                id = "auth.security", path = "security", labelKey = "auth.nav.security", icon = NavIcons.ShieldCheck,
                codec = PathCodec.constant(Security), placement = Placement.Submenu(ProfilesNavIds.Settings), order = 10, content = {},
            )
        }
        app().use { app ->
            val nav = resolveNav((app.contributions + security).map { it.manifest })
            val sections = nav.byId.getValue(ProfilesNavIds.Settings).settingsSections().map { it.id.value }
            assertEquals(listOf("auth.security", "profiles.language", "profiles.notifications", "profiles.contacts"), sections)
            // Without its parent the security section is dropped with a reason, never silently.
            val alone = resolveNav(listOf(security.manifest))
            assertTrue(DestinationId("auth.security") !in alone.byId)
        }
    }

    @Test
    fun aSingleLanguageAppListsNoLanguageSectionAndOffersOnlyShippedLanguages() {
        app().use { app ->
            val sections = resolveNav(app.contributions.map { it.manifest }).byId.getValue(ProfilesNavIds.Settings).settingsSections()
            assertEquals(listOf("profiles.language", "profiles.notifications", "profiles.contacts"), sections.map { it.id.value })
            assertEquals(listOf("profiles.notifications", "profiles.contacts"), sections.forLocales(listOf("ru")).map { it.id.value }, "one locale: no language choice")
            assertEquals(sections, sections.forLocales(listOf("en", "ru")))
            assertEquals(sections, sections.forLocales(emptyList()))
        }
        val catalogue = LanguageCatalogueState(listOf(Language("en", "English", null), Language("ru", "Русский", null), Language("de", "Deutsch", null)), loading = false)
        assertEquals(listOf("en", "ru"), catalogue.shipped(listOf("en", "ru-RU")).languages.map { it.code })
        assertEquals(listOf("en", "ru", "de"), catalogue.shipped(emptyList()).languages.map { it.code })
    }
}
