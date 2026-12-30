package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.io.Buffer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadViewState
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.StagePhase
import stapel.chat.upload.StagedPicture
import stapel.image.ImageRequest
import stapel.image.ImageSource
import stapel.result.TransportFailure
import stapel.ui.LocalStapelImagePicker
import stapel.ui.LocalStapelImages
import stapel.ui.PickedImage
import stapel.ui.StapelImageState
import stapel.ui.StapelImagePicker
import stapel.ui.StapelImages
import androidx.compose.ui.test.getBoundsInRoot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A picker that answers one picture at once. */
internal class OnePicker : StapelImagePicker {
    var opened = 0
    var max = 0
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = {
        opened++
        this.max = max
        onPicked(listOf(PickedImage(ImageSource("p.jpg", "image/jpeg", 1) { Buffer() }, "file:///p.jpg", 4, 3)))
    }
}

/** A picker whose pictures arrive by drop or paste (the browser picker's [StapelImagePicker.arrivals]). */
internal class ArrivingPicker : StapelImagePicker {
    val incoming = kotlinx.coroutines.flow.MutableSharedFlow<stapel.ui.ArrivedImages>(extraBufferCapacity = 4)
    override val available: Boolean get() = true
    override val arrivals: kotlinx.coroutines.flow.Flow<stapel.ui.ArrivedImages> get() = incoming

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = {}
}

internal fun picked(name: String) = PickedImage(ImageSource(name, "image/png", 1) { Buffer() }, "blob:$name")

internal object Loaded : StapelImages {
    private val painter = ColorPainter(Color.Gray)

    @Composable
    override fun painter(source: String): Painter = painter

    @Composable
    override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(painter)
}

internal fun attachment(n: Int) = AttachmentResponse(key = "image/h$n", type = "image", href = "https://cdn.test/h$n.jpg", width = 800, height = 600, aspect = 4.0 / 3.0)

internal fun staged(id: Long, phase: StagePhase) = StagedPicture(id, "p$id.jpg", LocalPicture("file:///p$id.jpg", 4, 3), phase)

