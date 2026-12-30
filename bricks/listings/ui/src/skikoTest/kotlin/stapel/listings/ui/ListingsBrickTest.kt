package stapel.listings.ui

import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.listings.favourite.Favourites
import stapel.listings.StapelListings
import stapel.listings.api.error.ListingsErrorCatalog
import stapel.listings.model.ListingPrice
import stapel.listings.ui.di.ListingsBrick
import stapel.listings.ui.internal.groupedAmount
import stapel.listings.ui.internal.money
import stapel.navigation.Surface
import stapel.navigation.resolveNav
import stapel.result.ErrorCode
import stapel.result.text.LocaleTag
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

/** `ListingsBrick()` is the whole listings wiring of an app. */
class ListingsBrickTest {
    @Test
    fun theDescriptorAloneWiresTheDomainNavigationAndStrings() {
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(ListingsBrick())
            overrides(module {
                single<TokenVault> { InMemoryTokenVault() }
                single<ApiTransport> { FakeApiTransport() }
                single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("test") } }
            })
            global(false)
        }
        app.use {
            assertNotNull(it.koin.getOrNull<StapelListings>())
            assertEquals(listOf(LISTINGS_UI_ARTIFACT), it.contributions.map { c -> c.manifest.artifact })
            assertTrue(it.strings.t(ListingsStrings.Favourites) != ListingsStrings.Favourites.key, "the bundle is registered")
        }
    }

    @Test
    fun aListingIsPublicAndTheFavouritesAreNot() {
        val nav = resolveNav(listOf(listingsNavContribution("0", {}, {}).manifest))
        val detail = nav.byId.getValue(ListingsNavIds.Detail)
        assertEquals(false to Surface.Public, detail.requiresAuth to detail.surface)
        val favourites = nav.byId.getValue(ListingsNavIds.Favourites)
        assertEquals(true to Surface.Member, favourites.requiresAuth to favourites.surface)
        assertEquals("7", assertNotNull(nav.addressOf(ListingRoute.of(7))).path["id"])
    }

    @Test
    fun moneyIsWrittenForReading() {
        assertEquals("12\u202F500.50", groupedAmount("12500.50", "."))
        assertEquals("-1\u202F234\u202F567", groupedAmount("-1234567", "."))
        assertEquals("999", groupedAmount("999", "."))
        assertEquals("on request", groupedAmount("on request", "."))
        assertEquals("12\u202F500\u00A0€", money(ListingPrice("12500.00", "EUR"), "."))
        assertEquals("0.99\u00A0XYZ", money(ListingPrice("0.99", "XYZ"), "."))
        assertEquals("12\u202F500,50\u00A0₽", money(ListingPrice("12500.50", "RUB"), ","))
        assertEquals("5", money(ListingPrice("5"), "."))
    }

    @Test
    fun onlyAnAddressIsDrawnByDefault() {
        assertNotNull(ListingsImages.Addresses.image("https://example.org/a.webp"))
        assertNotNull(ListingsImages.Addresses.image("/media/a.webp"))
        assertNull(ListingsImages.Addresses.image("listing/a"), "an opaque reference is the host's to resolve")
    }

    @Test
    fun aChangeOfAccountIsSaidInBothLanguages() {
        val texts = listOf("en", "ru").map { locale -> listingsErrorCatalogs().firstNotNullOfOrNull { it.template(ErrorCode(Favourites.ACCOUNT_CHANGED), LocaleTag(locale)) } }
        assertEquals(2, texts.filterNotNull().toSet().size, "$texts")
    }

    @Test
    fun aPressBeforeTheSessionIsKnownHasATextOfItsOwnInBothLanguages() {
        fun texts(code: String) = listOf("en", "ru").map { locale -> listingsErrorCatalogs().firstNotNullOfOrNull { it.template(ErrorCode(code), LocaleTag(locale)) } }
        val undetermined = texts(Favourites.SESSION_UNDETERMINED)
        assertEquals(2, undetermined.filterNotNull().toSet().size, "$undetermined")
        assertTrue(undetermined.none { it in texts(Favourites.ACCOUNT_CHANGED) }, "it does not say that the account changed")
    }

    @Test
    fun everyRussianErrorTextTranslatesACodeOfTheContract() {
        for (code in ListingsErrorTextsRu.codes) {
            val spec = assertNotNull(ListingsErrorCatalog.spec(ErrorCode(code)), code)
            val text = assertNotNull(ListingsErrorTextsRu.template(ErrorCode(code), LocaleTag("ru")))
            val params = Regex("\\{([\\w.]+)\\}").findAll(text).map { it.groupValues[1] }.toSet()
            assertTrue(spec.params.containsAll(params), "$code: $params")
            assertNull(ListingsErrorTextsRu.template(ErrorCode(code), LocaleTag("en")))
        }
    }
}
