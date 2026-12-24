package stapel.chat

/** An unsent message: its text and the message it answers. */
internal data class ChatDraft(val text: String, val replyTo: String? = null)

/**
 * The unsent message of each conversation, for as long as the app runs: a thread opened again shows what
 * was being written when it was left. Memory only, nothing is stored. A draft belongs to the account that
 * wrote it: only that account, and only while it is the signed-in [viewer], reads or writes it; another one
 * starts without any.
 */
internal class ChatDrafts(private val viewer: () -> String?) {
    private var owner: String? = null
    private val held = HashMap<String, ChatDraft>()

    /** What [account] was writing in [conversationId]; null when nothing, or when it is not signed in. */
    operator fun get(account: String?, conversationId: String): ChatDraft? = of(account)?.get(conversationId)

    /** Keeps [draft] of [account] for [conversationId]; one with no text and no reply target removes what is kept. */
    operator fun set(account: String?, conversationId: String, draft: ChatDraft) {
        val drafts = of(account) ?: return
        if (draft.text.isBlank() && draft.replyTo == null) drafts.remove(conversationId) else drafts[conversationId] = draft
    }

    fun drop(conversationId: String) {
        held.remove(conversationId)
    }

    private fun of(account: String?): HashMap<String, ChatDraft>? {
        val now = viewer()
        if (now != owner) {
            held.clear()
            owner = now
        }
        return held.takeIf { now != null && now == account }
    }
}
