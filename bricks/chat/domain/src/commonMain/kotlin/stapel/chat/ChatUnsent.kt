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
 * @property known false when nobody can say what the outbox holds: it is not read yet, could not be read, or nobody is
 *   signed in. The counts are then 0 and mean nothing.
 */
public data class ChatUnsent(
    val accountId: String?,
    val messages: Int,
    val refused: Int,
    val hasDraft: Boolean,
    val known: Boolean = true,
) {
    /** Nothing would be lost, and that is known: ask the person whenever this is false. */
    val isEmpty: Boolean get() = known && messages == 0 && !hasDraft
}
