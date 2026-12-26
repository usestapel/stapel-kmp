package stapel.chat

/**
 * What the signed-in account would lose by signing out ([StapelChat.unsent]).
 *
 * @property accountId whose it is; null while nobody is signed in (then there is nothing).
 * @property messages messages in its outbox, in every conversation and workspace: being sent, waiting for the network, or
 *   refused and kept for another try.
 * @property refused those of [messages] that wait for the person: they are not sent again by themselves.
 * @property hasDraft a composer of a conversation it opened since the app started holds text that was not sent. Pictures
 *   and recordings attached there are not looked at.
 */
public data class ChatUnsent(
    val accountId: String?,
    val messages: Int,
    val refused: Int,
    val hasDraft: Boolean,
) {
    /** Nothing would be lost. */
    val isEmpty: Boolean get() = messages == 0 && !hasDraft
}
