package stapel.listings.seller.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.image.edit.ImageEditRenderer
import stapel.listings.seller.ListingPlace

/** Draws the app's category picker in the form. This library knows a category by its id only. */
public fun interface ComposeCategorySlot {
    /**
     * The picker, as wide as it is given.
     *
     * @param picked the category the form holds, as a listing names it.
     * @param label what the form calls it, when it knows.
     * @param onPick the seller picked the category `id`, called `label`.
     */
    @Composable
    public fun Content(picked: String?, label: String?, onPick: (id: String, label: String?) -> Unit)
}

/** Draws the app's place control in the form: a search, a map, the device's location, whatever the app has. */
public fun interface ComposePlaceSlot {
    /**
     * The control, as wide as it is given.
     *
     * @param place the place the form holds.
     * @param error what is wrong with it, ready to show.
     * @param onPlace the seller set the place, or took it away with null.
     */
    @Composable
    public fun Content(place: ListingPlace?, error: String?, onPlace: (ListingPlace?) -> Unit)
}

/** Draws the app's contact step in the form: how a buyer reaches the seller is the app's, not the listing's. */
public fun interface ComposeContactsSlot {
    /**
     * The step, as wide as it is given.
     *
     * @param draftId the listing on the server, once there is one.
     * @param error what is owed, ready to show.
     * @param onAnswered the step is settled, or no longer.
     */
    @Composable
    public fun Content(draftId: Int?, error: String?, onAnswered: (Boolean) -> Unit)
}

/**
 * What a host puts into the form a listing is written in.
 *
 * @property category the category picker; without one the form asks for the category's id as text, which is a
 *   stand-in for a host with no catalogue, not a picker.
 * @property place the place control; without one the form asks for the place as a line of text, with no coordinates.
 *   Where a place is owed (the app's `SellerConfig.place`, or the deployment) only this control can give one: the
 *   server takes a point on the map, so without the control the form says so and does not offer publishing.
 * @property contacts the contact step; without one the form shows none, whatever the config says.
 */
@Immutable
public class ComposeSlots(
    public val category: ComposeCategorySlot? = null,
    public val place: ComposePlaceSlot? = null,
    public val contacts: ComposeContactsSlot? = null,
)

/**
 * What edits a photo of the form (crop, draw); null offers no editing. `di.ListingsSellerBrick` provides the app's
 * [ImageEditRenderer] binding around its pages.
 */
public val LocalListingsImageEditRenderer: ProvidableCompositionLocal<ImageEditRenderer?> = staticCompositionLocalOf { null }

/** Stable test tags of the seller's default screens. */
public object SellerTestTags {
    /** The root of the form. */
    public const val COMPOSE: String = "listings.compose"

    /** Which step is on screen. */
    public const val STEP: String = "listings.compose.step"

    /** To the next step. */
    public const val NEXT: String = "listings.compose.next"

    /** To the step before. */
    public const val BACK: String = "listings.compose.back"

    /** Publishes. */
    public const val PUBLISH: String = "listings.compose.publish"

    /** What the step still owes. */
    public const val OWED: String = "listings.compose.owed"

    /** Why publishing waits. */
    public const val BLOCK: String = "listings.compose.block"

    /** Why publishing failed. */
    public const val PUBLISH_ERROR: String = "listings.compose.publish.error"

    /** Why the form is still there after it was asked to close. */
    public const val LEAVING: String = "listings.compose.leaving"

    /** Another form wrote the listing: the choice whose text stays. */
    public const val BEHIND: String = "listings.compose.behind"

    /** Takes the listing as the other form left it. */
    public const val TAKE_NEWER: String = "listings.compose.behind.newer"

    /** Keeps what this form holds. */
    public const val KEEP_MINE: String = "listings.compose.behind.mine"

    /** Where saving the draft stands. */
    public const val SAVE: String = "listings.compose.save"

    /** The assistant's notice. */
    public const val ASSIST: String = "listings.compose.assist"

