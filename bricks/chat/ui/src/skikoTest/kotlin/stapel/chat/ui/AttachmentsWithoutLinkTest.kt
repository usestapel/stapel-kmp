package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.isLinkWithheld
import stapel.chat.presentation.ConversationListState
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadViewState
import stapel.audio.AudioFailure
import stapel.image.ImageError
import stapel.image.ImageRequest
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun withheld(type: String, name: String?) =
    AttachmentResponse(key = "$type/x", type = type, name = name, metaStatus = "missing", metaReason = "not_authorized", variants = emptyList())

private fun gone(type: String, name: String?, href: String? = "https://cdn.test/gone") =
    AttachmentResponse(key = "$type/x", type = type, name = name, href = href, metaStatus = "missing", metaReason = "unknown_ref", variants = emptyList())

/** The one wording for every type. */
private fun unavailable(locale: String) = if (locale == "ru") "Вложение недоступно" else "Attachment unavailable"

/** Attachments the server names but gives no link to, and the files the library does not open itself. */
@OptIn(ExperimentalTestApi::class)
class AttachmentsWithoutLinkTest {
    private class Requests : StapelImages {
        val urls = mutableListOf<String>()

        /** What does not load, by address. */
        val failing = mutableMapOf<String, ImageError>()

        @Composable
        override fun painter(source: String): Painter? = Loaded.painter(source)

        @Composable
        override fun load(request: ImageRequest): StapelImageState {
            // As a loader does it: one request for as long as the slot asks for the same address.
            return remember(request.url) {
                urls += request.url
                failing[request.url]?.let { StapelImageState.Failed(it) }
            } ?: Loaded.load(request)
        }
    }

    private class Screen(val images: Requests, state: ThreadViewState) {
        lateinit var harness: Harness
        var players = FakePlayers()
        var state by mutableStateOf(state)
        var slots by mutableStateOf(ChatThreadSlots.None)
    }

    private fun ComposeUiTest.screen(vararg attachments: AttachmentResponse, body: String = "", players: FakePlayers = FakePlayers(), failing: Map<String, ImageError> = emptyMap()): Screen {
        val screen = Screen(Requests(), with(*attachments, body = body))
        screen.players = players
        screen.images.failing += failing
        screen.harness = harness {
            CompositionLocalProvider(LocalStapelImages provides screen.images, LocalChatThreadSlots provides screen.slots, LocalChatAudio provides ChatAudio(players = screen.players)) {
                ThreadScreen(screen.state, {}, {})
            }
        }
        waitForIdle()
        return screen
    }

