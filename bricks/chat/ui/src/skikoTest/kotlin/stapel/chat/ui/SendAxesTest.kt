package stapel.chat.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.audio.AudioRecorder
import stapel.audio.MicPermission
import stapel.audio.PlaybackState
import stapel.chat.StapelChat
import stapel.chat.ui.di.ChatBrick
import stapel.navigation.WidthClass
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `ChatBrick(sendPictures =, sendVoice =)` over a graph that binds every media seam: what is sent, never what is shown. */
@OptIn(ExperimentalTestApi::class)
class SendAxesTest {
    private var host: ChatHost? = null

    @AfterTest
    fun tearDown() {
        host?.close()
    }

    private suspend fun ComposeUiTest.chat(brick: ChatBrick, recorder: AudioRecorder? = FakeRecorder()): ChatHost =
        ChatHost(this, brick = brick, recorder = recorder).also { host = it; it.width = WidthClass.Phone; it.start() }

    private fun ComposeUiTest.theVoiceMessagePlays(h: ChatHost) {
        h.node(ChatTestTags.voicePlay("m:c2-m39#0")).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertIs<PlaybackState.Playing>(h.players.created.single().state.value)
    }

    @Test
    fun bothAreOnByDefault() = runComposeUiTest {
        val h = chat(ChatBrick())
        h.open("c2")
        awaitUntil(5_000) { h.exists(ChatTestTags.MIC) && h.exists(ChatTestTags.ATTACH) }
        assertEquals(listOf("sendPictures" to true, "sendVoice" to true), ChatBrick().axes.map { it.name to it.default })
    }

    @Test
    fun withVoiceOffThereIsNoVoiceButtonAndWhatArrivedPlays() = runComposeUiTest {
        val recorder = FakeRecorder(permission = MicPermission.CanAsk)
        val h = chat(ChatBrick(sendVoice = false), recorder)
        h.open("c2")
        awaitUntil(5_000) { h.exists(ChatTestTags.ATTACH) }
        assertFalse(h.exists(ChatTestTags.MIC))
        theVoiceMessagePlays(h)
        assertEquals(0, recorder.requests, "the microphone is never asked for")
    }

    @Test
    fun withPicturesOffThereIsNoAttachButtonAndReceivedOnesAreShown() = runComposeUiTest {
        val h = chat(ChatBrick(sendPictures = false))
        h.open("c3")
        awaitUntil(5_000) { h.exists(ChatTestTags.MIC) }
        assertFalse(h.exists(ChatTestTags.ATTACH))
        assertTrue(h.exists(ChatTestTags.picture("c3-m40")))
    }

    @Test
    fun aVoiceMessagePlaysWithoutARecorder() = runComposeUiTest {
        val h = chat(ChatBrick(), recorder = null)
        h.open("c2")
        awaitUntil(5_000) { h.exists(ChatTestTags.ATTACH) }
        assertFalse(h.exists(ChatTestTags.MIC))
        theVoiceMessagePlays(h)
    }

    @Test
    fun aVoiceMessagePlaysWithTheMicrophoneRefused() = runComposeUiTest {
        val h = chat(ChatBrick(), FakeRecorder(permission = MicPermission.DeniedPermanently))
        h.open("c2")
        theVoiceMessagePlays(h)
    }

    @Test
    fun theDescriptorHandsEachSwitchToItsOwnSideOfTheChat() {
        val media = org.koin.dsl.module { single<stapel.wire.MediaUploader> { InstantUploader() } }
        for ((brick, voice) in listOf(ChatBrick() to true, ChatBrick(sendPictures = false) to true, ChatBrick(sendVoice = false) to false)) {
            chatApp(brick, media).use { assertEquals(voice, it.koin.get<StapelChat>().canSendVoice) }
        }
        assertEquals(listOf(false, true), ChatBrick(sendPictures = false).axes.map { it.value })
        assertEquals(listOf(true, false), ChatBrick(sendVoice = false).axes.map { it.value })
    }
}