    /** Nobody is signed in. */
    public const val COMPOSE_SIGN_IN: String = "listings.compose.sign_in"

    /** The form could not be opened. */
    public const val COMPOSE_ERROR: String = "listings.compose.error"

    /** Opens the photo picker. */
    public const val ADD_PHOTO: String = "listings.compose.photo.add"

    /** The photo being edited, over the form. */
    public const val PHOTO_EDITOR: String = "listings.compose.photo.editor"

    /** The title. */
    public const val TITLE: String = "listings.compose.title"

    /** The text. */
    public const val DESCRIPTION: String = "listings.compose.description"

    /** The category's id, where the host gave no picker. */
    public const val CATEGORY: String = "listings.compose.category"

    /** The category's form could not be read. */
    public const val FIELDS_ERROR: String = "listings.compose.fields.error"

    /** The price. */
    public const val PRICE: String = "listings.compose.price"

    /** "Do not state a price". */
    public const val NO_PRICE: String = "listings.compose.no_price"

    /** The place as text, where the host gave no control. */
    public const val PLACE: String = "listings.compose.place"

    /** The notice that a place is owed and cannot be picked in this app. */
    public const val PLACE_UNAVAILABLE: String = "listings.compose.place.unavailable"

    /** The notice that the listing is off the board. */
    public const val OFF_THE_BOARD: String = "listings.compose.off_the_board"

    /** The button that leaves the form of a listing off the board. */
    public const val DONE: String = "listings.compose.done"

    /** The root of the seller's own listings. */
    public const val MINE: String = "listings.mine"

    /** The tabs. */
    public const val TABS: String = "listings.mine.tabs"

    /** The rows. */
    public const val ROWS: String = "listings.mine.rows"

    /** The tab holds nothing. */
    public const val MINE_EMPTY: String = "listings.mine.empty"

    /** Nobody is signed in. */
    public const val MINE_SIGN_IN: String = "listings.mine.sign_in"

    /** The tab could not be read. */
    public const val MINE_ERROR: String = "listings.mine.error"

    /** The numbers could not be read. */
    public const val COUNTERS_ERROR: String = "listings.mine.counters.error"

    /** The row after the last listing. */
    public const val MINE_APPEND: String = "listings.mine.append"

    /** The question before a deletion. */
    public const val DELETE_DIALOG: String = "listings.mine.delete"

    /** "Delete" in [DELETE_DIALOG]. */
    public const val DELETE_CONFIRM: String = "listings.mine.delete.confirm"

    /** The photo [id] of the form. */
    public fun photo(id: Long): String = "listings.compose.photo.$id"

    /** The menu of the photo [id]. */
    public fun photoMenu(id: Long): String = "listings.compose.photo.$id.menu"

    /** The field [slug] of the category's form. */
    public fun field(slug: String): String = "listings.compose.field.$slug"

    /** Folds and unfolds the section [name] of the step of the rest. */
    public fun section(name: String): String = "listings.compose.section.$name"

    /** Shows and hides the long help of the field [slug]. */
    public fun help(slug: String): String = "listings.compose.help.$slug"

    /** The option [code] of the field [slug]. */
    public fun option(slug: String, code: String): String = "listings.compose.field.$slug.$code"

    /** The vocabulary the field [slug] is answered from, while it is open. */
    public fun terms(slug: String): String = "listings.compose.field.$slug.terms"

    /** What looks for a term of the field [slug]. */
    public fun termsFind(slug: String): String = "listings.compose.field.$slug.terms.find"

    /** The terms of the field [slug] could not be read. */
    public fun termsError(slug: String): String = "listings.compose.field.$slug.terms.error"

    /** The row of the listing [id]. */
    public fun row(id: Int): String = "listings.mine.row.$id"

    /** The menu of the listing [id]. */
    public fun rowMenu(id: Int): String = "listings.mine.row.$id.menu"

    /** Why the last thing done to the listing [id] failed. */
    public fun rowError(id: Int): String = "listings.mine.row.$id.error"
}
