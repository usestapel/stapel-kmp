package stapel.audio.platform

import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.Interruption
import stapel.audio.MicPermission
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineOpen
import stapel.runtime.PlatformContext
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The Android half on the JVM under Robolectric. `MediaRecorder`, `MediaPlayer` and `AudioManager` are
 * shadows here: these tests prove what this module asks of the framework (encoder settings, focus
 * requests and their release, the listener wiring, the permission flow), not that a device encodes or
 * sounds — no audio is produced or captured.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidAudioTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun theRecorderAsksForAacInMpeg4At44kMono96kbps() {
        val engine = MediaRecorderEngine(app)
        assertEquals(AudioFileFormat.M4aAac, engine.format)
        val path = File(app.cacheDir, "voice.m4a").path
        assertNull(engine.startNow(path))
        val recorder = assertNotNull(recorderOf(engine))
        val shadow = shadowOf(recorder)
        assertEquals(MediaRecorder.AudioSource.MIC, shadow.audioSource)
        assertEquals(MediaRecorder.OutputFormat.MPEG_4, shadow.outputFormat)
        assertEquals(MediaRecorder.AudioEncoder.AAC, shadow.audioEncoder)
        assertEquals(1, shadow.audioChannels)
        assertEquals(44_100, shadow.audioSamplingRate)
        assertEquals(96_000, shadow.audioEncodingBitRate)
        assertEquals(path, shadow.outputPath)
        assertEquals(org.robolectric.shadows.ShadowMediaRecorder.STATE_RECORDING, shadow.state)
        assertTrue(engine.level() in 0f..1f)
        engine.stopNow()
        assertEquals(org.robolectric.shadows.ShadowMediaRecorder.STATE_RELEASED, shadow.state, "stop releases the recorder")
    }

    private fun recorderOf(engine: MediaRecorderEngine): MediaRecorder? =
        MediaRecorderEngine::class.java.getDeclaredField("recorder").apply { isAccessible = true }.get(engine) as MediaRecorder?

    @Test
    fun focusIsTransientExclusiveForRecordingAndAnyLossInterrupts() {
        val manager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val lost = mutableListOf<Interruption>()
        val lease = assertNotNull(AndroidAudioFocus(app).acquire(AudioPurpose.Recording) { lost += it })
        val request = assertNotNull(shadowOf(manager).lastAudioFocusRequest)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, request.durationHint)
        assertTrue(request.audioFocusRequest.willPauseWhenDucked())
        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(Interruption.FocusLost), lost, "a call takes transient focus; a regain is not a loss")
        lease.release()
        assertEquals(request.audioFocusRequest, shadowOf(manager).lastAbandonedAudioFocusRequest)
    }

    @Test
    fun playbackFocusPausesOnBecomingNoisyAndCanBeRefused() {
        val manager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val lost = mutableListOf<Interruption>()
        val lease = assertNotNull(AndroidAudioFocus(app).acquire(AudioPurpose.Playback) { lost += it })
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, shadowOf(manager).lastAudioFocusRequest.durationHint)
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(Interruption.OutputRemoved), lost)
        lease.release()
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, lost.size, "released: the receiver is gone")

        shadowOf(manager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertNull(AndroidAudioFocus(app).acquire(AudioPurpose.Playback) { }, "refused during a call")
    }

    @Test
    fun theMediaPlayerEngineDrivesPlaybackAndReportsTheEnd() {
        val path = File(app.cacheDir, "message.m4a").apply { writeBytes(ByteArray(16)) }.path
        ShadowMediaPlayer.addMediaInfo(org.robolectric.shadows.util.DataSource.toDataSource(path), ShadowMediaPlayer.MediaInfo(2_000, 0))
        var completed = 0
        val failures = mutableListOf<AudioFailure>()
        val events = object : PlayerEngineEvents {
            override fun completed() {
                completed++
            }

            override fun failed(failure: AudioFailure) {
                failures += failure
            }
        }
        val engine = assertIs<PlayerEngineOpen.Opened>(MediaPlayerEngines().openNow(path, events)).engine
        assertEquals(2.seconds, engine.duration)
        assertTrue(engine.setSpeed(1.5f), "a paused player keeps the speed for play")
        engine.play()
        engine.seekTo(500.milliseconds)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(500.milliseconds, engine.position, "the shadow completes a seek on the looper")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_600))
        assertEquals(1, completed, "the completion listener is wired")
        assertTrue(failures.isEmpty())
        engine.release()

        val missing = File(app.cacheDir, "missing.m4a").path
        ShadowMediaPlayer.addException(org.robolectric.shadows.util.DataSource.toDataSource(missing), java.io.IOException("unsupported"))
        assertIs<AudioFailure.Unsupported>(assertIs<PlayerEngineOpen.Failed>(MediaPlayerEngines().openNow(missing, events)).failure)
    }

    @Test
    fun thePermissionIsDataAndThePromptIsThePermissionsLayers() = runBlocking(Dispatchers.Unconfined) {
        val dispatchers = object : stapel.runtime.StapelDispatchers {
            override val main = Dispatchers.Unconfined
            override val default = Dispatchers.Unconfined
            override val io = Dispatchers.Unconfined
        }
        // A library's host test does not merge its manifest into the test package: declare what an app's merged manifest has.
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).requestedPermissions = arrayOf(Manifest.permission.RECORD_AUDIO)
        val access = PermissionsMicrophoneAccess(microphonePermissions(PlatformContext(app), dispatchers))
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(MicPermission.CanAsk, access.status(), "never asked")
        assertEquals(MicPermission.CanAsk, access.request(), "no activity on screen: no prompt")

        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { access.request() }
        val started = assertNotNull(shadowOf(host).nextStartedActivity)
        assertEquals("stapel.permissions.platform.StapelPermissionActivity", started.component?.className, "one prompt mechanism: the layer's activity")
        val prompt = Robolectric.buildActivity(Class.forName(started.component!!.className).asSubclass(Activity::class.java), started).create().get()
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), shadowOf(prompt).lastRequestedPermission.requestedPermissions.toList())
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        prompt.onRequestPermissionsResult(0x5350, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(0))
        assertEquals(MicPermission.Granted, answer.await())

        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(MicPermission.CanAsk, access.status(), "revoked in the settings: the app may ask again")
        for ((rationale, expected) in listOf(true to MicPermission.CanAsk, false to MicPermission.DeniedPermanently)) {
            val again = async(start = CoroutineStart.UNDISPATCHED) { access.request() }
            val next = generateSequence { shadowOf(host).nextStartedActivity }.first { it.component?.className == started.component?.className }
            val second = Robolectric.buildActivity(Class.forName(next.component!!.className).asSubclass(Activity::class.java), next).create().get()
            shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO, rationale)
            second.onRequestPermissionsResult(0x5350, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(-1))
            assertEquals(expected, again.await(), "refused with rationale=$rationale")
        }
        assertEquals(MicPermission.DeniedPermanently, access.status(), "remembered: send the person to the settings")
    }

    /** An app that removed RECORD_AUDIO from its merged manifest: this package declares none. */
    @Test
    fun aMessagePlaysInAnAppWithoutTheMicrophonePermission() {
        assertTrue(Manifest.permission.RECORD_AUDIO !in app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty())
        val dispatchers = object : stapel.runtime.StapelDispatchers {
            override val main = Dispatchers.Unconfined
            override val default = Dispatchers.Unconfined
            override val io = Dispatchers.Unconfined
        }
        val audio = PlatformAudio(
            PlatformContext(app), stapel.testing.FakeAppLifecycle(), kotlin.time.Clock.System,
            stapel.runtime.IdGenerator { "id" }, dispatchers,
        )
        try {
            val stored = runBlocking { audio.storage.create("received.m4a").also { audio.storage.write(it, ByteArray(16)) } }
            val path = File(audioDirectories(PlatformContext(app)).recordings, stored.id).path
            ShadowMediaPlayer.addMediaInfo(org.robolectric.shadows.util.DataSource.toDataSource(path), ShadowMediaPlayer.MediaInfo(2_000, 0))
            val player = audio.players.create()
            player.play(stapel.audio.AudioSource.Stored(stored))
            shadowOf(Looper.getMainLooper()).idle()
            assertIs<stapel.audio.PlaybackState.Playing>(player.state.value)
            player.close()
            assertEquals(MicPermission.Unsupported, runBlocking { audio.recorder.permission() }, "and nothing prompts")
        } finally {
            audio.close()
        }
    }

    @Test
    fun theDirectoriesAreTheAppsOwn() {
        val dirs = audioDirectories(PlatformContext(app))
        assertTrue(dirs.recordings.startsWith(app.noBackupFilesDir.path))
        assertTrue(dirs.downloads.startsWith(app.cacheDir.path))
    }
}
