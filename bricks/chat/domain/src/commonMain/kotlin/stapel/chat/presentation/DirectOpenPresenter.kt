package stapel.chat.presentation

import stapel.chat.StapelChat
import stapel.chat.api.error.ChatApiError
import stapel.chat.model.SendRefusal
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelResult

/**
 * The state while the direct conversation with a person is being opened from their id (a link to a person).
 *
 * @property userId the person.
 * @property error why nothing was opened, or null while the request runs.
 */
public data class DirectOpenState(val userId: String, val error: ChatApiError? = null) {
    /** Whether asking again can help: no answer, a busy or failing server; never after a refusal. */
    val canRetry: Boolean get() = error != null && isDirectRetryable(error)
}

/** What the opening screen can ask. */
public sealed interface DirectOpenIntent {
    /** Ask again after a failure. */
    public data object Retry : DirectOpenIntent
}

/** One-shot outcomes of the opening screen. */
public sealed interface DirectOpenEffect {
    /** The conversation is there; show its thread in this screen's place. */
    public data class Opened(
        /** The conversation id. */
        val conversationId: String,
    ) : DirectOpenEffect
}

/** Opens the direct conversation with [userId] as soon as it is created. */
public class DirectOpenPresenter(
    private val chat: StapelChat,
    private val userId: String,
    context: PresenterContext,
) : Presenter<DirectOpenState, DirectOpenIntent, DirectOpenEffect>(DirectOpenState(userId), context) {
    init {
        open()
    }

    override suspend fun handle(intent: DirectOpenIntent) {
        when (intent) {
            DirectOpenIntent.Retry -> if (state.value.canRetry) open()
        }
    }

    private fun open() {
        reduce { copy(error = null) }
        launch(OPEN) {
            when (val r = chat.openDirect(userId)) {
                is StapelResult.Ok -> emit(DirectOpenEffect.Opened(r.value.id))
                is StapelResult.Err -> reduce { copy(error = r.error) }
            }
        }
    }

    private companion object {
        const val OPEN = "open"
    }
}

/**
 * Whether [error] is the server's one refusal to open a direct conversation. It covers a block in either
 * direction, the app's own rules and an id that names nobody, and does not say which: show a neutral line.
 */
public fun isDirectRefusal(error: ChatApiError): Boolean = error.code.value == SendRefusal.REST_SEND_REFUSED

/** Whether opening again may succeed: no answer, a fault or a limit; a decision of the server is final. */
internal fun isDirectRetryable(error: ChatApiError): Boolean {
    val status = error.status ?: return true
    return status >= 500 || status == 429 || status == 408
}
