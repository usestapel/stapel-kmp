package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.chat.api.ChatOperations
import stapel.realtime.RealtimeRefusal
import stapel.realtime.StreamState
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** A row's `socket_path` is server data: only a path on the chat's own host opens a socket. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocketPathTest {
    @Test
    fun anAbsoluteSocketPathIsRefusedWithoutAHandshakeOrAFallback() = runTest {
        for (path in listOf("wss://evil.example/ws/chat/c1", "wss://api.test/ws/chat/c1", "//evil.example/ws/chat/c1")) {
            val f = Fixture(this)
            f.signIn()
            f.api.on(ChatOperations.getConversations.id) { FakeAnswer.Value(conversation().copy(socketPath = path)) }
            f.api.on(ChatOperations.listConversationsMessages.id) { FakeAnswer.Value(page()) }
            val thread = f.chat.thread(CONV)
            assertIs<StapelResult.Ok<Unit>>(thread.open(), "the history still opens")
            runCurrent()
            val stream = thread.state.value.stream
            assertEquals(StreamState.Refused to RealtimeRefusal.ForeignOrigin, stream?.state to stream?.refusal, path)
            assertNull(f.server.pendingConnection(), "a socket opened for $path")
            thread.close()
        }
    }
}