    private fun with(vararg attachments: AttachmentResponse, body: String = "") =
        thread(messages = listOf(message(1, ANA, body).copy(attachments = attachments.toList())))

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.hasTextAnywhere(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** What a screen reader says for the chip: its merged texts. */
    private fun ComposeUiTest.chip(index: Int): List<String> =
        onNode(hasTestTag(ChatTestTags.attachment("m1", index))).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    @Test
    fun aPictureWithoutALinkIsANamedChipThatAsksForNothingAndOpensNothing() = runComposeUiTest {
        val s = screen(withheld("image", "receipt.jpg"), attachment(2))
        eachSkinAndLocale(s.harness) { skin, locale ->
            assertEquals(listOf("receipt.jpg", unavailable(locale)), chip(0), "$skin/$locale")
        }
        assertFalse(exists(ChatTestTags.picture("m1", 0)), "no picture is drawn for it")
        assertTrue("" !in s.images.urls, "a request for an empty address")
        assertFalse(SemanticsActions.OnClick in onNode(hasTestTag(ChatTestTags.attachment("m1", 0))).fetchSemanticsNode().config)
        s.harness.locale = "en"
        waitForIdle()
        // The other picture keeps its index and is the only one of the viewer.
        onNode(hasTestTag(ChatTestTags.picture("m1", 1)), useUnmergedTree = true).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.VIEWER)).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1 of 1"))
    }

    @Test
    fun theViewerLeavesOutPicturesWithNothingToLoad() {
        val message = message(1, ANA, "").copy(attachments = listOf(attachment(1), withheld("image", null), attachment(3)))
        assertEquals(listOf("m:m1#0", "m:m1#2"), threadPictures(listOf(ThreadItem.Message(message, false, false)), emptyMap()).map { it.id })
    }

    @Test
    fun aLinkThatComesLaterBringsThePicture() = runComposeUiTest {
        val s = screen(withheld("image", "receipt.jpg"))
        assertTrue(exists(ChatTestTags.attachment("m1", 0)))
        s.state = with(attachment(1))
        waitForIdle()
        assertTrue(exists(ChatTestTags.picture("m1", 0)))
        assertFalse(exists(ChatTestTags.attachment("m1", 0)))
    }

    @Test
    fun aFileIsNamedWithAndWithoutALinkAndNextToACaption() = runComposeUiTest {
        val linked = AttachmentResponse(key = "file/a", type = "file", name = "contract.pdf", href = "/a.pdf")
        val s = screen(linked, withheld("video", "tour.mp4"), withheld("file", null), body = "Please sign")
        eachSkinAndLocale(s.harness) { skin, locale ->
            val ru = locale == "ru"
            assertTrue(hasTextAnywhere("Please sign"), "$skin/$locale: the caption")
            assertEquals(listOf("contract.pdf", if (ru) "Файл" else "File"), chip(0), "$skin/$locale")
            assertEquals(listOf("tour.mp4", unavailable(locale)), chip(1), "$skin/$locale")
            assertEquals(listOf(unavailable(locale)), chip(2), "$skin/$locale")
        }
    }

    @Test
    fun theAppsSlotDrawsItsAttachmentsAndCanTellAWithheldLink() = runComposeUiTest {
        val seen = mutableListOf<Pair<String?, Boolean>>()
        val s = screen(withheld("file", "a.pdf"), AttachmentResponse(key = "file/b", type = "file", name = "b.pdf", href = "/b.pdf"), withheld("image", "c.jpg"))
        s.slots = ChatThreadSlots(attachment = { _, a -> seen += a.name to a.isLinkWithheld })
        waitForIdle()
        assertEquals(setOf<Pair<String?, Boolean>>("a.pdf" to true, "b.pdf" to false), seen.toSet())
        assertFalse(exists(ChatTestTags.attachment("m1", 0)) || exists(ChatTestTags.attachment("m1", 1)), "not drawn twice")
        assertTrue(exists(ChatTestTags.attachment("m1", 2)), "a picture is the library's own")
    }

    @Test
    fun aVoiceMessageWithoutALinkSaysWhyItDoesNotPlay() = runComposeUiTest {
        val s = screen(withheld("audio", null).copy(durationMs = 4_000))
        val id = messageVoiceId("m1", 0)
        eachSkinAndLocale(s.harness) { skin, locale ->
            assertTrue(hasTextAnywhere(unavailable(locale)), "$skin/$locale")
            onNode(hasTestTag(ChatTestTags.voicePlay(id)), useUnmergedTree = true).assertIsNotEnabled()
        }
        s.state = with(withheld("audio", null).copy(durationMs = 4_000, href = "https://cdn.test/v.m4a", metaReason = null))
        waitForIdle()
        assertFalse(exists(ChatTestTags.voiceReason(id)))
        onNode(hasTestTag(ChatTestTags.voicePlay(id)), useUnmergedTree = true).assertIsEnabled()
    }

    @Test
    fun aFileTheServerSaysIsGoneIsNeverAskedForWhateverItsType() = runComposeUiTest {
        val s = screen(gone("image", "a.jpg"), gone("video", "b.mp4"), gone("file", "c.pdf"), gone("audio", null), body = "see")
        eachSkinAndLocale(s.harness) { skin, locale ->
            for ((i, name) in listOf("a.jpg", "b.mp4", "c.pdf").withIndex()) assertEquals(listOf(name, unavailable(locale)), chip(i), "$skin/$locale")
            onNode(hasTestTag(ChatTestTags.voiceReason(messageVoiceId("m1", 3))), useUnmergedTree = true).assert(hasText(unavailable(locale)))
            assertTrue(hasTextAnywhere("see"), "$skin/$locale: the message is whole")
        }
        assertEquals(emptyList(), s.images.urls)
    }

    @Test
    fun aPictureWhoseLinkAnswersNotFoundIsUnavailableForGoodAndLeavesTheViewer() = runComposeUiTest {
        val status = 410
        val address = attachment(1).href!!
        val s = screen(attachment(1).copy(name = "a.jpg"), attachment(2), failing = mapOf(address to ImageError.Http(status)))
        assertEquals(listOf("a.jpg", unavailable("en")), chip(0))
        s.state = with(attachment(1).copy(name = "a.jpg"), attachment(2), body = "edited")
        waitForIdle()
        assertEquals(1, s.images.urls.count { it == address }, "asked for once, whatever is drawn anew")
        s.state = with(attachment(1).copy(name = "a.jpg"), attachment(2))
        eachSkinAndLocale(s.harness) { skin, locale -> assertEquals(listOf("a.jpg", unavailable(locale)), chip(0), "$status $skin/$locale") }
        assertFalse(exists(ChatTestTags.pictureRetry("m1", 0)))
        onNode(hasTestTag(ChatTestTags.picture("m1", 1)), useUnmergedTree = true).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.VIEWER)).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1/1".replace("/", if (s.harness.locale == "ru") " из " else " of ")))
    }

    @Test
    fun aPictureFoundGoneInTheViewerSaysSoThere() = runComposeUiTest {
        val s = screen(attachment(1), attachment(2))
        s.images.failing[attachment(1).href!!] = ImageError.Http(404)
        onNode(hasTestTag(ChatTestTags.picture("m1", 0)), useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(exists(ChatTestTags.VIEWER))
        assertTrue(hasTextAnywhere(unavailable("en")))
    }

    @Test
    fun aPictureThatLoadedInTheBubbleAndNotInTheViewerSaysSoAndSettles() = runComposeUiTest {
        val s = screen(attachment(1), attachment(2))
        val address = attachment(1).href!!
        s.images.failing[address] = ImageError.Http(503)
        onNode(hasTestTag(ChatTestTags.picture("m1", 0)), useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(hasTextAnywhere("Could not load"))
        assertEquals(2, s.images.urls.count { it == address }, "one request each")
    }

    @Test
    fun aPictureTheNetworkDidNotGiveIsAskedForAgainOnAPress() = runComposeUiTest {
        val address = attachment(1).href!!
        val s = screen(attachment(1), failing = mapOf(address to ImageError.Http(503)))
        eachSkinAndLocale(s.harness) { skin, locale ->
            val ru = locale == "ru"
            val said = onNode(hasTestTag(ChatTestTags.pictureRetry("m1", 0))).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            assertEquals(if (ru) listOf("Не удалось загрузить", "Повторить") else listOf("Could not load", "Try again"), said, "$skin/$locale")
        }
        val before = s.images.urls.size
        onNode(hasTestTag(ChatTestTags.pictureRetry("m1", 0))).performClick()
        waitForIdle()
        assertEquals(before + 1, s.images.urls.size, "one press, one request")
        assertFalse(exists(ChatTestTags.VIEWER))
        s.images.failing.clear()
        onNode(hasTestTag(ChatTestTags.pictureRetry("m1", 0))).performClick()
        waitForIdle()
        assertFalse(exists(ChatTestTags.pictureRetry("m1", 0)), "it is drawn")
        assertTrue(exists(ChatTestTags.picture("m1", 0)))
    }

    @Test
    fun aVoiceMessageWhoseLinkAnswersNotFoundIsUnavailableAndAFailureIsNot() = runComposeUiTest {
        val url = "https://cdn.test/v.m4a"
        val voice = AttachmentResponse(key = "audio/x", type = "audio", href = url, durationMs = 4_000)
        val id = messageVoiceId("m1", 0)
        val s = screen(voice, players = FakePlayers(failing = mapOf(url to AudioFailure.Http(404), "$url?2" to AudioFailure.Http(502))))
        fun play() = onNode(hasTestTag(ChatTestTags.voicePlay(id)), useUnmergedTree = true)
        play().performClick()
        waitForIdle()
        play().assertIsNotEnabled()
        assertTrue(hasTextAnywhere(unavailable("en")))
        s.state = with(voice.copy(href = "$url?2"))
        waitForIdle()
        play().assertIsEnabled()
        assertFalse(hasTextAnywhere(unavailable("en")), "another address is another file")
        play().performClick()
        waitForIdle()
        assertTrue(hasTextAnywhere("Could not load"))
        play().assertIsEnabled()
    }

    @Test
    fun aRowOfTheListIsOneSentenceForAScreenReader() = runComposeUiTest {
        val h = harness { ConversationListScreen(ConversationListState(listOf(conversation(unread = 3), conversation("c2")), loading = false, viewer = ME), {}) }
        eachSkinAndLocale(h) { skin, locale ->
            val ru = locale == "ru"
            fun name(id: String) = onNode(hasTestTag(ChatTestTags.row(id))).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
            assertEquals(listOf(if (ru) "Ana Lima, Вы: see you, Непрочитанных: 3, 14:15" else "Ana Lima, You: see you, 3 unread, 14:15"), name("c1"), "$skin/$locale")
            assertEquals(listOf(if (ru) "Ana Lima, Вы: see you, 14:15" else "Ana Lima, You: see you, 14:15"), name("c2"), "$skin/$locale: nothing unread")
            val row = onNode(hasTestTag(ChatTestTags.row("c1"))).fetchSemanticsNode()
            assertEquals(emptyList(), row.children.map { it.config.toString() }, "$skin/$locale: nothing in the row is read again")
            assertTrue(SemanticsActions.OnClick in row.config && SemanticsProperties.Role in row.config, "$skin/$locale: still a button")
        }
    }

    /** [attachment] with one smaller size beside the picture itself. */
    private fun sized(n: Int) = attachment(n).copy(
        name = "a.jpg",
        variants = listOf(JsonObject(mapOf("tier" to JsonPrimitive("original"), "url" to JsonPrimitive("https://cdn.test/h$n-small.jpg"), "width" to JsonPrimitive(800), "height" to JsonPrimitive(600)))),
    )

    @Test
    fun aMissingSizeOfAPictureIsNoMissingPicture() = runComposeUiTest {
        val small = "https://cdn.test/h1-small.jpg"
        val s = screen(sized(1), attachment(2), failing = mapOf(small to ImageError.Http(404)))
        assertEquals(1, s.images.urls.count { it == small })
        assertFalse(exists(ChatTestTags.attachment("m1", 0)), "it is not called unavailable")
        onNode(hasTestTag(ChatTestTags.pictureRetry("m1", 0))).performClick()
        waitForIdle()
        assertEquals(2, s.images.urls.count { it == small }, "asked for again")
        s.images.failing.clear()
        onNode(hasTestTag(ChatTestTags.pictureRetry("m1", 0))).performClick()
        waitForIdle()
        assertFalse(exists(ChatTestTags.pictureRetry("m1", 0)))
        onNode(hasTestTag(ChatTestTags.picture("m1", 1)), useUnmergedTree = true).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.VIEWER)).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2 of 2"))
    }

    @Test
    fun aPictureFoundGoneInTheViewerKeepsItsPlaceWhileTheViewerIsOpen() = runComposeUiTest {
        val s = screen(attachment(1), attachment(2), attachment(3))
        s.images.failing[attachment(2).href!!] = ImageError.Http(404)
        onNode(hasTestTag(ChatTestTags.picture("m1", 0)), useUnmergedTree = true).performClick()
        waitForIdle()
        fun at(position: String) = onNode(hasTestTag(ChatTestTags.VIEWER)).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, position))
        at("1 of 3")
        onNode(hasTestTag(ChatTestTags.VIEWER)).performTouchInput { swipeLeft() }
        waitForIdle()
        at("2 of 3")
        val before = s.state
        s.state = thread(messages = before.thread.messages + message(2, ANA, "one more"))
        waitForIdle()
        at("2 of 3")
        assertTrue(hasTextAnywhere(unavailable("en")))
    }
}
