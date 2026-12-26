package stapel.gdpr.presentation

import stapel.gdpr.AccountClosure
import stapel.gdpr.SignInClosure
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.session.SignInIdentifier

/** Intents of [SignInClosurePresenter]. */
public sealed interface SignInClosureIntent {
    /** The server refused the sign-in of [identifier] because the account is disabled; null: none is refused any more. */
    public class Refused(
        /** What was typed. */
        public val identifier: SignInIdentifier?,
    ) : SignInClosureIntent {
        /** Leaves out the identifier. */
        override fun toString(): String = "Refused"
    }

    /** Cancels the closure. */
    public data object Cancel : SignInClosureIntent

    /** Hides it. */
    public data object Dismiss : SignInClosureIntent
}

/** What the sign-in screen says of a closure, and cancelling it there. */
public class SignInClosurePresenter(private val closure: AccountClosure, context: PresenterContext) :
    Presenter<SignInClosure, SignInClosureIntent, Nothing>(closure.onSignIn.value, context) {

    init {
        launch("closure") { closure.onSignIn.collect { reduce { it } } }
    }

    override suspend fun handle(intent: SignInClosureIntent) {
        when (intent) {
            is SignInClosureIntent.Refused -> closure.signInRefused(intent.identifier)
            SignInClosureIntent.Cancel -> closure.cancel()
            SignInClosureIntent.Dismiss -> closure.dismissOnSignIn()
        }
    }
}
