package stapel.listings.seller.ui

import org.koin.dsl.module
import stapel.app.di.StapelBrick
import stapel.app.di.stapelApp
import stapel.listings.seller.SellerConfig
import stapel.listings.seller.SellerListings
import stapel.listings.ui.di.ListingsBrick
import stapel.listings.seller.ui.di.ListingsSellerBrick
import stapel.navigation.Surface
import stapel.navigation.resolveNav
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

/** `ListingsSellerBrick()` next to `ListingsBrick()` is the whole wiring of an app people sell in. */
class ListingsSellerBrickTest {
    private fun app(vararg installed: StapelBrick) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(*installed)
        overrides(module {
            single<TokenVault> { InMemoryTokenVault() }
            single<ApiTransport> { FakeApiTransport() }
            single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("test") } }
        })
        global(false)
    }

    @Test
    fun theTwoDescriptorsWireBothSides() {
        app(ListingsBrick(), ListingsSellerBrick(config = SellerConfig(delete = false))).use {
            assertEquals(false, assertNotNull(it.koin.getOrNull<SellerListings>()).config.delete)
            val nav = resolveNav(it.contributions.map { c -> c.manifest })
            val mine = nav.byId.getValue(SellerNavIds.Mine)
            assertEquals(true to Surface.Member, mine.requiresAuth to mine.surface)
            assertEquals(listOf("7"), assertNotNull(nav.addressOf(ComposeListingRoute.of(7))).query["id"])
            assertTrue(it.strings.t(SellerStrings.NewTitle) != SellerStrings.NewTitle.key, "the bundle is registered")
        }
    }

    @Test
    fun anAppNobodySellsInHasNoneOfIt() {
        app(ListingsBrick()).use {
            assertNull(it.koin.getOrNull<SellerListings>())
            assertEquals(listOf("listings.detail", "listings.favorites"), it.contributions.flatMap { c -> c.manifest.destinations }.map { d -> d.id.value })
            assertEquals(SellerStrings.NewTitle.key, it.strings.t(SellerStrings.NewTitle))
        }
    }
}
