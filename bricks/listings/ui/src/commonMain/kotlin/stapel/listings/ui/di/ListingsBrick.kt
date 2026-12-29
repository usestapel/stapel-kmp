package stapel.listings.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.i18n.I18nBundle
import stapel.image.edit.ImageEditRenderer
import stapel.listings.StapelListings
import stapel.listings.di.listingsModule
import stapel.listings.model.ListingStatus
import stapel.listings.seller.SellerConfig
import stapel.listings.ui.ComposeListingPage
import stapel.listings.ui.ComposeSlots
import stapel.listings.ui.DefaultListingsScreens
import stapel.listings.ui.FavouritesPage
import stapel.listings.ui.ListingPage
import stapel.listings.ui.ListingRoute
import stapel.listings.ui.ListingSlots
import stapel.listings.ui.ListingsImages
import stapel.listings.ui.ListingsPresenterFactory
import stapel.listings.ui.ListingsScreens
import stapel.listings.ui.ListingsUiBundle
import stapel.listings.ui.LocalListingsImageEditRenderer
import stapel.listings.ui.MyListingsPage
import stapel.listings.ui.generated.StapelBuildInfo
import stapel.listings.ui.internal.BrickSeams
import stapel.listings.ui.internal.BrickSeamsFactory
import stapel.listings.ui.listingsErrorCatalogs
import stapel.listings.ui.listingsNavContribution
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.result.text.ErrorCatalog
import stapel.runtime.TimeZoneProvider
import stapel.ui.PaneMeasure

/**
 * The listings brick, for `stapelApp { bricks(ListingsBrick(signIn = { navigator.navigate(MySignIn) })) }`: a
 * listing's page and the favourites over the app's [StapelListings]. A listing is public; the favourites, and
 * the client's operations of a seller, need a session.
 *
 * What it is given holds for the whole app: a `ListingCardView` on any page draws its photo by [images] and its date
 * in the device's time zone.
 *
 * @param signIn opens the app's sign-in, in the scope of the page; null leaves a heart pressed by nobody without an answer.
 * @param slots what the app puts on a listing's page, in the scope of the page.
 * @param images what the deployment's photo references mean.
 * @param screens the screen table (replace single screens by delegation to [DefaultListingsScreens]).
 * @param favouritesMeasure how wide the favourites may grow; [PaneMeasure.Full] for an app whose pages take the whole window.
 * @param seller the switches of the seller's side (the form a listing is written in, the seller's own listings);
 *   null for an app nobody sells in: neither destination is registered.
 * @param composeSlots the app's parts of the form (category picker, place, contacts), in the scope of the page.
 * @param onPublished where to go once a listing is published; null puts the listing's page in the form's place.
 * @param listingMeasure how wide a listing's page may grow; [PaneMeasure.Full] likewise.
 */
public class ListingsBrick(
    private val signIn: (ScreenScope.() -> Unit)? = null,
    private val slots: @Composable ScreenScope.() -> ListingSlots = { ListingSlots() },
    private val images: ListingsImages = ListingsImages.Addresses,
    private val screens: ListingsScreens = DefaultListingsScreens,
    private val favouritesMeasure: PaneMeasure = PaneMeasure.Wide,
    private val seller: SellerConfig? = SellerConfig(),
    private val composeSlots: @Composable ScreenScope.() -> ComposeSlots = { ComposeSlots() },
    private val onPublished: (ScreenScope.(id: Int, status: ListingStatus) -> Unit)? = null,
    private val listingMeasure: PaneMeasure = PaneMeasure.Wide,
) : StapelBrick {
    /** `listings`, the backend library key. */
    override val key: String = "listings"

    /** [ListingsUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(ListingsUiBundle)

    /** The contract's English texts and the Russian ones ([listingsErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = listingsErrorCatalogs()

    /** `listingsModule()` with the seller's switches. */
    override fun modules(): List<Module> = listOf(listingsModule(seller ?: SellerConfig()))

    /** The destinations over the app's [StapelListings]: a listing and the favourites, and the seller's two unless switched off. */
    override fun navigation(context: BrickContext): NavContribution {
        fun listings(): StapelListings = context.koin.get()
        return listingsNavContribution(
            version = StapelBuildInfo.VERSION,
            detail = { route -> ListingPage(remember(context) { listings() }, route, slots(), onSignInRequired = { signIn?.invoke(this) }) },
            favourites = { FavouritesPage(remember(context) { listings() }, signIn?.let { open -> { open(this) } }) },
            compose = seller?.let {
                { route ->
                    // Editing a photo needs the app's renderer; without one the form offers no editing.
                    val renderer = remember(context) { context.koin.getOrNull<ImageEditRenderer>() }
                    val published = onPublished
                    CompositionLocalProvider(LocalListingsImageEditRenderer provides renderer) {
                        ComposeListingPage(
                            remember(context) { listings() }, route, composeSlots(),
                            onPublished = { id, status -> if (published != null) published(id, status) else navigator.replace(ListingRoute.of(id)) },
                            onSignInRequired = signIn?.let { open -> { open(this) } },
                        )
                    }
                }
            },
            mine = seller?.let { { MyListingsPage(remember(context) { listings() }, onSignInRequired = signIn?.let { open -> { open(this) } }) } },
        )
    }

    /** [ListingsPresenterFactory] over the app's [StapelListings] with what this brick was given, chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory = BrickSeamsFactory(
        BrickSeams(images, screens, favouritesMeasure, listingMeasure) { context.koin.get<TimeZoneProvider>() },
        ListingsPresenterFactory(context.koin.get<StapelListings>(), next),
    )
}
