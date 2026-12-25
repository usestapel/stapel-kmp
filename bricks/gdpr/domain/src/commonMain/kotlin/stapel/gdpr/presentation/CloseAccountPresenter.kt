package stapel.gdpr.presentation

import stapel.gdpr.AccountClosure
import stapel.gdpr.ClosingState
import stapel.gdpr.ClosureAvailability
import stapel.gdpr.ClosureRequest
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext

/** State of [CloseAccountPresenter]. */
public data class CloseAccountState(
    /** Whether an account can be closed from here. */
    val availability: ClosureAvailability,
    /** The closing. */
    val closing: ClosingState = ClosingState.Idle,
    /** The person is being asked whether they mean it. */
    val asking: Boolean = false,
) {
    /** A closing runs. */
    val busy: Boolean get() = closing == ClosingState.Confirming || closing == ClosingState.Closing || closing is ClosingState.Requested
}

/** Intents of [CloseAccountPresenter]. */
public sealed interface CloseAccountIntent {
    /** Opens the question. Nothing is sent. */
    public data object Ask : CloseAccountIntent

    /** The person means it. Counts only as an answer to [Ask], and only once. */
    public data object Confirm : CloseAccountIntent

    /** The person does not. */
    public data object Decline : CloseAccountIntent

    /** Asks what became of a closing without an answer. */
    public data object Recheck : CloseAccountIntent

    /** The failure was read. */
    public data object DismissFailure : CloseAccountIntent
}

/**
 * Closing the account, behind a question of its own: nothing is sent without [CloseAccountIntent.Confirm] after
 * [CloseAccountIntent.Ask], and never for another account than the one that was asked about.
 */
public class CloseAccountPresenter(private val closure: AccountClosure, context: PresenterContext) :
    Presenter<CloseAccountState, CloseAccountIntent, Nothing>(CloseAccountState(closure.availability, closure.closing.value), context) {

    private var asked: ClosureRequest? = null

    init {
        launch("closing") { closure.closing.collect { reduce { copy(closing = it) } } }
    }

    override suspend fun handle(intent: CloseAccountIntent) {
        when (intent) {
            CloseAccountIntent.Ask -> if (!state.value.busy && state.value.availability is ClosureAvailability.Available) {
                closure.dismissFailure()
                asked = closure.request()
                reduce { copy(asking = asked != null) }
            }
            CloseAccountIntent.Confirm -> {
                val request = asked
                settle()
                if (request != null) closure.close(request)
            }
            CloseAccountIntent.Decline -> settle()
            CloseAccountIntent.Recheck -> closure.recheck()
            CloseAccountIntent.DismissFailure -> closure.dismissFailure()
        }
    }

    private fun settle() {
        asked = null
        reduce { copy(asking = false) }
    }
}
