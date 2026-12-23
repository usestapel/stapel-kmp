package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.internal.ChatSpecs
import stapel.chat.thread.ChatThread
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.ServerFrames
import stapel.runtime.AppPhase
import stapel.testing.FakeAnswer
import stapel.wire.KeyPattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** "This thread is on my screen": announced every four seconds while true, taken back the moment it is not. */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewingTest {
    private suspend fun TestScope.open(fx: Fixture, lease: Int = 10, row: ConversationResponse = conversation()): Pair<ChatThread, FakeConnection> {
        fx.signIn()
        fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(lease = lease)) }
        fx.api.on(Ops.GET) { FakeAnswer.Value(row) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        return thread to connect(fx)
    }

    private suspend fun TestScope.connect(fx: Fixture): FakeConnection {
        val c = fx.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.welcome(STREAM, 0))
        c.push(ServerFrames.replayDone(STREAM, 0))
        runCurrent()
        return c
    }

    /** The `viewing` frames sent since the last look. */
    private fun FakeConnection.viewing(): List<Boolean> =
        generateSequence { pendingFrame() }.filter { it.type == "viewing" }.map { it.payload.getValue("active").jsonPrimitive.boolean }.toList()

    private fun TestScope.wait(seconds: Int) {
        advanceTimeBy(seconds.seconds)
        runCurrent()
    }

    @Test
    fun aThreadOnScreenIsAnnouncedEveryFourSecondsAndTakenBackWhenItLeavesTheScreen() = runTest {
        val (thread, c) = open(Fixture(this))
        wait(9)
        assertEquals(emptyList(), c.viewing(), "open is not on screen")
        thread.setViewing(true)
        runCurrent()
        assertEquals(listOf(true), c.viewing(), "at once")
        wait(3)
        assertEquals(emptyList(), c.viewing())
        wait(1)
        assertEquals(listOf(true), c.viewing())
        wait(8)
        assertEquals(listOf(true, true), c.viewing())
        thread.setViewing(false)
        runCurrent()
        assertEquals(listOf(false), c.viewing())
        wait(20)
        assertEquals(emptyList(), c.viewing(), "silent once released")
    }

    @Test
    fun theBackgroundReleasesItAndTheForegroundAnnouncesItAgain() = runTest {
        val fx = Fixture(this)
        val (thread, c) = open(fx)
        thread.setViewing(true)
        runCurrent()
        c.viewing()
        fx.lifecycle.set(AppPhase.Background)
        runCurrent()
        assertEquals(listOf(false), c.viewing())
        wait(20)
        assertEquals(emptyList(), c.viewing())
        fx.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        assertEquals(listOf(true), c.viewing())
    }

    @Test
    fun aDroppedSocketStopsItAndTheNextOneIsToldAtOnce() = runTest {
        val fx = Fixture(this)
        val (thread, c) = open(fx)
        thread.setViewing(true)
        runCurrent()
        c.viewing()
        c.close(1006)
        runCurrent()
        assertEquals(emptyList(), c.viewing())
        val next = connect(fx)
        assertEquals(listOf(true), next.viewing())
    }

    @Test
    fun closingTheThreadReleasesItBeforeTheSocketCloses() = runTest {
        val (thread, c) = open(Fixture(this))
        thread.setViewing(true)
        runCurrent()
        c.viewing()
        thread.close()
        runCurrent()
        assertEquals(listOf(false), c.viewing())
    }

    @Test
    fun twoHandlesOfOneThreadReleaseItWithTheLast() = runTest {
        val fx = Fixture(this)
        val (first, c) = open(fx)
        val second = fx.chat.thread(CONV)
        second.open()
        first.setViewing(true)
        second.setViewing(true)
        runCurrent()
        assertEquals(listOf(true), c.viewing())
        first.close()
        runCurrent()
        assertEquals(emptyList(), c.viewing(), "the other screen still shows it")
        second.setViewing(false)
        runCurrent()
        assertEquals(listOf(false), c.viewing())
    }

    @Test
    fun nothingIsSentWhenTheServerWantsNoneOrTheThreadIsNotDirect() = runTest {
        val (thread, c) = open(Fixture(this), lease = 0)
        thread.setViewing(true)
        wait(9)
        assertEquals(emptyList(), c.viewing())
        val group = Fixture(this)
        val (room, g) = open(group, row = conversation().copy(kind = ConversationResponseKind.Group))
        room.setViewing(true)
        wait(9)
        assertEquals(emptyList(), g.viewing())
    }

    private suspend fun Fixture.leaseBecomes(seconds: Int) {
        api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(lease = seconds)) }
        cache.invalidate(KeyPattern.exact(ChatSpecs.capabilities.key))
    }

    @Test
    fun aLeaseTurnedOffWhileTheThreadIsShownStopsTheFramesAndTurnedOnStartsThem() = runTest {
        val fx = Fixture(this)
        val (thread, c) = open(fx)
        thread.setViewing(true)
        runCurrent()
        assertEquals(listOf(true), c.viewing())
        fx.leaseBecomes(0)
        runCurrent()
        assertEquals(emptyList(), c.viewing(), "nothing more goes to a server that wants none")
        wait(20)
        assertEquals(emptyList(), c.viewing())
        fx.leaseBecomes(10)
        runCurrent()
        assertEquals(listOf(true), c.viewing(), "without showing the thread again")
        wait(4)
        assertEquals(listOf(true), c.viewing())
    }
}
