package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.cache.WipeTarget
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCaller
import stapel.network.SessionCredential
import stapel.realtime.RealtimeRefusal
import stapel.realtime.StreamState
import stapel.realtime.testing.ServerFrames
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** A thread's socket is its account's: none is opened signed out, before the session is known, or as the next account. */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadSocketAccountTest {
    /** The browser's cookies: attached to every handshake, whoever the app thinks is signed in. */
    private class Cookies(var account: String?) : RequestAuthenticator {
        private var generation = 1L
        override val identityChanges = MutableSharedFlow<Unit>()

        suspend fun become(next: String?) {
            account = next
            generation++
            identityChanges.emit(Unit)
        }

        override fun caller(): SessionCaller? = account?.let { SessionCaller(generation, it) }

        override suspend fun accessToken(): String? = null

        override suspend fun credential(): SessionCredential? = account?.let { SessionCredential.Cookies(1, generation, it) }

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable
    }

    private class Bearer(var token: String?, var account: String? = null) : RequestAuthenticator {
        override suspend fun accessToken(): String? = token

        override suspend fun credential(): SessionCredential? = token?.let { SessionCredential.Bearer(it, 1, account) }

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
    }

    private suspend fun TestScope.chat(session: RequestAuthenticator, viewer: String? = ME) = Fixture(this, viewer = viewer, session = session).apply {
        api.on(Ops.GET) { FakeAnswer.Value(conversation(lastSeq = 1)) }
        api.on(Ops.HISTORY) { FakeAnswer.Value(page(rest(1))) }
        signIn()
    }

    private suspend fun TestScope.become(fx: Fixture, session: RequestAuthenticator, next: String?) {
        fx.viewer?.let { fx.cache.wipe(WipeTarget.Account(it, keepLocal = true)) }
        fx.viewer = next
        fx.cache.setAccount(next)
        when (session) {
            is Cookies -> session.become(next)
            is Bearer -> {
                session.token = next?.let { "token-$it" }
                session.account = next
            }
        }
        fx.viewerChanges.emit(Unit)
        runCurrent()
    }

    @Test
    fun aThreadOpenedBeforeTheSessionIsKnownWaitsForIt() = runTest {
        val session = Cookies(null)
        val fx = chat(session, viewer = null)
        val thread = fx.chat.thread(CONV).also { it.open() }
        advanceTimeBy(5.minutes)
        assertEquals(0, fx.server.connections.size, "opened as whoever the cookies are of")
        assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal)
        become(fx, session, ME)
        fx.server.nextConnection().accept().awaitHello()
        thread.close()
    }

    @Test
    fun anOpenThreadsSocketEndsWithItsAccountAndIsNotOpenedAgain() = runTest {
        for (next in listOf(null, PEER)) {
            val session = Cookies(ME)
            val fx = chat(session)
            val thread = fx.chat.thread(CONV).also { it.open() }
            val socket = fx.server.nextConnection().accept().also { it.awaitHello() }
            socket.push(ServerFrames.welcome(STREAM, 1))
            socket.push(ServerFrames.replayDone(STREAM, 1))
            runCurrent()
            assertEquals(StreamState.Live, thread.state.value.stream?.state)
            become(fx, session, next)
            assertTrue(socket.closedByClient, "still open, next: $next")
            fx.chat.reconnect()
            advanceTimeBy(5.minutes)
            assertEquals(1, fx.server.connections.size, "opened again, next: $next")
            assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal, "next: $next")
            thread.close()
        }
    }

    @Test
    fun aThreadStillStartingWhenItsAccountGoesOpensNoSocket() = runTest {
        for (next in listOf(null, PEER)) {
            val session = Cookies(ME)
            val fx = chat(session)
            val answer = fx.hold(Ops.HISTORY)
            val thread = fx.chat.thread(CONV)
            backgroundScope.launch { thread.open() }
            runCurrent()
            become(fx, session, next)
            answer.complete(Unit)
            advanceTimeBy(5.minutes)
            assertEquals(0, fx.server.connections.size, "the former account's thread is opened, next: $next")
            assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal, "next: $next")
            thread.close()
        }
    }

    @Test
    fun aThreadThatOutlivesABearerSessionOpensNoSocket() = runTest {
        val session = Bearer("t1")
        val fx = chat(session)
        val thread = fx.chat.thread(CONV).also { it.open() }
        val socket = fx.server.nextConnection().accept().also { it.awaitHello() }
        session.token = null
        socket.close(null)
        advanceTimeBy(5.minutes)
        assertEquals(1, fx.server.connections.size, "opened again without a credential")
        assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal)
        thread.close()
    }

    @Test
    fun anOpenThreadIsNotReconnectedWithTheNextAccountsBearer() = runTest {
        val session = Bearer("token-$ME", ME)
        val fx = chat(session)
        val thread = fx.chat.thread(CONV).also { it.open() }
        val socket = fx.server.nextConnection().accept().also { it.awaitHello() }
        become(fx, session, PEER)
        socket.close(null)
        advanceTimeBy(5.minutes)
        fx.chat.reconnect()
        advanceTimeBy(5.minutes)
        assertEquals(listOf<String?>("token-$ME"), fx.server.connections.map { it.bearer }, "opened with the next account's token")
        assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal)
        thread.close()
    }

    /** A cached thread is shown whatever its refresh says; the session that ended meanwhile is signed in again under it. */
    @Test
    fun aThreadWhoseSessionEndedWhileItOpenedConnectsOnceItsAccountIsBack() = runTest {
        for (session in listOf(Cookies(ME), Bearer("token-$ME", ME))) {
            val fx = chat(session)
            fx.chat.thread(CONV).also { it.open() }.close()
            runCurrent()
            val before = fx.server.connections.size
            val answer = fx.hold(Ops.GET)
            val thread = fx.chat.thread(CONV)
            backgroundScope.launch { thread.open() }
            runCurrent()
            become(fx, session, null)
            fx.api.on(Ops.GET) { refusal("error.401.not_authenticated", 401) }
            answer.complete(Unit)
            advanceTimeBy(5.minutes)
            assertTrue(thread.state.value.shown, "the cached thread")
            assertEquals(before, fx.server.connections.size, "opened signed out, $session")
            assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal)
            become(fx, session, ME)
            advanceTimeBy(1.minutes)
            assertEquals(before + 1, fx.server.connections.size, "its account is back, $session")
            val socket = fx.server.connections.last().accept().also { it.awaitHello() }
            socket.push(ServerFrames.welcome(STREAM, 1))
            socket.push(ServerFrames.replayDone(STREAM, 1))
            runCurrent()
            assertEquals(StreamState.Live, thread.state.value.stream?.state)
            thread.close()
        }
    }

    @Test
    fun aThreadThatWaitsForItsAccountStopsWaitingWhenItCloses() = runTest {
        for (closed in listOf(true, false)) {
            val session = Cookies(ME)
            val fx = chat(session)
            val answer = fx.hold(Ops.HISTORY)
            val thread = fx.chat.thread(CONV)
            backgroundScope.launch { thread.open() }
            runCurrent()
            become(fx, session, null)
            answer.complete(Unit)
            runCurrent()
            assertEquals(1, fx.viewerChanges.subscriptionCount.value, "waits")
            // Closed, or another account signs in: then it waits on, and connects as nobody.
            if (closed) thread.close() else become(fx, session, PEER)
            runCurrent()
            assertEquals(if (closed) 0 else 1, fx.viewerChanges.subscriptionCount.value)
            become(fx, session, ME)
            advanceTimeBy(5.minutes)
            assertEquals(0, fx.server.connections.size, "closed: $closed")
            assertEquals(0, fx.viewerChanges.subscriptionCount.value, "closed: $closed")
            if (!closed) thread.close()
        }
    }

    @Test
    fun aThreadStartedForNobodyIsNotTheSecondAccounts() = runTest {
        val session = Cookies(null)
        val fx = chat(session, viewer = null)
        val answer = fx.hold(Ops.HISTORY)
        val thread = fx.chat.thread(CONV)
        backgroundScope.launch { thread.open() }
        runCurrent()
        become(fx, session, ME)
        become(fx, session, PEER)
        assertEquals(1, fx.chat.accountChanges.value)
        answer.complete(Unit)
        advanceTimeBy(5.minutes)
        assertEquals(0, fx.server.connections.size, "opened as the account that took over")
        assertEquals(RealtimeRefusal.Session, thread.state.value.stream?.refusal)
        thread.close()
    }

    @Test
    fun theInboxComesBackWithItsAccount() = runTest {
        val session = Cookies(ME)
        val fx = chat(session)
        fx.chat.inbox.start()
        fx.server.nextConnection().accept().awaitHello()
        become(fx, session, null)
        advanceTimeBy(5.minutes)
        assertEquals(1, fx.server.connections.size)
        assertEquals(RealtimeRefusal.Session, fx.chat.inbox.stream.value?.refusal)
        become(fx, session, ME)
        advanceTimeBy(1.minutes)
        assertEquals(2, fx.server.connections.size, "still refused after its account signed in again")
        fx.chat.inbox.stop()
    }
}
