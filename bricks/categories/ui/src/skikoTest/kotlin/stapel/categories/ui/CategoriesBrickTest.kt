package stapel.categories.ui

import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.categories.StapelCategories
import stapel.categories.ui.di.CategoriesBrick
import stapel.runtime.PlatformContext
import stapel.session.RefreshOutcome
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `CategoriesBrick()` is the whole catalogue wiring of an app. */
class CategoriesBrickTest {
    @Test
    fun theDescriptorAloneWiresTheDomainNavigationAndStrings() {
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(CategoriesBrick())
            overrides(module {
                single<TokenVault> { InMemoryTokenVault() }
                single<ApiTransport> { FakeApiTransport() }
                single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("test") } }
            })
            global(false)
        }
        app.use {
            assertNotNull(it.koin.getOrNull<StapelCategories>())
            assertEquals(listOf(CATEGORIES_UI_ARTIFACT), it.contributions.map { c -> c.manifest.artifact })
            assertTrue(it.strings.t(CategoriesStrings.CatalogTitle) != CategoriesStrings.CatalogTitle.key, "the bundle is registered")
        }
    }

    @Test
    fun theAddressCarriesTheSlug() {
        val nav = stapel.navigation.resolveNav(listOf(categoriesNavContribution("0", {}, {}).manifest))
        assertEquals(mapOf("slug" to "garden-tools"), nav.addressOf(CategoryRoute("garden-tools"))?.path)
    }

    @Test
    fun onlyAnAddressIsDrawnByDefault() {
        assertNotNull(CategoryImages.Addresses.image("https://example.org/a.webp"))
        assertNotNull(CategoryImages.Addresses.image("/media/a.webp"))
        assertNull(CategoryImages.Addresses.image("catalog/electronics"), "an opaque reference is the host's to resolve")
    }
}
