package stapel.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.audio.engine.AudioPurpose
import stapel.runtime.AppPhase
import stapel.testing.FakeAppLifecycle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerTest {
    private class Rig(scope: TestScope) : TestRig {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val focus = FakeFocus()
        val lifecycle = FakeAppLifecycle(AppPhase.Foreground)
        val factory = FakePlayerFactory()
        val directory = tempDirectory()
        val fileA = "$directory/a.m4a".also { writeFile(it, byteArrayOf(1)) }
        val fileB = "$directory/b.m4a".also { writeFile(it, byteArrayOf(2)) }
        val fetcher = FakeFetcher(mapOf("https://api.example.test/media/v.m4a" to fileA))
        val coordinator = AudioCoordinator(focus, lifecycle, dispatcher)
        val players = EngineAudioPlayers(factory, fetcher, coordinator, dispatcher)
        val a = AudioSource.File(fileA)
        val b = AudioSource.File(fileB)
        private val created = mutableListOf<AudioPlayer>()

        fun player(): AudioPlayer = players.create().also { created += it }

        override fun close() {
            created.forEach { it.close() }
            coordinator.close()
        }
    }

    @Test
    fun playsToTheEndAndReleasesEverything() = audioTest({ Rig(it) }) { rig ->
        val player = rig.player()
        assertEquals(PlaybackState.Idle, player.state.value)
        player.play(rig.a)
        runCurrent()
        assertEquals(PlaybackState.Playing(rig.a, 0.seconds, 10.seconds), player.state.value)
        assertEquals(AudioPurpose.Playback, rig.focus.held)
        val engine = rig.factory.opened.single()
        assertTrue(engine.playing)
        engine.position = 1.5.seconds
        advanceTimeBy(100.milliseconds)
        runCurrent()
        assertEquals(PlaybackState.Playing(rig.a, 1.5.seconds, 10.seconds), player.state.value, "the position ticks")
        engine.complete()
        runCurrent()
        assertEquals(PlaybackState.Ended(rig.a, 10.seconds), player.state.value)
        assertTrue(engine.released, "the platform player is released at the end")
        assertNull(rig.focus.held, "the session is given back when idle")
        player.play(rig.a)
        runCurrent()
        assertIs<PlaybackState.Playing>(player.state.value, "an ended source starts over")
        assertEquals(2, rig.factory.opened.size)
        assertTrue(rig.factory.opened[1].seeks.isEmpty(), "from the start")
        player.close()
        runCurrent()
        assertTrue(rig.factory.live.isEmpty())
        assertNull(rig.focus.held)
    }

    @Test
    fun onlyOnePlayerSoundsAtATime() = audioTest({ Rig(it) }) { rig ->
        val first = rig.player()
        val second = rig.player()
        first.play(rig.a)
        runCurrent()
        rig.factory.opened.single().position = 3.seconds
        second.play(rig.b)
        runCurrent()
        assertEquals(PlaybackState.Paused(rig.a, 3.seconds, 10.seconds), first.state.value, "starting one pauses the other")
        assertIs<PlaybackState.Playing>(second.state.value)
        assertEquals(1, rig.factory.live.size, "the paused player released its platform player")
        assertEquals(rig.fileB, rig.factory.live.single().path)
        assertEquals(listOf("acquire Playback"), rig.focus.log, "the session stays held across the hand-over")
        first.play(rig.a)
        runCurrent()
        assertIs<PlaybackState.Paused>(second.state.value)
        val reopened = rig.factory.live.single()
        assertEquals(rig.fileA, reopened.path)
        assertEquals(listOf(3.seconds), reopened.seeks, "resumes where it was paused")
        assertEquals(listOf(true), rig.factory.opened.filter { it.playing }.map { it.playing })
        first.close()
        second.close()
        runCurrent()
    }

    @Test
    fun aUserPauseKeepsThePlatformPlayerUntilAnotherPlays() = audioTest({ Rig(it) }) { rig ->
        val first = rig.player()
        val second = rig.player()
        first.play(rig.a)
        runCurrent()
        first.pause()
        runCurrent()
        assertIs<PlaybackState.Paused>(first.state.value)
        assertEquals(1, rig.factory.live.size)
        assertNull(rig.focus.held, "nobody sounds: the session is released")
        first.play(rig.a)
        runCurrent()
        assertEquals(1, rig.factory.opened.size, "resume reuses the open player")
        first.pause()
        runCurrent()
        second.play(rig.b)
        runCurrent()
        assertEquals(1, rig.factory.live.size, "at most one platform player is open")
        first.close()
        second.close()
        runCurrent()
    }

    @Test
    fun seekClampsAndAnEndedPlayerBecomesPaused() = audioTest({ Rig(it) }) { rig ->
        val player = rig.player()
        player.play(rig.a)
        runCurrent()
        player.seekTo(42.seconds)
        runCurrent()
        assertEquals(PlaybackState.Playing(rig.a, 10.seconds, 10.seconds), player.state.value)
        player.seekTo((-1).seconds)
        runCurrent()
        assertEquals(0.seconds, rig.factory.opened.single().seeks.last())
        rig.factory.opened.single().complete()
        runCurrent()
        player.seekTo(4.seconds)
        runCurrent()
        assertEquals(PlaybackState.Paused(rig.a, 4.seconds, 10.seconds), player.state.value)
        player.play(rig.a)
        runCurrent()
        assertEquals(listOf(4.seconds), rig.factory.opened[1].seeks)
        player.close()
        runCurrent()
    }

    @Test
    fun speedAppliesNowAndToLaterSources() = audioTest({ Rig(it) }) { rig ->
        val player = rig.player()
        assertTrue(rig.players.speedSupported)
        player.play(rig.a)
        runCurrent()
        player.setSpeed(PlaybackSpeed.Twice)
        runCurrent()
        assertEquals(2f, rig.factory.opened.single().speed)
        assertEquals(PlaybackSpeed.Twice, player.speed.value)
        player.play(rig.b)
        runCurrent()
        assertEquals(2f, rig.factory.opened.last().speed)
        assertEquals(PlaybackSpeed.Normal, PlaybackSpeed.Twice.next())
        assertEquals(PlaybackSpeed.OneAndHalf, PlaybackSpeed.Normal.next())
        player.close()
        runCurrent()
    }

    @Test
    fun urlsAreFetchedFirst() = audioTest({ Rig(it) }) { rig ->
        val player = rig.player()
        val url = AudioSource.Url("https://api.example.test/media/v.m4a")
        player.play(url)
        assertEquals(PlaybackState.Idle, player.state.value, "calls take effect on the player's context")
        runCurrent()
        assertIs<PlaybackState.Playing>(player.state.value)
        assertEquals(rig.fileA, rig.factory.opened.single().path)
        val missing = AudioSource.Url("https://api.example.test/media/gone.m4a")
        player.play(missing)
        runCurrent()
        assertEquals(PlaybackState.Failed(missing, AudioFailure.Http(404)), player.state.value)
        assertTrue(rig.factory.live.isEmpty())
        assertNull(rig.focus.held)
        player.close()
        runCurrent()
    }

    @Test
    fun failuresAreStates() = audioTest({ Rig(it) }) { rig ->
        val player = rig.player()
        val nowhere = AudioSource.File("${rig.directory}/nowhere.m4a")
        player.play(nowhere)
        runCurrent()
        assertIs<AudioFailure.Io>(assertIs<PlaybackState.Failed>(player.state.value).failure)
        rig.factory.failWith = AudioFailure.Unsupported("m4a")
        player.play(rig.a)
        runCurrent()
        assertEquals(PlaybackState.Failed(rig.a, AudioFailure.Unsupported("m4a")), player.state.value)
        assertNull(rig.focus.held)
        rig.factory.failWith = null
        player.play(rig.a)
        runCurrent()
        rig.factory.live.single().fail(AudioFailure.Platform("decoder"))
        runCurrent()
        assertEquals(PlaybackState.Failed(rig.a, AudioFailure.Platform("decoder")), player.state.value)
        assertTrue(rig.factory.live.isEmpty())
        rig.focus.refuse = true
        player.play(rig.b)
        runCurrent()
        assertEquals(PlaybackState.Failed(rig.b, AudioFailure.Busy), player.state.value, "a refused session (a call) fails the play")
        player.close()
        runCurrent()
    }

    @Test
    fun interruptionsPause() = audioTest({ Rig(it) }) { rig ->
        runCurrent()
        val player = rig.player()
        player.play(rig.a)
        runCurrent()
        rig.focus.lose(Interruption.FocusLost)
        runCurrent()
        assertIs<PlaybackState.Paused>(player.state.value)
        assertNull(rig.focus.held)
        player.play(rig.a)
        runCurrent()
        rig.focus.lose(Interruption.OutputRemoved)
        runCurrent()
        assertIs<PlaybackState.Paused>(player.state.value, "headphones unplugged pause")
        player.play(rig.a)
        runCurrent()
        rig.lifecycle.set(AppPhase.Background)
        runCurrent()
        assertIs<PlaybackState.Paused>(player.state.value, "background pauses")
        assertFalse(rig.factory.live.single().playing)
        player.close()
        runCurrent()
    }

    @Test
    fun aClosedPlayerIgnoresCalls() = audioTest({ Rig(it) }) { rig ->
        val player = rig.player()
        player.close()
        runCurrent()
        player.play(rig.a)
        runCurrent()
        assertEquals(PlaybackState.Idle, player.state.value)
        assertTrue(rig.factory.opened.isEmpty())
    }

    @Test
    fun noneIsNotAvailable() {
        assertFalse(AudioPlayers.None.available)
        val player = AudioPlayers.None.create()
        player.play(AudioSource.File("x"))
        assertIs<PlaybackState.Failed>(player.state.value)
        player.close()
    }
}
