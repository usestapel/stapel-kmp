package stapel.chat

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.CreateConversationRequest
import stapel.chat.api.model.CreateConversationRequestKind
import stapel.result.StapelResult

/**
 * Opens the direct conversation with a person. Calls for one person made while a request runs share it,
 * so a double tap, a deep link and a picker asking together get one answer from one request; the server
 * keeps one conversation per pair, so calls from other devices end in the same one too.
 */
internal class DirectConversations(private val chat: StapelChat) {
    private val lock = Mutex()
    private val running = HashMap<String, Deferred<StapelResult<ConversationResponse, ChatApiError>>>()

    suspend fun open(userId: String): StapelResult<ConversationResponse, ChatApiError> {
        chat.inbox.heldDirect(userId)?.let { return StapelResult.Ok(it) }
        val key = listOf(chat.config.viewer(), chat.config.workspace(), userId).joinToString("\u0000")
        val request = lock.withLock {
            running.getOrPut(key) {
                chat.deps.scope.async {
                    try {
                        create(userId)
                    } finally {
                        withContext(NonCancellable) { lock.withLock { running.remove(key) } }
                    }
                }
            }
        }
        return request.await()
    }

    private suspend fun create(userId: String): StapelResult<ConversationResponse, ChatApiError> {
        val request = CreateConversationRequest(kind = CreateConversationRequestKind.Direct, participantIds = listOf(userId))
        return when (val r = chat.deps.api.createConversations(request)) {
            is StapelResult.Ok -> {
                // The list learns of the conversation now, not with its first message.
                chat.deps.scope.launch { chat.inbox.refresh() }
                StapelResult.Ok(r.value)
            }
            is StapelResult.Err -> StapelResult.Err(r.error)
        }
    }
}
