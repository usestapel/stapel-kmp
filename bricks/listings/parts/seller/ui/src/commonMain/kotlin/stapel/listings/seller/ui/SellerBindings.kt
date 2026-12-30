package stapel.listings.seller.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlin.reflect.KClass
import stapel.listings.model.ListingStatus
import stapel.listings.seller.SellerListings
import stapel.listings.seller.presentation.ComposeEffect
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.MyListingsPresenter
import stapel.listings.ui.ListingRoute
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.compose.ScreenScope

/**
 * Creates the seller's presenters for `rememberPresenter` from one [SellerListings]; other types go to [next].
 * [ComposePresenter] takes the address of the listing to edit as its argument, or null for a new one.
 */
public class SellerPresenterFactory(private val seller: SellerListings, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The seller's presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        ComposePresenter::class -> ComposePresenter(seller, context, args.firstOrNull() as String?)
        MyListingsPresenter::class -> MyListingsPresenter(seller, context)
        else -> next?.create(type, context, args) ?: error("SellerPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [SellerPresenterFactory] over [seller] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideSellerPresenters(seller: SellerListings, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(seller, outer) { SellerPresenterFactory(seller, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/**
 * `listings.compose` bound to [seller]: a new listing, or the one [route] names opened again.
 *
 * @param slots the host's parts of the form.
 * @param onPublished the listing was published: `status` says whether it is on the board or waits for a verdict.
 *   By default the listing's page takes the form's place, unless the form was left meanwhile.
 * @param onClosed the form was left.
 * @param onSignInRequired the host opens its sign-in; null offers none.
 */
@Composable
public fun ScreenScope.ComposeListingPage(
    seller: SellerListings,
    route: ComposeListingRoute,
    slots: ComposeSlots = ComposeSlots(),
    onPublished: (id: Int, status: ListingStatus) -> Unit = { id, _ -> navigator.replace(ListingRoute.of(id)) },
    onClosed: () -> Unit = { navigator.back() },
    onSignInRequired: (() -> Unit)? = null,
) {
    ProvideSellerPresenters(seller) {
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
        LocalListingsSellerScreens.current.Compose(state, presenter::dispatch, slots, onSignInRequired)
    }
}

/**
 * `listings.mine` bound to [seller]. A listing on the board opens its page, any other opens in the form.
 *
 * @param onCompose opens the form for a new listing; null offers none.
 * @param onSignInRequired the host opens its sign-in; null offers none.
 */
@Composable
public fun ScreenScope.MyListingsPage(
    seller: SellerListings,
    onCompose: (() -> Unit)? = { navigator.navigate(ComposeListingRoute()) },
    onSignInRequired: (() -> Unit)? = null,
) {
    ProvideSellerPresenters(seller) {
        val presenter = rememberPresenter<MyListingsPresenter>()
        val state by presenter.collectState()
        LocalListingsSellerScreens.current.Mine(
            state, presenter::dispatch,
            onOpen = { navigator.navigate(ListingRoute.of(it.id)) },
            onEdit = { navigator.navigate(ComposeListingRoute.of(it.id)) },
            onCompose = onCompose,
            onSignIn = onSignInRequired,
        )
    }
}
