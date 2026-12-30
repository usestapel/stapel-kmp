package stapel.search.ui

import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.navigation.resolveNav
import stapel.runtime.PlatformContext
import stapel.search.StapelSearch
import stapel.search.model.SearchArea
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.ui.di.SearchBrick
import stapel.search.ui.internal.Echoes
import stapel.search.ui.internal.currencySign
import stapel.search.ui.internal.groupedAmount
import stapel.search.ui.internal.groupedNumber
import stapel.search.ui.internal.plainNumber
import stapel.session.RefreshOutcome
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `SearchBrick()` is the whole search wiring of an app. */
class SearchBrickTest {
    @Test
    fun theDescriptorAloneWiresTheDomainNavigationAndStrings() {
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(SearchBrick())
            overrides(module {
                single<TokenVault> { InMemoryTokenVault() }
                single<ApiTransport> { FakeApiTransport() }
                single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("test") } }
            })
            global(false)
        }
        app.use {
            assertNotNull(it.koin.getOrNull<StapelSearch>())
            assertEquals(listOf(SEARCH_UI_ARTIFACT), it.contributions.map { c -> c.manifest.artifact })
            assertTrue(it.strings.t(SearchStrings.Title) != SearchStrings.Title.key, "the bundle is registered")
        }
    }

    @Test
    fun theAddressCarriesTheWholeSearch() {
        val query = SearchQuery(
            text = "garden & lamp", category = "3/7", filters = mapOf("size" to listOf("s", "m")),
            ranges = mapOf("price" to SearchRange("10", null)), area = SearchArea.Around(1.5, 2.0, 5.0), sort = "newest",
        )
        val nav = resolveNav(listOf(searchNavContribution("0") {}.manifest))
        val address = assertNotNull(nav.addressOf(SearchRoute.of(query)))
        assertEquals(listOf("s", "m"), address.query["f.size"])
        assertEquals(listOf("10.."), address.query["r.price"])
        assertEquals(query, SearchRoute.of(query).query)
        assertEquals(SearchQuery(), SearchRoute().query)
    }

    @Test
    fun aValueWrittenHereIsToldFromOneSetElsewhere() {
        val echoes = Echoes<String>()
        listOf("a", "b", "c").forEach(echoes::sent)
        assertTrue(echoes.returned("b"), "a never came back on its own")
        assertTrue(echoes.returned("c"))
        assertFalse(echoes.returned("c"), "the second time it is somebody else's")
        echoes.sent("d")
        assertFalse(echoes.returned("x"))
        assertFalse(echoes.returned("d"), "what was on its way before a foreign value is void")
    }

    @Test
    fun numbersAreWrittenForReading() {
        assertEquals("12\u202F500.50", groupedAmount("12500.50", "."))
        assertEquals("1\u202F234\u202F567", groupedAmount("1234567.00", "."))
        assertEquals("1\u202F500,50", groupedAmount("1500.50", ","))
        assertEquals("28,5", groupedNumber("28.5", false, ","))
        assertEquals("999", groupedAmount("999", "."))
        assertEquals("on request", groupedAmount("on request", "."))
        assertEquals(listOf("₽", "$", "€", "₸", "Br", "XYZ"), listOf("RUB", "usd", "EUR", "KZT", "BYN", "XYZ").map(::currencySign))
        assertEquals(listOf("2015", "2\u202F015", "10\u202F000"), listOf(groupedNumber("2015", false, "."), groupedNumber("2015", true, "."), groupedNumber("10000", false, ".")))
        assertEquals(listOf("2", "2.3"), listOf(1.99, 2.34).map(::plainNumber))
    }

    @Test
    fun onlyAnAddressIsDrawnByDefault() {
        assertNotNull(SearchImages.Addresses.image("https://example.org/a.webp"))
        assertNotNull(SearchImages.Addresses.image("/media/a.webp"))
        assertNull(SearchImages.Addresses.image("listing/a"), "an opaque reference is the host's to resolve")
    }
}
