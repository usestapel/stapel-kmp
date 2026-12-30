package stapel.listings.seller.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.listings.seller.MyListing
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.MyListingsIntent
import stapel.listings.seller.presentation.MyListingsState

/**
 * The seller's screen table: every screen as a stateless composable of its presenter's state and callbacks. A
 * project replaces one by delegation: `object MyScreens : ListingsSellerScreens by DefaultListingsSellerScreens { … }`.
 */
@Stable
public interface ListingsSellerScreens {
    /**
     * The form a listing is written in.
     *
     * @param slots the host's parts of the form.
     * @param onSignIn opens the app's sign-in; null offers none.
     */
    @Composable
    public fun Compose(state: ComposeState, onIntent: (ComposeIntent) -> Unit, slots: ComposeSlots, onSignIn: (() -> Unit)?)

    /**
     * The seller's own listings.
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
    )
}

/** This library's screens. */
public object DefaultListingsSellerScreens : ListingsSellerScreens {
    /** [ComposeListingScreen]. */
    @Composable
    override fun Compose(state: ComposeState, onIntent: (ComposeIntent) -> Unit, slots: ComposeSlots, onSignIn: (() -> Unit)?) {
        ComposeListingScreen(state, onIntent, slots, onSignIn)
    }

    /** [MyListingsScreen]. */
    @Composable
    override fun Mine(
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

/** The screen table the seller's pages draw with; `di.ListingsSellerBrick` provides the one it was given. */
public val LocalListingsSellerScreens: ProvidableCompositionLocal<ListingsSellerScreens> = staticCompositionLocalOf { DefaultListingsSellerScreens }
