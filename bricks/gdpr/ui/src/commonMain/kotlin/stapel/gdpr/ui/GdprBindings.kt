package stapel.gdpr.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import stapel.gdpr.AccountClosure
import stapel.gdpr.SignInClosure
import stapel.gdpr.presentation.CloseAccountPresenter
import stapel.gdpr.presentation.SignInClosureIntent
import stapel.gdpr.presentation.SignInClosurePresenter
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.session.SignInIdentifier
import kotlin.reflect.KClass

/** Creates this library's presenters for `rememberPresenter` from one [AccountClosure]; other types go to [next]. */
public class GdprPresenterFactory(private val closure: AccountClosure, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        CloseAccountPresenter::class -> CloseAccountPresenter(closure, context)
        SignInClosurePresenter::class -> SignInClosurePresenter(closure, context)
        else -> next?.create(type, context, args) ?: error("GdprPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [GdprPresenterFactory] over [closure] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideGdprPresenters(closure: AccountClosure, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(closure, outer) { GdprPresenterFactory(closure, outer) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/** `account.privacy` bound to [closure]: the page, and the question over it. */
@Composable
public fun PrivacyPage(closure: AccountClosure) {
    ProvideGdprPresenters(closure) {
        val presenter = rememberPresenter<CloseAccountPresenter>()
        val state by presenter.collectState()
        val screens = LocalGdprScreens.current
        screens.Privacy(state, presenter::dispatch)
        if (state.asking) screens.Confirm(state, presenter::dispatch)
    }
}

/**
 * The closure of the account a sign-in was refused for, bound to [closure]; for the sign-in screen, or a host's own.
 *
 * @param refused what was typed into the refused sign-in; null while none is refused.
 * @param onCancelled the closure is cancelled: the refusal no longer holds.
 */
@Composable
public fun ClosureOnSignIn(closure: AccountClosure, refused: SignInIdentifier?, onCancelled: () -> Unit) {
    ProvideGdprPresenters(closure) {
        val presenter = rememberPresenter<SignInClosurePresenter>()
        val state by presenter.collectState()
        val resolved by rememberUpdatedState(onCancelled)
        LaunchedEffect(presenter, refused) { presenter.dispatch(SignInClosureIntent.Refused(refused)) }
        LaunchedEffect(state == SignInClosure.Cancelled) { if (state == SignInClosure.Cancelled) resolved() }
        LocalGdprScreens.current.OnSignIn(state, presenter::dispatch)
    }
}
