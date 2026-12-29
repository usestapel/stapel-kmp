package stapel.listings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.image.StapelImage
import stapel.listings.model.Listing
import stapel.listings.model.ListingCard
import stapel.listings.presentation.ComposeIntent
import stapel.listings.presentation.ComposeState
import stapel.listings.presentation.FavouritesIntent
import stapel.listings.presentation.FavouritesState
import stapel.listings.presentation.ListingIntent
import stapel.listings.presentation.ListingState
import stapel.listings.presentation.MyListingsIntent
import stapel.listings.presentation.MyListingsState
import stapel.listings.seller.MyListing
import stapel.listings.ui.internal.favouritesMeasure
import stapel.listings.ui.internal.listingMeasure
import stapel.ui.PaneMeasure
import stapel.ui.skin.ButtonSpec

/**
 * Turns a photo reference of a listing into a picture. The reference is opaque: what it means is the
 * deployment's media layout. The default draws addresses and drops every other reference.
 */
public fun interface ListingsImages {
    /** The picture of [reference], or null to leave the photo out. */
    public fun image(reference: String): StapelImage?

    /** Defaults. */
    public companion object {
        /** Draws `http(s)://` and host-relative addresses only. */
        public val Addresses: ListingsImages = ListingsImages { reference ->
            reference.takeIf { it.startsWith("https://") || it.startsWith("http://") || it.startsWith("/") }?.let { StapelImage.link(it) }
        }
    }
}

/** Other listing photos for a subtree; null for those `di.ListingsBrick` was given ([ListingsImages.Addresses] without it). */
public val LocalListingsImages: ProvidableCompositionLocal<ListingsImages?> = staticCompositionLocalOf { null }

/** The IANA id of another time zone for the dates of a subtree; null for the device's, which `di.ListingsBrick` follows (UTC without it). */
public val LocalListingsTimeZone: ProvidableCompositionLocal<String?> = staticCompositionLocalOf { null }

/** Draws a block of the host's on a listing's page. */
public fun interface ListingSlot {
    /** Draws the block for [listing], as wide as it is given. It does not scroll vertically. */
    @Composable
    public fun Content(listing: Listing)
}

/** The host's ways to reach the seller. */
public fun interface ListingContactSlot {
    /** The buttons for [listing], the most important first; the page lays them out. Empty draws no bar. */
    @Composable
    public fun actions(listing: Listing): List<ButtonSpec>
}

/**
 * One step of the path to a listing's category.
 *
 * @property id the category's id.
 * @property name its name, ready to show.
 */
@Immutable
public data class ListingCrumb(val id: String, val name: String)

/** Names the path to a category: this library knows a category by its id only. */
public fun interface ListingTrailSlot {
    /** The path to [categoryId] from the top, the category last; empty while it is not known. */
    @Composable
    public fun trail(categoryId: String): List<ListingCrumb>
}

/**
 * What a host puts on a listing's page. Everything is optional; what is absent leaves no gap.
 *
 * @property trail the path to the listing's category.
 * @property onCategory opens a step of [trail]; null draws the path as text.
 * @property seller the seller, by [Listing.sellerId].
 * @property contact the ways to reach the seller: a bar at the bottom of a phone, beside the photos in a wide window.
 * @property similar more listings, under the page.
 * @property onShare shares the listing.
 * @property onReport reports the listing.
 */
@Immutable
public class ListingSlots(
    public val trail: ListingTrailSlot? = null,
    public val onCategory: ((ListingCrumb) -> Unit)? = null,
    public val seller: ListingSlot? = null,
    public val contact: ListingContactSlot? = null,
    public val similar: ListingSlot? = null,
    public val onShare: ((Listing) -> Unit)? = null,
    public val onReport: ((Listing) -> Unit)? = null,
)

/**
 * The screen table: every listing screen as a stateless composable of its presenter's state and callbacks. A
 * project replaces one by delegation: `object MyScreens : ListingsScreens by DefaultListingsScreens { … }`.
 */
@Stable
public interface ListingsScreens {
    /** One listing. */
    @Composable
    public fun Detail(state: ListingState, onIntent: (ListingIntent) -> Unit, slots: ListingSlots)

    /**
     * The listings the reader saved.
     *
     * @param onOpen opens a listing.
     * @param onSignIn opens the app's sign-in; null offers none.
     */
    @Composable
    public fun Favourites(
        state: FavouritesState,
        onIntent: (FavouritesIntent) -> Unit,
        onOpen: (ListingCard) -> Unit,
        onSignIn: (() -> Unit)?,
    )

    /**
     * The form a listing is written in; [ComposeListingScreen] unless replaced.
     *
     * @param slots the host's parts of the form.
     * @param onSignIn opens the app's sign-in; null offers none.
     */
    @Composable
    public fun Compose(state: ComposeState, onIntent: (ComposeIntent) -> Unit, slots: ComposeSlots, onSignIn: (() -> Unit)?) {
        ComposeListingScreen(state, onIntent, slots, onSignIn)
    }

