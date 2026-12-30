package stapel.chat

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** An unsent message: its text, the message it answers and the refused one it is to replace (its `client_msg_id`). */
internal data class ChatDraft(val text: String, val replyTo: String? = null, val resending: String? = null) {
    /** Nothing is being written. */
    val isEmpty: Boolean get() = text.isBlank() && replyTo == null && resending == null
}

/**
 * The unsent message of each conversation, for as long as the app runs: a thread opened again shows what
 * was being written when it was left. Memory only, nothing is stored. A draft belongs to the account that
 * wrote it: only that account, and only while it is the signed-in [viewer], reads or writes it; another one
 * starts without any.
 */
internal class ChatDrafts(private val viewer: () -> String?) {
    private data class Held(val owner: String?, val drafts: Map<String, ChatDraft>)

    private val held = MutableStateFlow(Held(null, emptyMap()))

    /** A value on every change of a draft. */
    val changes: Flow<*> get() = held

    /** Whether [account] has a composer with text in it. */
    fun holdText(account: String?): Boolean = held.value.let { now -> account != null && now.owner == account && now.drafts.values.any { it.text.isNotBlank() } }

    /** What [account] was writing in [conversationId]; null when nothing, or when it is not signed in. */
    operator fun get(account: String?, conversationId: String): ChatDraft? = of(account)?.get(conversationId)

    /** Keeps [draft] of [account] for [conversationId]; an empty one removes what is kept. */
    operator fun set(account: String?, conversationId: String, draft: ChatDraft) {
        if (of(account) == null) return
        held.update { now ->
            when {
                now.owner != account -> now
                draft.isEmpty -> now.copy(drafts = now.drafts - conversationId)
                else -> now.copy(drafts = now.drafts + (conversationId to draft))
            }
        }
    }

    fun drop(conversationId: String) {
        held.update { it.copy(drafts = it.drafts - conversationId) }
    }

    /** [account] signed out: what it was writing is given up. */
    fun forget(account: String) {
        held.update { if (it.owner == account) Held(null, emptyMap()) else it }
    }

    private fun of(account: String?): Map<String, ChatDraft>? {
        val now = viewer()
        // Nobody signed in is no other account: its owner may be back, and a sign-out says so itself ([forget]).
        held.update { if (now == null || it.owner == now) it else Held(now, emptyMap()) }
        return held.value.takeIf { now != null && now == account && it.owner == now }?.drafts
    }
}
