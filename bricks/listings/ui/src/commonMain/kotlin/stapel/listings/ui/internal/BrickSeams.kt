package stapel.listings.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import stapel.listings.ui.DefaultListingsScreens
import stapel.listings.ui.ListingsImages
import stapel.listings.ui.ListingsScreens
import stapel.listings.ui.LocalFavouritesMeasure
import stapel.listings.ui.LocalListingMeasure
import stapel.listings.ui.LocalListingsImages
import stapel.listings.ui.LocalListingsScreens
import stapel.listings.ui.LocalListingsTimeZone
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.runtime.TimeZoneProvider
import stapel.ui.PaneMeasure

/** What an app gave the listings brick, for everything this library draws in that app. */
internal class BrickSeams(
    val images: ListingsImages = ListingsImages.Addresses,
    val screens: ListingsScreens = DefaultListingsScreens,
    val favouritesMeasure: PaneMeasure = PaneMeasure.Wide,
    val listingMeasure: PaneMeasure = PaneMeasure.Wide,
    zones: () -> TimeZoneProvider? = { null },
) {
    val zones: TimeZoneProvider? by lazy(zones)
}

/**
 * Carries [seams] to any place of the app: the presenter factory is what a brick has in every composition of its app,
 * not only around its own pages.
 */
internal class BrickSeamsPresenter(val seams: BrickSeams, context: PresenterContext) : Presenter<Unit, Unit, Nothing>(Unit, context) {
    override suspend fun handle(intent: Unit) = Unit
}

/** Creates [BrickSeamsPresenter] over [seams]; other types go to [next]. */
internal class BrickSeamsFactory(private val seams: BrickSeams, private val next: PresenterFactory) : PresenterFactory {
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P =
        if (type == BrickSeamsPresenter::class) BrickSeamsPresenter(seams, context) as P else next.create(type, context, args)
}

/** What the app's brick was given; the defaults where the app installs none. */
@Composable
private fun brickSeams(): BrickSeams {
    val factory = LocalPresenterFactory.current
    val scope = rememberCoroutineScope()
    return remember(factory) {
        // How a factory says it does not know a type is its own business.
        try {
            factory.create(BrickSeamsPresenter::class, PresenterContext(scope), emptyList()).seams
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            BrickSeams()
        }
    }
}

/** What the photo references mean here: as the subtree says, else as the brick was told. */
@Composable
internal fun listingsImages(): ListingsImages = LocalListingsImages.current ?: brickSeams().images

/** The screen table here: the subtree's, else the brick's. */
@Composable
internal fun listingsScreens(): ListingsScreens = LocalListingsScreens.current ?: brickSeams().screens

/** How wide the favourites may grow here: as the subtree says, else as the brick was told. */
@Composable
internal fun favouritesMeasure(): PaneMeasure = LocalFavouritesMeasure.current ?: brickSeams().favouritesMeasure

/** How wide a listing's page may grow here: as the subtree says, else as the brick was told. */
@Composable
internal fun listingMeasure(): PaneMeasure = LocalListingMeasure.current ?: brickSeams().listingMeasure

/** The time zone dates are written in here: the subtree's, else the device's, followed. */
@Composable
internal fun listingsTimeZone(): String {
    LocalListingsTimeZone.current?.let { return it }
    val zones = brickSeams().zones ?: return "UTC"
    val zone by zones.timeZoneId.collectAsState()
    return zone
}
