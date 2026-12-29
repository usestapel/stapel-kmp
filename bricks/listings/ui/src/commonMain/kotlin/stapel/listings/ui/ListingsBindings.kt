package stapel.listings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlin.reflect.KClass
import stapel.listings.StapelListings
import stapel.listings.error.ListingsError
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingStatus
import stapel.listings.presentation.ComposeEffect
import stapel.listings.presentation.ComposePresenter
import stapel.listings.presentation.FavouriteEffect
import stapel.listings.presentation.FavouritesPresenter
import stapel.listings.presentation.HeartsIntent
import stapel.listings.presentation.HeartsPresenter
import stapel.listings.presentation.HeartsState
import stapel.listings.presentation.ListingPresenter
import stapel.listings.presentation.MyListingsPresenter
import stapel.listings.ui.internal.listingsScreens
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.compose.ScreenScope
import stapel.runtime.TimeZoneProvider

/**
 * Creates this library's presenters for `rememberPresenter` from one [StapelListings]; other types go to
 * [next]. [ListingPresenter] takes the listing's address as its argument; [ComposePresenter] the address of the
 * listing to edit, or null for a new one.
 */
public class ListingsPresenterFactory(private val listings: StapelListings, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The listings presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        ListingPresenter::class -> ListingPresenter(listings, context, args.first() as String)
        FavouritesPresenter::class -> FavouritesPresenter(listings, context)
        HeartsPresenter::class -> HeartsPresenter(listings, context)
        ComposePresenter::class -> ComposePresenter(listings, context, args.firstOrNull() as String?)
        MyListingsPresenter::class -> MyListingsPresenter(listings, context)
        else -> next?.create(type, context, args) ?: error("ListingsPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [ListingsPresenterFactory] over [listings] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideListingsPresenters(listings: StapelListings, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(listings, outer) { ListingsPresenterFactory(listings, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/** Writes the dates of [content] in the time zone of [zones], following the device. */
@Composable
public fun ProvideListingsTimeZone(zones: TimeZoneProvider, content: @Composable () -> Unit) {
    val zone by zones.timeZoneId.collectAsState()
    CompositionLocalProvider(LocalListingsTimeZone provides zone, content = content)
}

/**
 * `listings.detail` bound to [listings].
 *
 * @param slots what the host puts on the page.
 * @param onSignInRequired a heart was pressed and nobody is signed in: the host opens its sign-in.
 */
@Composable
public fun ScreenScope.ListingPage(
    listings: StapelListings,
    route: ListingRoute,
    slots: ListingSlots = ListingSlots(),
    onSignInRequired: () -> Unit = {},
) {
    ProvideListingsPresenters(listings) {
        val presenter = rememberPresenter<ListingPresenter>(route.id)
        val state by presenter.collectState()
        val signIn by rememberUpdatedState(onSignInRequired)
        presenter.CollectEffects { effect -> if (effect == FavouriteEffect.SignInRequired) signIn() }
        listingsScreens().Detail(state, presenter::dispatch, slots)
    }
}

/**
 * `listings.favorites` bound to [listings]. A card opens the listing's page.
 *
 * @param onSignInRequired the host opens its sign-in; null offers none.
 */
@Composable
public fun ScreenScope.FavouritesPage(listings: StapelListings, onSignInRequired: (() -> Unit)? = null) {
    ProvideListingsPresenters(listings) {
        val presenter = rememberPresenter<FavouritesPresenter>()
        val state by presenter.collectState()
        val signIn by rememberUpdatedState(onSignInRequired)
        presenter.CollectEffects { effect -> if (effect == FavouriteEffect.SignInRequired) signIn?.invoke() }
        listingsScreens().Favourites(state, presenter::dispatch, { navigator.navigate(ListingRoute.of(it.id)) }, onSignInRequired)
    }
}

/**
 * `listings.compose` bound to [listings]: a new listing, or the one [route] names opened again.
 *
 * @param slots the host's parts of the form.
 * @param onPublished the listing was published: `status` says whether it is on the board or waits for a verdict.
 *   By default the listing's page takes the form's place, unless the form was left meanwhile.
 * @param onClosed the form was left.
 * @param onSignInRequired the host opens its sign-in; null offers none.
 */
@Composable
public fun ScreenScope.ComposeListingPage(
    listings: StapelListings,
    route: ComposeListingRoute,
    slots: ComposeSlots = ComposeSlots(),
    onPublished: (id: Int, status: ListingStatus) -> Unit = { id, _ -> navigator.replace(ListingRoute.of(id)) },
    onClosed: () -> Unit = { navigator.back() },
    onSignInRequired: (() -> Unit)? = null,
) {
    ProvideListingsPresenters(listings) {
        val presenter = rememberPresenter<ComposePresenter>(route.id)
        val state by presenter.collectState()
        val published by rememberUpdatedState(onPublished)
        val closed by rememberUpdatedState(onClosed)
        presenter.CollectEffects { effect ->
            when (effect) {
                is ComposeEffect.Published -> published(effect.id, effect.status)
                ComposeEffect.Closed -> closed()
            }
        }
        listingsScreens().Compose(state, presenter::dispatch, slots, onSignInRequired)
    }
}

/**
 * `listings.mine` bound to [listings]. A listing on the board opens its page, any other opens in the form.
 *
 * @param onCompose opens the form for a new listing; null offers none.
 * @param onSignInRequired the host opens its sign-in; null offers none.
 */
@Composable
public fun ScreenScope.MyListingsPage(
    listings: StapelListings,
    onCompose: (() -> Unit)? = { navigator.navigate(ComposeListingRoute()) },
    onSignInRequired: (() -> Unit)? = null,
) {
    ProvideListingsPresenters(listings) {
        val presenter = rememberPresenter<MyListingsPresenter>()
        val state by presenter.collectState()
        listingsScreens().Mine(
            state, presenter::dispatch,
            onOpen = { navigator.navigate(ListingRoute.of(it.id)) },
            onEdit = { navigator.navigate(ComposeListingRoute.of(it.id)) },
            onCompose = onCompose,
            onSignIn = onSignInRequired,
        )
    }
}

/**
 * The hearts of a list the host reads itself, for its [ListingCardView]s. They agree with the listing's page and
 * the favourites.
 */
@Stable
public class ListingHearts internal constructor(private val state: HeartsState, private val dispatch: (HeartsIntent) -> Unit) {
    /** Why the last change was undone, until [dismissError]. */
    public val error: ListingsError? get() = state.favouriteError

    /** Whether the heart of [card] is full. */
    public fun saved(card: ListingCard): Boolean = state.saved(card)

    /** The heart of [card] was pressed. */
    public fun toggle(card: ListingCard): Unit = dispatch(HeartsIntent.Toggle(card))

    /** The reader has seen [error]. */
    public fun dismissError(): Unit = dispatch(HeartsIntent.DismissFavouriteError)
}

/**
 * The hearts for [cards], the cards of the host's list so far. Where neither a card nor the app knows whether it
 * is saved, the server is asked, once per listing and reader. The presenters come from the app's `ListingsBrick`, or from
 * [ProvideListingsPresenters] around the list.
 *
 * @param onSignInRequired a heart was pressed and nobody is signed in: the host opens its sign-in.
 */
@Composable
public fun rememberListingHearts(cards: List<ListingCard>, onSignInRequired: () -> Unit): ListingHearts {
    val presenter = rememberPresenter<HeartsPresenter>()
    val state by presenter.collectState()
    val signIn by rememberUpdatedState(onSignInRequired)
    presenter.CollectEffects { effect -> if (effect == FavouriteEffect.SignInRequired) signIn() }
    LaunchedEffect(presenter, cards) { presenter.dispatch(HeartsIntent.Recall(cards)) }
    return remember(presenter, state) { ListingHearts(state, presenter::dispatch) }
}
