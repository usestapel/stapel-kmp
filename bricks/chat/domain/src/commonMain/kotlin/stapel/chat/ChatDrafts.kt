package stapel.chat

/** An unsent message: its text and the message it answers. */
internal data class ChatDraft(val text: String, val replyTo: String? = null)

/**
 * The unsent message of each conversation, for as long as the app runs: a thread opened again shows what
 * was being written when it was left. Memory only, nothing is stored. Drafts belong to the signed-in
 * account: another [viewer] starts without any.
 */
internal class ChatDrafts(private val viewer: () -> String?) {
    private var owner: String? = null
    private val held = HashMap<String, ChatDraft>()

    operator fun get(conversationId: String): ChatDraft? = own()?.get(conversationId)

    /** Keeps [draft] for [conversationId]; one with no text and no reply target removes what is kept. */
    operator fun set(conversationId: String, draft: ChatDraft) {
        val drafts = own() ?: return
        if (draft.text.isBlank() && draft.replyTo == null) drafts.remove(conversationId) else drafts[conversationId] = draft
    }

    fun drop(conversationId: String) {
        held.remove(conversationId)
    }

    private fun own(): HashMap<String, ChatDraft>? {
        val now = viewer()
        if (now != owner) {
            held.clear()
            owner = now
        }
        return held.takeIf { now != null }
    }
}