    /**
     * The seller's own listings; [MyListingsScreen] unless replaced.
     *
     * @param onOpen opens a listing's page.
     * @param onEdit opens a listing in the form.
     * @param onCompose opens the form for a new listing; null offers none.
     * @param onSignIn opens the app's sign-in; null offers none.
     */
    @Composable
    public fun Mine(
        state: MyListingsState,
        onIntent: (MyListingsIntent) -> Unit,
        onOpen: (MyListing) -> Unit,
        onEdit: (MyListing) -> Unit,
        onCompose: (() -> Unit)?,
        onSignIn: (() -> Unit)?,
    ) {
        MyListingsScreen(state, onIntent, onOpen, onEdit, onCompose, onSignIn)
    }
}

/** This library's screens. */
public object DefaultListingsScreens : ListingsScreens {
    /** [ListingScreen], as wide as [LocalListingMeasure] or `di.ListingsBrick` lets it grow. */
    @Composable
    override fun Detail(state: ListingState, onIntent: (ListingIntent) -> Unit, slots: ListingSlots) {
        ListingScreen(state, onIntent, slots, measure = listingMeasure())
    }

    /** [FavouritesScreen], as wide as [LocalFavouritesMeasure] or `di.ListingsBrick` lets it grow. */
    @Composable
    override fun Favourites(
        state: FavouritesState,
        onIntent: (FavouritesIntent) -> Unit,
        onOpen: (ListingCard) -> Unit,
        onSignIn: (() -> Unit)?,
    ) {
        FavouritesScreen(state, onIntent, onOpen, onSignIn, measure = favouritesMeasure())
    }
}

/** Another screen table for the pages of a subtree; null for the one `di.ListingsBrick` was given ([DefaultListingsScreens] without it). */
public val LocalListingsScreens: ProvidableCompositionLocal<ListingsScreens?> = staticCompositionLocalOf { null }

/**
 * How wide the default favourites page of a subtree may grow; null (the default) leaves it to what `di.ListingsBrick`
 * was given, [PaneMeasure.Wide] without the brick.
 */
public val LocalFavouritesMeasure: ProvidableCompositionLocal<PaneMeasure?> = staticCompositionLocalOf { null }

/**
 * How wide the default page of a listing in a subtree may grow; null (the default) leaves it to what `di.ListingsBrick`
 * was given, [PaneMeasure.Wide] without the brick.
 */
public val LocalListingMeasure: ProvidableCompositionLocal<PaneMeasure?> = staticCompositionLocalOf { null }

/** Stable test tags of the default screens. */
public object ListingsTestTags {
    /** The root of a listing's page. */
    public const val DETAIL: String = "listings.detail"

    /** The root of the favourites. */
    public const val FAVOURITES: String = "listings.favorites"

    /** The strip of photos. */
    public const val GALLERY: String = "listings.gallery"

    /** Which photo is on screen. */
    public const val COUNTER: String = "listings.gallery.counter"

    /** The button to the photo before. */
    public const val PREVIOUS: String = "listings.gallery.previous"

    /** The button to the photo after. */
    public const val NEXT: String = "listings.gallery.next"

    /** The photos full size. */
    public const val VIEWER: String = "listings.viewer"

    /** The heart on a listing's page. */
    public const val HEART: String = "listings.detail.heart"

    /** The price on a listing's page. */
    public const val PRICE: String = "listings.detail.price"

    /** Says that a listing is not on the board. */
    public const val STATUS: String = "listings.detail.status"

    /** Says why there is no listing at the address. */
    public const val ABSENT: String = "listings.detail.absent"

    /** The ways to reach the seller. */
    public const val CONTACT: String = "listings.detail.contact"

    /** The button that shares the listing. */
    public const val SHARE: String = "listings.detail.share"

    /** The button that reports the listing. */
    public const val REPORT: String = "listings.detail.report"

    /** A failed first read. */
    public const val ERROR: String = "listings.error"

    /** The row over held content that could not be read again. */
    public const val STALE: String = "listings.stale"

    /** Why the last change of a heart was undone. */
    public const val FAVOURITE_ERROR: String = "listings.favourite.error"

    /** The grid of saved listings. */
    public const val GRID: String = "listings.favorites.grid"

    /** The row after the last saved listing: loading, failed or the end. */
    public const val APPEND: String = "listings.favorites.append"

    /** Nothing is saved. */
    public const val EMPTY: String = "listings.favorites.empty"

    /** Nobody is signed in. */
    public const val SIGN_IN: String = "listings.favorites.sign_in"

    /** The card of the listing [id]. */
    public fun card(id: Int): String = "listings.card.$id"

    /** The heart on the card of the listing [id]. */
    public fun heart(id: Int): String = "listings.card.$id.heart"

    /** The photo at [index] in the strip. */
    public fun photo(index: Int): String = "listings.gallery.photo.$index"

    /** The step [id] of the path to the category. */
    public fun crumb(id: String): String = "listings.crumb.$id"

    /** The parameter [slug]. */
    public fun parameter(slug: String): String = "listings.parameter.$slug"
}
