package stapel.chat.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.audio.AudioRecorder
import stapel.audio.AudioStorage
import stapel.audio.StartOutcome
import stapel.chat.ui.di.ChatBrick
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Notes where it is asked to record. */
private class PlacedRecorder(private val inner: FakeRecorder = FakeRecorder()) : AudioRecorder by inner {
    val places = mutableListOf<String?>()

    override suspend fun start(): StartOutcome {
        places += null
        return inner.start()
    }

    override suspend fun startIn(storage: AudioStorage): StartOutcome {
        places += storage.create("v.m4a").id
        return inner.start()
    }
}

/** `ChatBrick` over a graph with a storage for recordings: a voice message is recorded where a sign-out or a revocation finds it. */
@OptIn(ExperimentalTestApi::class)
class VoicePlaceTest {
    private var host: ChatHost? = null

    @AfterTest
    fun tearDown() {
        host?.close()
    }

    @Test
    fun aVoiceMessageIsRecordedIntoThePlaceOfItsConversation() = runComposeUiTest {
        val recorder = PlacedRecorder()
        val h = ChatHost(this, brick = ChatBrick(), recorder = recorder, recordings = AudioStorage.memory()).also { host = it }
        h.start()
        h.open("c2")
        awaitUntil(5_000) { h.chat.viewer == ME && h.exists(ChatTestTags.MIC) }
        h.tap(ChatTestTags.MIC)
        awaitUntil(5_000) { recorder.places.isNotEmpty() }
        val place = recorder.places.single().orEmpty()
        assertTrue(Regex("memory/voice/[0-9a-f]{32}/[0-9a-f]{32}/v\\.m4a").matches(place), "recorded outside the account's place: $place")
        assertEquals(1, recorder.places.size)
    }
}
