package stapel.chat.presentation

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import stapel.chat.StapelChat
import stapel.chat.api.error.ChatApiError
import stapel.chat.people.ChatContact
import stapel.chat.people.ChatPeopleAnswer
import stapel.chat.people.ChatPeopleDirectory
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import kotlin.time.Duration.Companion.milliseconds

/**
 * The people picker's state.
 *
 * @property query what was typed, as typed.
 * @property people the people found so far, in the directory's order; never the viewer, nobody twice.
 * @property loading the first page of [query] is being looked up ([people] still shows the previous query's).
 * @property hasMore the directory has more people for [query].
 * @property loadingMore the next page is being looked up.
 * @property noPermission the viewer may not look people up.
 * @property error the last lookup failed: the first page when [people] is empty, else the next one.
 * @property opening the person whose conversation is being opened, or null; other picks wait for it.
 * @property openError why the last pick opened nothing, or null. A refusal does not say its reason
 *   ([isDirectRefusal]), and neither may a screen.
 */
public data class PeoplePickerState(
    val query: String = "",
    val people: List<ChatContact> = emptyList(),
    val loading: Boolean = true,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val noPermission: Boolean = false,
    val error: StapelError? = null,
    val opening: String? = null,
    val openError: ChatApiError? = null,
)

/** What the people picker can ask. */
public sealed interface PeoplePickerIntent {
    /** The search field changed. The lookup starts after a short pause in typing and replaces the previous one. */
    public data class QueryChanged(
        /** The new text. */
        val query: String,
    ) : PeoplePickerIntent

    /** The end of the found people is near. */
    public data object LoadMore : PeoplePickerIntent

    /** Look up again what failed. */
    public data object Retry : PeoplePickerIntent

    /** A person was chosen: open the direct conversation with them. */
    public data class Pick(
        /** The person's account id. */
        val userId: String,
    ) : PeoplePickerIntent

    /**
     * The picker was left without waiting for the pick: the opening is given up (its conversation may still
     * be created, nothing opens it), an [PeoplePickerEffect.Opened] nobody received is dropped, and the
     * search starts from the beginning for the next visit.
     */
    public data object Leave : PeoplePickerIntent
}

/** One-shot outcomes for the people picker. */
public sealed interface PeoplePickerEffect {
    /** The conversation with the chosen person is there; show its thread in the picker's place. */
    public data class Opened(
        /** The conversation id. */
        val conversationId: String,
    ) : PeoplePickerEffect
}

/** Finds a person through the app's [ChatPeopleDirectory] and opens the direct conversation with them. */
public class PeoplePickerPresenter(
    private val chat: StapelChat,
    private val directory: ChatPeopleDirectory,
    context: PresenterContext,
) : Presenter<PeoplePickerState, PeoplePickerIntent, PeoplePickerEffect>(PeoplePickerState(), context) {
    private var next: String? = null
    private var opening: Job? = null

    init {
        find("", pause = false)
    }

    override suspend fun handle(intent: PeoplePickerIntent) {
        val current = state.value
        when (intent) {
            is PeoplePickerIntent.QueryChanged -> {
                reduce { copy(query = intent.query, openError = null) }
                if (intent.query.trim() != current.query.trim()) find(intent.query.trim(), pause = true)
            }
            PeoplePickerIntent.LoadMore -> if (current.error == null) more()
            PeoplePickerIntent.Retry -> if (current.people.isEmpty() || next == null) find(current.query.trim(), pause = false) else more()
            PeoplePickerIntent.Leave -> leave()
            is PeoplePickerIntent.Pick -> if (current.opening == null) open(intent.userId)
        }
    }

    private fun find(query: String, pause: Boolean) {
        next = null
        reduce { copy(loading = true, loadingMore = false, hasMore = false, error = null) }
        launch(LOOKUP) {
            if (pause) delay(TYPING_PAUSE)
            val answer = directory.find(query, null)
            currentCoroutineContext().ensureActive()
            when (answer) {
                is ChatPeopleAnswer.Page -> {
                    next = answer.next
                    reduce { copy(people = distinct(answer.people), hasMore = answer.next != null, loading = false, noPermission = false) }
                }
                ChatPeopleAnswer.NoPermission -> reduce { copy(people = emptyList(), loading = false, noPermission = true) }
                is ChatPeopleAnswer.Failed -> reduce { copy(people = emptyList(), loading = false, noPermission = false, error = answer.error) }
            }
        }
    }

    private fun more() {
        val cursor = next ?: return
        val current = state.value
        if (current.loading || current.loadingMore) return
        reduce { copy(loadingMore = true, error = null) }
        launch(LOOKUP) {
            val answer = directory.find(current.query.trim(), cursor)
            currentCoroutineContext().ensureActive()
            when (answer) {
                is ChatPeopleAnswer.Page -> {
                    next = answer.next
                    reduce { copy(people = distinct(people + answer.people), hasMore = answer.next != null, loadingMore = false) }
                }
                ChatPeopleAnswer.NoPermission -> reduce { copy(people = emptyList(), hasMore = false, loadingMore = false, noPermission = true) }
                is ChatPeopleAnswer.Failed -> reduce { copy(loadingMore = false, error = answer.error) }
            }
        }
    }

    private fun open(userId: String) {
        reduce { copy(opening = userId, openError = null) }
        opening = launch {
            val r = chat.openDirect(userId)
            currentCoroutineContext().ensureActive()
            when (r) {
                is StapelResult.Ok -> {
                    reduce { copy(opening = null) }
                    emit(PeoplePickerEffect.Opened(r.value.id))
                }
                is StapelResult.Err -> reduce { copy(opening = null, openError = r.error) }
            }
        }
    }

    private fun leave() {
        opening?.cancel()
        dropEffects()
        val searched = state.value.query.trim()
        reduce { copy(query = "", opening = null, openError = null) }
        if (searched.isNotEmpty()) find("", pause = false)
    }

    private fun distinct(people: List<ChatContact>): List<ChatContact> = people.filter { it.userId != chat.viewer }.distinctBy { it.userId }

    private companion object {
        const val LOOKUP = "lookup"
        val TYPING_PAUSE = 300.milliseconds
    }
}