@OptIn(ExperimentalTestApi::class)
class PicturesTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.screen(state: ThreadViewState, picker: StapelImagePicker, intents: Events<ThreadIntent>) = harness {
        CompositionLocalProvider(LocalStapelImagePicker provides picker, LocalStapelImages provides Loaded) {
            ThreadScreen(state, intents.sink, {})
        }
    }

    @Test
    fun withoutAPickerThereIsNoAttachButton() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val h = screen(thread().copy(canAttach = true), StapelImagePicker.None, intents)
        waitForIdle()
        assertFalse(exists(ChatTestTags.ATTACH), "no picker: no attach button")
        h.content = {
            CompositionLocalProvider(LocalStapelImagePicker provides OnePicker()) { ThreadScreen(thread().copy(canAttach = false), intents.sink, {}) }
        }
        waitForIdle()
        assertFalse(exists(ChatTestTags.ATTACH), "no upload queue: no attach button")
    }

    @Test
    fun attachFieldAndSendAreSeparateIslands() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        screen(thread().copy(canAttach = true, composer = "hi"), OnePicker(), intents)
        waitForIdle()
        val pill = onNode(hasTestTag(ChatTestTags.COMPOSER_PILL)).getBoundsInRoot()
        val attach = onNode(hasTestTag(ChatTestTags.ATTACH)).getBoundsInRoot()
        val send = onNode(hasTestTag(ChatTestTags.SEND)).getBoundsInRoot()
        val field = onNode(hasTestTag(ChatTestTags.COMPOSER)).getBoundsInRoot()
        assertTrue(attach.right < pill.left, "the attach button sits before the pill, not in it: $attach / $pill")
        assertTrue(send.left > pill.right, "the send button sits after the pill, not in it: $send / $pill")
        assertTrue(field.left >= pill.left && field.right <= pill.right, "the field is in the pill")
    }

    @Test
    fun aFullMessageTakesNoMorePicturesAndSaysWhy() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val picker = OnePicker()
        val two = thread().copy(canAttach = true, maxAttachments = 2, staged = listOf(staged(1, StagePhase.Done("image/a", "image")), staged(2, StagePhase.Done("image/b", "image"))))
        val h = screen(two, picker, intents)
        eachSkinAndLocale(h) { skin, locale ->
            onNode(hasTestTag(ChatTestTags.ATTACH)).assertIsNotEnabled()
            assertTrue(exists(ChatTestTags.ATTACH_LIMIT), "$skin/$locale")
        }
        h.locale = "en"
        waitForIdle()
        assertTrue(onAllNodes(androidx.compose.ui.test.hasText("Photos in one message: 2 at most"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        h.content = {
            CompositionLocalProvider(LocalStapelImagePicker provides picker, LocalStapelImages provides Loaded) { ThreadScreen(two.copy(staged = two.staged.take(1)), intents.sink, {}) }
        }
        waitForIdle()
        assertFalse(exists(ChatTestTags.ATTACH_LIMIT))
        onNode(hasTestTag(ChatTestTags.ATTACH)).assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(1, picker.opened)
        assertEquals(1, picker.max, "the picker is asked for no more than fits")
    }

    @Test
    fun theAttachButtonStagesWhatThePickerAnswers() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val picker = OnePicker()
        screen(thread().copy(canAttach = true), picker, intents)
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.ATTACH)).performClick()
        waitForIdle()
        assertEquals(1, picker.opened)
        val attach = intents.all.filterIsInstance<ThreadIntent.Attach>().single()
        assertEquals("file:///p.jpg", attach.pictures.single().picture.preview)
        assertEquals("p.jpg", attach.pictures.single().source.fileName)
    }

    @Test
    fun droppedAndPastedPicturesAreStagedAndRecordedOnlyWhileTheThreadCanAttach() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        val recorder = object : stapel.runtime.Analytics {
            override fun track(event: String, props: Map<String, String>) { tracked += event to props }
            override fun page(name: String, props: Map<String, String>) {}
            override fun identify(userHash: String?) {}
        }
        val picker = ArrivingPicker()
        val h = harness {
            CompositionLocalProvider(stapel.ui.LocalStapelAnalytics provides recorder, LocalStapelImagePicker provides picker, LocalStapelImages provides Loaded) {
                ThreadScreen(thread().copy(canAttach = true), intents.sink, {})
            }
        }
        waitForIdle()
        assertTrue(picker.incoming.tryEmit(stapel.ui.ArrivedImages(listOf(picked("a.png"), picked("b.png")), stapel.ui.ImageArrival.Dropped)))
        waitForIdle()
        val attach = intents.all.filterIsInstance<ThreadIntent.Attach>().single()
        assertEquals(listOf("a.png", "b.png"), attach.pictures.map { it.source.fileName })
        assertEquals(listOf("chat.attachment.arrived" to mapOf("via" to "dropped", "count" to "2")), tracked)

        h.content = {
            CompositionLocalProvider(LocalStapelImagePicker provides picker, LocalStapelImages provides Loaded) {
                ThreadScreen(thread().copy(canAttach = false), intents.sink, {})
            }
        }
        waitForIdle()
        assertEquals(0, picker.incoming.subscriptionCount.value, "a thread that cannot attach takes nothing")
    }

    @Test
    fun sendIsDisabledUntilEveryStagedPictureIsStoredAndAFailedOneOffersRetry() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val uploading = thread().copy(canAttach = true, staged = listOf(staged(1, StagePhase.Done("image/a", "image")), staged(2, StagePhase.Uploading(30, 100))))
        val h = screen(uploading, OnePicker(), intents)
        waitForIdle()
        assertTrue(exists(ChatTestTags.staged(2)))
        onNode(hasTestTag(ChatTestTags.SEND)).assertIsNotEnabled()
        onNode(hasTestTag(ChatTestTags.staged(2)), useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Uploading, 30%"))

        val failed = uploading.copy(staged = listOf(staged(1, StagePhase.Done("image/a", "image")), staged(2, StagePhase.Failed(TransportFailure.Offline(), true))))
        h.content = { CompositionLocalProvider(LocalStapelImagePicker provides OnePicker()) { ThreadScreen(failed, intents.sink, {}) } }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.SEND)).assertIsNotEnabled()
        onNode(hasTestTag(ChatTestTags.stagedRetry(2)), useUnmergedTree = true).performClick()
        onNode(hasTestTag(ChatTestTags.stagedRemove(1)), useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(ThreadIntent.RetryUpload(2) in intents.all)
        assertTrue(ThreadIntent.RemoveUpload(1) in intents.all)

        val ready = uploading.copy(staged = listOf(staged(1, StagePhase.Done("image/a", "image"))))
        h.content = { CompositionLocalProvider(LocalStapelImagePicker provides OnePicker()) { ThreadScreen(ready, intents.sink, {}) } }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.SEND)).assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(ThreadIntent.Send, intents.all.last())
    }

    @Test
    fun aSentPictureWithoutAPreviewWaitsInAQuietBoxNotTheErrorArm() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val pending = OutboxEntry(
            "p1", "c1", "", attachments = listOf(JsonObject(mapOf("key" to JsonPrimitive("image/h4"), "type" to JsonPrimitive("image")))),
            createdAt = NOW, accountId = "me",
        )
        // The picker gave no preview (a browser file, a desktop file dialog): only the size is known.
        val state = thread(pending = listOf(pending)).copy(localPictures = mapOf("image/h4" to LocalPicture(null, 4, 3)))
        // A real loader refuses an empty address (Coil: "no fetcher"): what the old bubble then drew.
        val refusing = object : stapel.ui.StapelImages {
            @androidx.compose.runtime.Composable
            override fun painter(source: String): androidx.compose.ui.graphics.painter.Painter? = null

            @androidx.compose.runtime.Composable
            override fun load(request: stapel.image.ImageRequest): stapel.ui.StapelImageState =
                if (request.url.isEmpty()) stapel.ui.StapelImageState.Failed(stapel.image.ImageError.Refused("empty")) else stapel.ui.StapelImageState.Loading
        }
        harness {
            CompositionLocalProvider(LocalStapelImagePicker provides StapelImagePicker.None, LocalStapelImages provides refusing) {
                ThreadScreen(state, intents.sink, {})
            }
        }
        waitForIdle()
        assertTrue(exists(ChatTestTags.pendingPicture("p1", 0)), "the pending send shows its picture's place")
        assertFalse(exists(ChatTestTags.pendingPicture("p1", 0) + stapel.ui.ASYNC_IMAGE_ERROR_TAG), "not the failed-picture arm")
    }

    private fun unsent(key: String, failure: String? = null, retryAt: kotlin.time.Instant? = null, href: String? = null) = OutboxEntry(
        "p1", "c1", "", createdAt = NOW, accountId = "me", failure = failure, retryAt = retryAt,
        attachments = listOf(JsonObject(listOfNotNull("key" to JsonPrimitive(key), "type" to JsonPrimitive("image"), href?.let { "href" to JsonPrimitive(it) }).toMap())),
    )

    private fun ComposeUiTest.spins() = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun afterReopeningAnUnsentPictureIsATileWithItsStateNeverASpinner() = runComposeUiTest {
        var state by mutableStateOf(thread(pending = listOf(unsent("image/x", failure = "error.403.chat_attachment_not_owned"))))
        harness {
            CompositionLocalProvider(LocalStapelImagePicker provides StapelImagePicker.None, LocalStapelImages provides Loaded) { ThreadScreen(state, {}, {}) }
        }
        fun tile() = onNode(hasTestTag(ChatTestTags.pendingPicture("p1", 0))).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        waitForIdle()
        assertEquals(listOf("Photo", "Not sent"), tile())
        assertFalse(spins(), "refused")
        for (waiting in listOf(unsent("image/x"), unsent("image/x", retryAt = NOW))) {
            state = thread(pending = listOf(waiting))
            waitForIdle()
            assertEquals(listOf("Photo", "Waiting to send"), tile())
            assertFalse(spins(), "waiting")
        }
        // The screen that sent it: no preview, and the send was refused.
        state = thread(pending = listOf(unsent("image/x", failure = "error.403.chat_attachment_not_owned"))).copy(localPictures = mapOf("image/x" to LocalPicture(null, 4, 3)))
        waitForIdle()
        assertEquals(listOf("Photo", "Not sent"), tile())
        state = thread(pending = listOf(unsent("image/x", href = "https://cdn.test/x.jpg")))
        waitForIdle()
        assertTrue(exists(ChatTestTags.pendingPicture("p1", 0)))
        assertFalse(onAllNodes(androidx.compose.ui.test.hasText("Photo"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "its descriptor carries an address: the picture itself")
    }

    @Test
    fun chooseAgainOpensThePickerUnlessTheFilesAreAtHand() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val picker = OnePicker()
        val refused = thread(pending = listOf(unsent("image/x", failure = "error.403.chat_attachment_not_owned"))).copy(canAttach = true)
        val h = screen(refused, picker, intents)
        fun choose() {
            waitForIdle()
            onNode(hasTestTag(ChatTestTags.pendingFailed("p1")), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasTestTag(ChatTestTags.PENDING_CHOOSE_AGAIN), useUnmergedTree = true).performClick()
            waitForIdle()
        }
        choose()
        assertEquals(ThreadIntent.ChooseAgain("p1"), intents.all.first { it is ThreadIntent.ChooseAgain })
        assertEquals(1, picker.opened)
        val held = refused.copy(sentPictures = mapOf("image/x" to stapel.chat.upload.PictureToSend(picked("x.png").source)))
        h.content = { CompositionLocalProvider(LocalStapelImagePicker provides picker, LocalStapelImages provides Loaded) { ThreadScreen(held, intents.sink, {}) } }
        choose()
        assertEquals(2, intents.all.count { it is ThreadIntent.ChooseAgain })
        assertEquals(1, picker.opened, "the file goes up again by itself")
        // An edit in progress offers no pictures; choosing again ends it.
        val editing = refused.copy(editing = "m2", canAttach = false, maxAttachments = 10)
        h.content = { CompositionLocalProvider(LocalStapelImagePicker provides picker, LocalStapelImages provides Loaded) { ThreadScreen(editing, intents.sink, {}) } }
        choose()
        assertEquals(2, picker.opened)
    }

    @Test
    fun tappingAPictureOpensTheViewerOverEveryPictureOfTheThreadAtThatPicture() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val first = message(1, ANA, "").copy(attachments = listOf(attachment(1), attachment(2)))
        val second = message(2, ME, "caption").copy(attachments = listOf(attachment(3)))
        val pending = OutboxEntry(
            "p1", "c1", "", attachments = listOf(JsonObject(mapOf("key" to JsonPrimitive("image/h4"), "type" to JsonPrimitive("image")))),
            createdAt = NOW, accountId = "me",
        )
        val base = thread(messages = listOf(first, second), pending = listOf(pending))
        val state = base.copy(localPictures = mapOf("image/h4" to LocalPicture("file:///h4.jpg", 4, 3)))
        screen(state, StapelImagePicker.None, intents)
        waitForIdle()
        assertTrue(exists(ChatTestTags.pendingPicture("p1", 0)), "the pending send shows its local picture")
        onNode(hasTestTag(ChatTestTags.picture("m2", 0)), useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(exists(ChatTestTags.VIEWER))
        onNode(hasTestTag(ChatTestTags.VIEWER)).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "3 of 4"))
        onNode(hasTestTag("${ChatTestTags.VIEWER}.back"), useUnmergedTree = true).performClick()
        waitForIdle()
        assertFalse(exists(ChatTestTags.VIEWER))
    }

    @Test
    fun thePicturesOfTheThreadAreInDisplayOrder() {
        val first = message(1, ANA, "").copy(attachments = listOf(attachment(1), attachment(2)))
        val deleted = message(2, ANA, "").copy(attachments = listOf(attachment(9)), deleted = true)
        val pending = OutboxEntry(
            "p1", "c1", "", attachments = listOf(JsonObject(mapOf("key" to JsonPrimitive("image/h4"), "type" to JsonPrimitive("image"))), JsonPrimitive("image/none")),
            createdAt = NOW, accountId = "me",
        )
        val items = listOf(ThreadItem.Message(first, false, false), ThreadItem.Message(deleted, false, false), ThreadItem.Pending(pending))
        val pictures = threadPictures(items, mapOf("image/h4" to LocalPicture("file:///h4.jpg")))
        assertEquals(listOf("m:m1#0", "m:m1#1", "p:p1#0"), pictures.map { it.id })
        assertEquals("file:///h4.jpg", pictures.last().image.url)
        assertIs<String>(pictures.first().image.url)
    }
}
