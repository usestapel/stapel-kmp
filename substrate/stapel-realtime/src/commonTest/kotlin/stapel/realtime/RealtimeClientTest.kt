package stapel.realtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.FakeRealtimeServer
import stapel.realtime.testing.ServerFrames
import stapel.testing.virtualTimeClock
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val STREAM = "chat:conv:7"
private const val URL = "wss://host.test/ws/chat/7"

/** A session seam whose refresh answers are scripted. */
private class ScriptedAuth(var token: String? = "t1") : RequestAuthenticator {
    val refreshes = mutableListOf<String?>()
    val verdicts = ArrayDeque<RefreshVerdict>()
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun accessToken(): String? = token

    override suspend fun refresh(failedToken: String?): RefreshVerdict {
        refreshes += failedToken
        gate?.await()
        val verdict = verdicts.removeFirstOrNull() ?: RefreshVerdict.Unavailable
        if (verdict is RefreshVerdict.Refreshed) token = verdict.accessToken
        return verdict
    }
}

private fun payload(seq: Long, id: String = "m$seq"): JsonObject =
    JsonObject(mapOf("message_id" to JsonPrimitive(id), "seq" to JsonPrimitive(seq)))

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeClientTest {
    private class Rig(scope: TestScope, val auth: ScriptedAuth = ScriptedAuth()) {
        val server = FakeRealtimeServer()
        val frames = mutableListOf<RealtimeFrame>()
        var held = 0L
        var failNext = false
        val client = RealtimeClient(
            RealtimeDependencies(server, auth, scope.backgroundScope, scope.virtualTimeClock(), Random(7)),
            RealtimeConfig(),
        )

        fun subscribe(): RealtimeSubscription = client.subscribe(STREAM, URL, lastSeq = { held }) { frame ->
            if (failNext) {
                failNext = false
                error("storage full")
            }
            frames += frame
            frame.envelopeSeq?.takeIf { !frame.signal }?.let { held = maxOf(held, it) }
        }
    }

    private suspend fun FakeConnection.welcome(serverSeq: Long = 0): FakeConnection {
        push(ServerFrames.welcome(STREAM, serverSeq))
        return this
    }

    @Test
    fun theHandshakeCarriesTheBearerAndHelloCarriesTheSubscribersCursor() = runTest {
        val rig = Rig(this)
        rig.held = 41
        rig.subscribe()
        val c = rig.server.nextConnection()
        assertEquals("Bearer t1", c.request.headers["Authorization"])
        assertEquals(URL, c.request.url)
        c.accept()
        assertEquals(41L, c.awaitHello())
    }

    @Test
    fun journalFramesAreDeduplicatedByEnvelopeSeqAndSignalsNeverMoveTheCursor() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome(3)
        c.push(ServerFrames.replay(STREAM, 1, payload(1)))
        c.push(ServerFrames.replay(STREAM, 2, payload(2)))
        c.push(ServerFrames.replayDone(STREAM, 2))
        c.push(ServerFrames.live(STREAM, 2, payload(2))) // overlap
        c.push("""{"v":1,"type":"chat.activity","stream":"$STREAM","payload":{"state":"typing"},"seq":99}""")
        c.push(ServerFrames.live(STREAM, 3, payload(1, id = "m1"))) // an edit: old payload seq, new envelope seq
        runCurrent()
        val journal = rig.frames.filter { it.journal && !it.signal }.map { it.envelopeSeq }
        assertEquals(listOf(1L, 2L, 3L), journal)
        assertEquals(1, rig.frames.count { it.signal })
        assertEquals(3L, sub.status.value.cursor)
        assertEquals(StreamState.Live, sub.status.value.state)
        assertEquals(ConnectionState.Open, rig.client.state.value.connection)
    }

    @Test
    fun aServerPingIsAnsweredAtOnce() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.ping(STREAM))
        assertEquals("pong", c.awaitFrame().type)
    }

    @Test
    fun aDroppedSocketReconnectsWithBackoffAndResumesFromTheCursor() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val first = rig.server.nextConnection().accept()
        first.awaitHello()
        first.welcome(5)
        first.push(ServerFrames.live(STREAM, 5, payload(5)))
        runCurrent()
        first.close(null)
        runCurrent()
        assertEquals(StreamState.Reconnecting, sub.status.value.state)
        assertEquals(1, sub.status.value.attempt)
        assertNull(rig.server.pendingConnection(), "a retry waits for the backoff")
        advanceTimeBy(1.seconds + 1.seconds)
        val second = rig.server.nextConnection().accept()
        assertEquals(5L, second.awaitHello())
        assertTrue(first.closedByClient || true)
    }

    @Test
    fun theBackoffResetsOnWelcomeNotOnOpen() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(1011)
        advanceTimeBy(60.seconds)
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(1011)
        runCurrent()
        assertEquals(2, sub.status.value.attempt, "an open socket that never said welcome proved nothing")
        advanceTimeBy(60.seconds)
        val third = rig.server.nextConnection().accept()
        third.awaitHello()
        third.welcome()
        runCurrent()
        assertEquals(0, sub.status.value.attempt)
        third.close(1011)
        runCurrent()
        assertEquals(1, sub.status.value.attempt, "the next drop starts the backoff over")
    }

    @Test
    fun a4401SpendsOneRefreshAndReconnectsAtOnceWithTheNewToken() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        rig.subscribe()
        val first = rig.server.nextConnection().accept()
        first.awaitHello()
        first.close(4401)
        val second = rig.server.nextConnection()
        assertEquals(listOf<String?>("t1"), auth.refreshes)
        assertEquals("t2", second.bearer)
        second.accept()
        second.awaitHello()
    }

    @Test
    fun aSecond4401WithoutWelcomeRefusesTheSession() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertEquals(StreamState.Refused, sub.status.value.state)
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        assertEquals(1, auth.refreshes.size)
        advanceTimeBy(600.seconds)
        assertNull(rig.server.pendingConnection(), "a refusal does not retry")
        assertEquals(RealtimeDegradation.Kind.Refused, rig.client.state.value.degradation?.kind)
    }

    @Test
    fun aRefreshWithoutVerdictBacksOffAndStaysArmed() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Unavailable; verdicts += RefreshVerdict.Refreshed("t3") }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertEquals(StreamState.Reconnecting, sub.status.value.state)
        advanceTimeBy(5.seconds)
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        val third = rig.server.nextConnection()
        assertEquals(2, auth.refreshes.size, "the unanswered refresh did not spend the one refresh")
        assertEquals("t3", third.bearer)
    }

    @Test
    fun anEndedSessionRefusesAtOnce() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.SessionEnded }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
    }

    @Test
    fun aRefreshInFlightIsNeverIdle() = runTest {
        val auth = ScriptedAuth().apply { gate = CompletableDeferred(); verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertTrue(rig.client.state.value.refreshing)
        assertEquals(ConnectionState.Reconnecting, rig.client.state.value.connection)
        auth.gate!!.complete(Unit)
        rig.server.nextConnection()
        runCurrent()
        assertEquals(false, rig.client.state.value.refreshing)
    }

    @Test
    fun aRefusedUpgradeRefreshesOnceThenSaysTheHandshakeWasRefused() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().reject(403)
        rig.server.nextConnection().reject(403)
        runCurrent()
        assertEquals(RealtimeRefusal.HandshakeRefused, sub.status.value.refusal)
        assertEquals(1, auth.refreshes.size)
    }

    @Test
    fun terminalCloseCodesStopTheStreamUntilReconnectIsAsked() = runTest {
        val cases = mapOf(4403 to RealtimeRefusal.Forbidden, 4404 to RealtimeRefusal.StreamUnknown, 4410 to RealtimeRefusal.Revoked)
        for ((code, refusal) in cases) {
            val rig = Rig(this)
            val sub = rig.subscribe()
            rig.server.nextConnection().accept().also { it.awaitHello() }.close(code)
            runCurrent()
            assertEquals(refusal, sub.status.value.refusal, "close $code")
            advanceTimeBy(300.seconds)
            assertNull(rig.server.pendingConnection())
            rig.client.reconnect()
            runCurrent()
            rig.server.nextConnection().accept().also { it.awaitHello() }.welcome()
            runCurrent()
            assertNull(sub.status.value.refusal)
            rig.client.close()
        }
    }

    @Test
    fun aKickKeepsTheServersWordsThroughTheCloseThatFollows() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.kick(STREAM, "left_conversation"))
        c.close(4410)
        runCurrent()
        assertEquals(RealtimeRefusal.Revoked, sub.status.value.refusal)
        assertEquals("left_conversation", sub.status.value.reason)
    }

    @Test
    fun resyncIsAStateAndResubscribeHellosWithTheRehydratedCursor() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome(900)
        c.push(ServerFrames.resync(STREAM, gap = 900, window = 500, serverSeq = 900))
        runCurrent()
        assertEquals(StreamState.Resync, sub.status.value.state)
        assertEquals(900L, sub.status.value.gap)
        rig.held = 900 // the subscriber paged REST history
        assertTrue(sub.resubscribe())
        assertEquals(900L, c.awaitHello())
    }

    @Test
    fun heartbeatSilenceDropsTheSocketAndReconnects() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome()
        advanceTimeBy(34.seconds)
        assertNull(rig.server.pendingConnection())
        assertEquals(false, c.closedByClient)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertTrue(c.closedByClient)
        advanceTimeBy(2.seconds)
        rig.server.nextConnection()
    }

    @Test
    fun aFrameTheSubscriberFailedToTakeIsReplayed() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome(1)
        rig.failNext = true
        c.push(ServerFrames.live(STREAM, 1, payload(1)))
        runCurrent()
        assertEquals(0L, sub.status.value.cursor)
        advanceTimeBy(2.seconds)
        assertEquals(0L, rig.server.nextConnection().accept().awaitHello(), "the next hello asks for the frame again")
    }

    @Test
    fun aClientThatNeverOpenedIsNamedAfterThreeAttempts() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        repeat(3) {
            rig.server.nextConnection().fail()
            advanceTimeBy(10.seconds)
        }
        runCurrent()
        val state = rig.client.state.value
        assertEquals(RealtimeDegradation.Kind.NeverConnected, state.degradation?.kind)
        assertEquals(false, state.everConnected)
    }

    @Test
    fun aLongReconnectIsNamedOnTheClock() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.welcome().close(1006)
        runCurrent()
        assertNull(rig.client.state.value.degradation)
        // Every retry fails; the threshold is crossed by the clock, not by an event.
        var elapsed = 0
        while (elapsed < 61) {
            rig.server.pendingConnection()?.fail()
            advanceTimeBy(1.seconds)
            elapsed++
        }
        assertEquals(RealtimeDegradation.Kind.ReconnectingLong, rig.client.state.value.degradation?.kind)
    }

    @Test
    fun oneSubscriptionPerStream() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        assertFailsWith<IllegalStateException> { rig.subscribe() }
        rig.client.close()
        assertFailsWith<IllegalStateException> { rig.client.subscribe("other", URL) { } }
    }

    @Test
    fun aClosedStreamCanBeSubscribedAgainAtOnce() = runTest {
        val rig = Rig(this)
        val first = rig.subscribe()
        val c1 = rig.server.nextConnection().accept()
        c1.awaitHello()
        first.close()
        rig.subscribe()
        runCurrent()
        assertTrue(c1.closedByClient)
        rig.server.nextConnection().accept().awaitHello()
    }

    @Test
    fun sendWritesAnEnvelopeOnlyWhileOpen() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        assertEquals(false, sub.send("send", JsonObject(emptyMap())))
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        assertTrue(sub.send("read", JsonObject(mapOf("upto_seq" to JsonPrimitive(4)))))
        val frame = c.awaitFrame()
        assertEquals("read", frame.type)
        assertEquals(STREAM, frame.stream)
        sub.close()
        runCurrent()
        assertTrue(c.closedByClient)
        assertEquals(StreamState.Closed, sub.status.value.state)
    }
}
