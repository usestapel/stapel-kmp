package stapel.listings.seller.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.i18n.I18nBundle
import stapel.image.edit.ImageEditRenderer
import stapel.listings.seller.di.listingsSellerModule
import stapel.listings.model.ListingStatus
import stapel.listings.seller.SellerConfig
import stapel.listings.seller.SellerListings
import stapel.listings.ui.ListingRoute
import stapel.listings.seller.ui.generated.StapelBuildInfo
import stapel.listings.seller.ui.ComposeListingPage
import stapel.listings.seller.ui.ComposeSlots
import stapel.listings.seller.ui.DefaultListingsSellerScreens
import stapel.listings.seller.ui.LocalListingsImageEditRenderer
import stapel.listings.seller.ui.LocalListingsSellerScreens
import stapel.listings.seller.ui.MyListingsPage
import stapel.listings.seller.ui.SellerPresenterFactory
import stapel.listings.seller.ui.ListingsSellerScreens
import stapel.listings.seller.ui.SellerUiBundle
import stapel.listings.seller.ui.listingsSellerNavContribution
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope

/**
 * The seller's side of the listings, for an app people sell in:
 * `stapelApp { bricks(ListingsBrick(…), ListingsSellerBrick(…)) }`. The form a listing is written in and the
 * seller's own listings, over the listings library `ListingsBrick` installs: an app without that brick does not start
 * these pages. Both need a session.
 *
 * Photos are drawn by what `ListingsBrick(images)` was given.
 *
 * @param signIn opens the app's sign-in, in the scope of the page; null offers none.
 * @param config the app's switches.
 * @param slots the app's parts of the form (category picker, place, contacts), in the scope of the page.
 * @param onPublished where to go once a listing is published; null puts the listing's page in the form's place.
 * @param screens the screen table (replace single screens by delegation to [DefaultListingsSellerScreens]).
 */
public class ListingsSellerBrick(
    private val signIn: (ScreenScope.() -> Unit)? = null,
    private val config: SellerConfig = SellerConfig(),
    private val slots: @Composable ScreenScope.() -> ComposeSlots = { ComposeSlots() },
    private val onPublished: (ScreenScope.(id: Int, status: ListingStatus) -> Unit)? = null,
    private val screens: ListingsSellerScreens = DefaultListingsSellerScreens,
) : StapelBrick {
    /** `listings-seller`: a part of the `listings` library with a descriptor of its own. */
    override val key: String = "listings-seller"

    /** [SellerUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(SellerUiBundle)

    /** `listingsSellerModule()` with the app's switches. */
    override fun modules(): List<Module> = listOf(listingsSellerModule(config))

    /** The seller's two destinations over the app's [SellerListings]. */
    override fun navigation(context: BrickContext): NavContribution {
        fun seller(): SellerListings = context.koin.get()
        return listingsSellerNavContribution(
            version = StapelBuildInfo.VERSION,
            compose = { route ->
                // Editing a photo needs the app's renderer; without one the form offers no editing.
                val renderer = remember(context) { context.koin.getOrNull<ImageEditRenderer>() }
                val published = onPublished
                CompositionLocalProvider(LocalListingsImageEditRenderer provides renderer, LocalListingsSellerScreens provides screens) {
                    ComposeListingPage(
                        remember(context) { seller() }, route, slots(),
                        onPublished = { id, status -> if (published != null) published(id, status) else navigator.replace(ListingRoute.of(id)) },
                        onSignInRequired = signIn?.let { open -> { open(this) } },
                    )
                }
            },
            mine = {
                CompositionLocalProvider(LocalListingsSellerScreens provides screens) {
                    MyListingsPage(remember(context) { seller() }, onSignInRequired = signIn?.let { open -> { open(this) } })
                }
            },
        )
    }

    /** [SellerPresenterFactory] over the app's [SellerListings], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory = SellerPresenterFactory(context.koin.get<SellerListings>(), next)
}
