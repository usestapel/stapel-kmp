package stapel.listings.seller.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.toTextFieldBuffer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.io.Buffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import stapel.image.ImageSource
import stapel.image.editor.ImageConfirmTags
import stapel.image.editor.ImageEditorTags
import stapel.listings.error.ListingsError
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.seller.ComposeField
import stapel.listings.seller.ComposePhoto
import stapel.listings.seller.DraftContent
import stapel.listings.seller.DraftIssue
import stapel.listings.seller.FieldRule
import stapel.listings.seller.ListingPicture
import stapel.listings.seller.ListingPlace
import stapel.listings.seller.ModerationState
import stapel.listings.seller.MyCounters
import stapel.listings.seller.MyListing
import stapel.listings.seller.MyListingsTab
import stapel.listings.seller.PhotoPhase
import stapel.listings.seller.SellerOffer
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.AssistState
import stapel.listings.seller.presentation.ComposeBlock
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.ComposeStep
import stapel.listings.seller.presentation.FieldsState
import stapel.listings.seller.presentation.MyListingsIntent
import stapel.listings.seller.presentation.LeaveState
import stapel.listings.seller.presentation.MyListingsState
import stapel.listings.seller.presentation.SaveState
import stapel.listings.seller.presentation.TermSearch
import stapel.listings.seller.ui.internal.NumberLook
import stapel.listings.seller.ui.internal.amountOf
import stapel.listings.seller.ui.internal.exampleOf
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.ui.LocalStapelImagePicker
import stapel.ui.PickedImage
import stapel.ui.StapelButton
import stapel.ui.StapelImagePicker
import stapel.ui.skin.LocalStapelBottomChromeInset

private const val FORM = """[
  {"slug":"kind","name":"Condition","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,
    "options":[{"value":"new","label":"New"},{"value":"used","label":"Used"}]}},
  {"slug":"age","name":"Age","group":"Basics","config":{"type":"int","min":0,"max":50,"postfix":"y"}},
  {"slug":"colour","name":"Colour","group":"Look","config":{"type":"select",
    "options":[{"value":"red","label":"Red"},{"value":"blue","label":"Blue"}]},
    "rules":[{"effect":"forbid_option","option":"red","when":{"all":[{"feature":"kind","op":"in","values":["used"]}]}}]},
  {"slug":"maker","name":"Maker","group":"Look","config":{"type":"select","maxSelected":1,"options":[
    {"value":"a","label":"Alpha"},{"value":"b","label":"Beta"},{"value":"c","label":"Gamma"},{"value":"d","label":"Delta"},
    {"value":"e","label":"Epsilon"},{"value":"f","label":"Zeta"},{"value":"g","label":"Eta"}]}},
  {"slug":"boxed","name":"In the box","group":"Look","config":{"type":"bool"}},
  {"slug":"made","name":"Made on","group":"Look","config":{"type":"date"}}
]"""

private class TestPicker(private vararg val names: String) : StapelImagePicker {
    var asked = 0
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = {
        asked = max
        onPicked(names.map { PickedImage(ImageSource(it, "image/jpeg", 1) { Buffer() }, "file:///$it", 4, 3) })
    }
}

/** The seller's default screens: what they draw for a state and what they ask of the presenter. */
@OptIn(ExperimentalTestApi::class)
class SellerScreensTest {
    private val schema = AttributeSchema.parse(Json.parseToJsonElement(FORM).jsonArray.map { it.jsonObject })
    private val offer = SellerOffer(drafts = true, maxPhotos = 3, photoRequired = true, photoEdit = true, assistance = false, price = FieldRule.Required, place = FieldRule.Optional, contacts = FieldRule.Off, currency = "EUR")
    private val steps = listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Details("Basics"), ComposeStep.More, ComposeStep.Finish)
    private val offline = ListingsError.of(TransportFailure.Offline("test"))
    private val intents = mutableListOf<ComposeIntent>()
    private val mineIntents = mutableListOf<MyListingsIntent>()

    private fun form(step: ComposeStep, content: DraftContent = DraftContent(categoryId = "12")) = ComposeState(
        loading = false, offer = offer, content = content, fields = FieldsState.Ready(schema), attributes = schema.states(content.answers), steps = steps, step = step,
    )

    private fun ComposeUiTest.compose(state: ComposeState, slots: ComposeSlots = ComposeSlots(), picker: StapelImagePicker = StapelImagePicker.None, stage: Stage = Stage(this)): (ComposeState) -> Unit {
        var shown by mutableStateOf(state)
        stage.show { CompositionLocalProvider(LocalStapelImagePicker provides picker) { ComposeListingScreen(shown, { intents += it }, slots, onSignIn = {}) } }
        waitForIdle()
        return { shown = it; waitForIdle() }
    }

    private fun ComposeUiTest.exists(tag: String): Boolean = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String): Boolean = onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Every text on screen and what the fields say is wrong with them. */
    private fun ComposeUiTest.texts(): String = buildList<String> {
        for (node in onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()) {
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.forEach { add(it.text) }
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Error)?.let { add("error: $it") }
        }
    }.joinToString(" | ")

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.type(tag: String, text: String) {
        val own = hasTestTag(tag) and hasSetTextAction()
        val field = if (onAllNodes(own).fetchSemanticsNodes().isNotEmpty()) onNode(own) else onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))
        field.performTextInput(text)
        waitForIdle()
    }

    @Test
    fun nothingOfTheFormIsDrawnBeforeTheOfferAndOnlyAMemberSeesIt() = runComposeUiTest {
        val show = compose(ComposeState())
        assertFalse(exists(SellerTestTags.NEXT) || exists(SellerTestTags.STEP) || exists(SellerTestTags.TITLE))
        show(ComposeState(loading = false, signInRequired = true))
        assertTrue(exists(SellerTestTags.COMPOSE_SIGN_IN))
        assertFalse(exists(SellerTestTags.NEXT))
        show(ComposeState(loading = false, loadError = offline))
        assertTrue(exists(SellerTestTags.COMPOSE_ERROR))
        assertFalse(exists(SellerTestTags.NEXT))
    }

    @Test
    fun theBarStandsAboveTheHostsFloatingChromeAndIsAsWideAsTheForm() = runComposeUiTest {
        Stage(this, width = 1024.dp).show {
            CompositionLocalProvider(LocalStapelBottomChromeInset provides 80.dp) {
                ComposeListingScreen(form(ComposeStep.Photos), {}, ComposeSlots(), null)
            }
        }
        waitForIdle()
        val next = onNodeWithTag(SellerTestTags.NEXT).getUnclippedBoundsInRoot()
        val step = onNodeWithTag(SellerTestTags.STEP).getUnclippedBoundsInRoot()
        assertTrue(next.bottom <= 640.dp && next.bottom > 600.dp, "$next")
        assertTrue(next.right - next.left <= 720.dp && abs((next.left - step.left).value) < 1f, "$next $step")
    }

    @Test
    fun aDraftIsANewListingUntilItWasPublished() = runComposeUiTest {
        val state = form(ComposeStep.Describe).copy(address = "7", draftId = 7, status = ListingStatus.Draft)
        val show = compose(state)
        assertTrue(shows("New listing") && !shows("Edit listing"))
        show(state.copy(status = ListingStatus.Published))
        assertTrue(shows("Edit listing"))
    }

    @Test
    fun helpThatOnlyRepeatsTheNameIsNotShown() = runComposeUiTest {
        val fields = AttributeSchema.parse(
            Json.parseToJsonElement("""[{"slug":"a","name":"Colour","description":"colour.","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,"options":[{"value":"x","label":"X"}]}},{"slug":"b","name":"Size","description":"Size\n\nAs on the label","group":"Basics","config":{"type":"select","maxSelected":1,"options":[{"value":"x","label":"X"}]}}]""").jsonArray.map { it.jsonObject },
        )
        compose(form(ComposeStep.Details("Basics")).copy(fields = FieldsState.Ready(fields), attributes = fields.states(emptyMap())))
        assertTrue(shows("As on the label") && !shows("colour."), texts())
    }

    private val rest = AttributeSchema.parse(
        Json.parseToJsonElement(
            """[{"slug":"kind","name":"Condition","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,"options":[{"value":"used","label":"Used"}]}},
            ${(1..12).joinToString("") { """{"slug":"t$it","name":"Test $it","group":"Tests","config":{"type":"select","maxSelected":1,"options":[{"value":"ok","label":"Fine $it"}]}},""" }}
            {"slug":"screen","name":"Screen","group":"Faults","config":{"type":"select","maxSelected":1,"options":[{"value":"ok","label":"No scratches"}]},
             "rules":[{"effect":"require","when":{"all":[{"feature":"kind","op":"in","values":["used"]}]}}]}]""",
        ).jsonArray.map { it.jsonObject },
    )

    private fun rest(vararg answers: Pair<String, String>): ComposeState {
        val held = answers.associate { (slug, code) -> slug to AttributeValue.Choice(listOf(code)) }
        val states = rest.states(held)
        val owed = rest.fields.filter { states[it.slug]?.required == true && it.slug !in held }.map { DraftIssue(ComposeField.Attribute, AttributeProblem.Missing, it.slug) }
        return form(ComposeStep.More, DraftContent(categoryId = "12", answers = held)).copy(fields = FieldsState.Ready(rest), attributes = states, issues = owed)
    }

    @Test
    fun theRestIsFoldedSaysWhatItHoldsAndIsSkippedOrNot() = runComposeUiTest {
        val stage = Stage(this)
        val show = compose(rest(), stage = stage)
        stage.eachVariant { variant -> assertTrue(exists(SellerTestTags.section("Tests")) && !exists(SellerTestTags.field("t1")) && !exists(SellerTestTags.option("t1", "ok")), variant) }
        assertTrue(shows("Skip") && !shows("Next") && shows("Faults"), texts())
        // An answer in a folded section is said on its row, and folding takes none back.
        show(rest("t1" to "ok", "t2" to "ok"))
        assertTrue(shows("Filled in: 2") && shows("Next") && !shows("Skip"), texts())
        tap(SellerTestTags.section("Tests"))
        assertTrue(exists(SellerTestTags.option("t1", "ok")))
        tap(SellerTestTags.section("Tests"))
        assertFalse(exists(SellerTestTags.option("t1", "ok")))
        // An answer elsewhere makes a section owed: it is marked and open at once, also one the seller had folded, and the
        // step is not skipped any more.
        repeat(2) { tap(SellerTestTags.section("Faults")) }
        assertFalse(exists(SellerTestTags.option("screen", "ok")))
        assertEquals(emptyList(), intents)
        show(rest("kind" to "used"))
        assertTrue(shows("Faults *") && shows("Still needed: Screen") && shows("Next") && exists(SellerTestTags.option("screen", "ok")), texts())
        assertFalse(exists(SellerTestTags.option("t1", "ok")))
    }

    @Test
    fun whatIsMissingComesIntoViewWithItsSectionOpen() = runComposeUiTest {
        val stage = Stage(this, height = 480.dp)
        val state = rest("kind" to "used")
        val show = compose(state, stage = stage)
        tap(SellerTestTags.section("Tests"))
        onNodeWithTag(SellerTestTags.section("Faults")).performScrollTo()
        tap(SellerTestTags.section("Faults"))
        assertFalse(exists(SellerTestTags.option("screen", "ok")))
        onNodeWithTag(SellerTestTags.section("Tests")).performScrollTo()
        // The way on is refused: the field is there to be answered.
        tap(SellerTestTags.NEXT)
        show(state.copy(flagged = setOf(ComposeStep.More)))
        onNodeWithTag(SellerTestTags.option("screen", "ok")).assertIsDisplayed()
        // Asked again after looking elsewhere, by the way on and by the notice.
        for (ask in listOf({ tap(SellerTestTags.NEXT) }, { onNodeWithText("Show").performScrollTo().performClick(); waitForIdle() })) {
            onNodeWithTag(SellerTestTags.section("Faults")).performScrollTo()
            tap(SellerTestTags.section("Faults"))
            onNodeWithTag(SellerTestTags.section("Tests")).performScrollTo()
            assertFalse(exists(SellerTestTags.option("screen", "ok")))
            ask()
            onNodeWithTag(SellerTestTags.option("screen", "ok")).assertIsDisplayed()
        }
    }

    @Test
    fun aRefusalOfTheServerOpensTheSectionItIsAbout() = runComposeUiTest {
        val stage = Stage(this, height = 480.dp)
        val show = compose(form(ComposeStep.Finish), stage = stage)
        show(rest("t12" to "ok").copy(refused = listOf(DraftIssue(ComposeField.Attribute, AttributeProblem.Refused, "t12"))))
        onNodeWithTag(SellerTestTags.option("t12", "ok")).assertIsDisplayed()
    }

    @Test
    fun longHelpIsBehindAButton() = runComposeUiTest {
        val long = "Measured from floor to ceiling. ".repeat(5).trim()
        val fields = AttributeSchema.parse(
            Json.parseToJsonElement("""[{"slug":"a","name":"Height","description":"$long","example":"96","mandatory":true,"group":"Basics","config":{"type":"string"}}]""").jsonArray.map { it.jsonObject },
        )
        compose(form(ComposeStep.Details("Basics")).copy(fields = FieldsState.Ready(fields), attributes = fields.states(emptyMap())))
        assertFalse(long in texts(), texts())
        tap(SellerTestTags.help("a"))
        assertTrue(long in texts(), texts())
        tap(SellerTestTags.help("a"))
        assertFalse(long in texts())
    }

    @Test
    fun anExampleSaysThatItIsOne() = runComposeUiTest {
        val fields = AttributeSchema.parse(Json.parseToJsonElement("""[{"slug":"a","name":"Charge","example":" 96 ","config":{"type":"int"}},{"slug":"b","name":"Note","example":" ","config":{"type":"string"}}]""").jsonArray.map { it.jsonObject })
        var said = emptyList<String?>()
        Stage(this).show { said = fields.fields.map { exampleOf(it) } }
        waitForIdle()
        assertEquals(listOf("For example, 96", null), said)
    }

    @Test
    fun aPriceIsShownInThousandsAndHeldAsTyped() = runComposeUiTest {
        fun shown(text: String, look: NumberLook) = TextFieldState(text).toTextFieldBuffer().apply { with(look) { transformOutput() } }.asCharSequence().toString()
        val typed = listOf("", "450", "45000", "1450000,5", "1500.50", "1.", "45 000", "a1000")
        assertEquals(listOf("", "450", "45\u202F000", "1\u202F450\u202F000,5", "1\u202F500,50", "1,", "45 000", "a1000"), typed.map { shown(it, NumberLook(",", grouped = true)) })
        assertEquals(listOf("", "450", "45000", "1450000.5", "1500.50", "1.", "45 000", "a1000"), typed.map { shown(it, NumberLook(".", grouped = false)) })
        compose(form(ComposeStep.Finish))
        type(SellerTestTags.PRICE, "45000")
        assertEquals<ComposeIntent>(ComposeIntent.SetPrice("45000"), intents.last())
    }

    @Test
    fun aListingThisAppCannotReadIsSaidToBeSoWithoutARetry() = runComposeUiTest {
        val unreadable = ListingsError.of(TransportFailure.ContractViolation("draft", "not an int", 200))
        val show = compose(ComposeState(address = "7", loading = false, loadError = unreadable))
        assertTrue(exists(SellerTestTags.COMPOSE_ERROR) && shows("This listing cannot be opened in the app yet"))
        assertFalse(shows("Try again"))
        show(ComposeState(address = "7", loading = false, loadError = offline))
        assertTrue(shows("Try again"))
    }

    @Test
    fun theTitleAndTheTextAreTheSellersAndFollowTheFormOnlyWhenSomethingElseWroteThem() = runComposeUiTest {
        val stage = Stage(this)
        val state = form(ComposeStep.Describe)
        val show = compose(state, stage = stage)
        stage.eachVariant { variant -> assertTrue(exists(SellerTestTags.TITLE) && exists(SellerTestTags.DESCRIPTION) && exists(SellerTestTags.NEXT) && exists(SellerTestTags.BACK), variant) }
        assertTrue(shows("Step 2 of 6"))
        type(SellerTestTags.TITLE, "Lamp")
        assertEquals(ComposeIntent.SetTitle("Lamp"), intents.last())
        // The form catching up with the typing changes nothing in the field.
        show(state.copy(content = state.content.copy(title = "Lamp")))
        assertEquals(1, intents.size)
        // The assistant's word replaces the text and is marked.
        show(state.copy(content = state.content.copy(title = "Brass lamp"), edition = 1, assistedParts = setOf(ComposeField.Title)))
        assertTrue(shows("Brass lamp") && shows("Suggested"))
        assertEquals(1, intents.size)
        tap(SellerTestTags.NEXT)
        tap(SellerTestTags.BACK)
        assertEquals(listOf(ComposeIntent.Next, ComposeIntent.Back), intents.drop(1))
        assertEquals(
            listOf("step" to "describe", "by" to "next").toMap(),
            stage.recorder.tracked.first { it.first == "listings.compose.step.opened" }.second,
        )
        // Nothing a seller wrote is recorded.
        assertTrue(stage.recorder.tracked.none { (_, props) -> props.values.any { "Lamp" in it } })
    }

    @Test
    fun aStepTheSellerTriedToLeaveSaysWhatItOwes() = runComposeUiTest {
        val state = form(ComposeStep.Describe)
        val show = compose(state)
        val owed = listOf(DraftIssue(ComposeField.Title, AttributeProblem.Missing), DraftIssue(ComposeField.Description, AttributeProblem.Below, bound = 4.0), DraftIssue(ComposeField.Price, AttributeProblem.Missing))
        show(state.copy(issues = owed))
        assertFalse(exists(SellerTestTags.OWED))
        show(state.copy(issues = owed, flagged = setOf(ComposeStep.Describe)))
        assertTrue(shows("Still needed: Title, Description"))
        assertTrue("error: Required" in texts() && "error: At least 4" in texts(), texts())
        // What the server refused is said without waiting for the seller to leave the step.
        show(state.copy(refused = listOf(DraftIssue(ComposeField.Title, AttributeProblem.Refused))))
        assertTrue("error: This value was not accepted" in texts(), texts())
    }

    @Test
    fun photosAreTilesWithTheirOwnActionsAndTheAppsPickerAddsMore() = runComposeUiTest {
        val picker = TestPicker("a.jpg", "b.jpg")
        val picture = ListingPicture(ImageSource("p.jpg", "image/jpeg", 1) { Buffer() }, "file:///p.jpg")
        val photos = listOf(
            ComposePhoto(1, ref = "/media/1.webp"),
            ComposePhoto(2, preview = "file:///p.jpg", phase = PhotoPhase.Failed(offline, retryable = true), picture = picture),
        )
        val show = compose(form(ComposeStep.Photos).copy(photos = photos), picker = picker)
        assertTrue(shows("Cover") && shows("Not uploaded"))
        tap(SellerTestTags.ADD_PHOTO)
        assertEquals(1, picker.asked, "the picker is asked for as many as still fit")
        assertEquals(listOf("a.jpg", "b.jpg"), assertIs<ComposeIntent.AddPhotos>(intents.single()).pictures.map { it.source.fileName })
        tap(SellerTestTags.photoMenu(2))
        onNodeWithText("Upload again").performClick()
        tap(SellerTestTags.photoMenu(2))
        onNodeWithText("Move earlier").performClick()
        tap(SellerTestTags.photoMenu(1))
        onNodeWithText("Remove").performClick()
        waitForIdle()
        assertEquals(listOf(ComposeIntent.RetryPhoto(2), ComposeIntent.MovePhoto(2, -1), ComposeIntent.RemovePhoto(1)), intents.drop(1))
        // The first photo has nowhere earlier to go; a stored one has nothing to retry or edit.
        tap(SellerTestTags.photoMenu(1))
        assertFalse(shows("Move earlier") || shows("Upload again") || shows("Edit"))
        // A full set takes no more.
        show(form(ComposeStep.Photos).copy(photos = photos + ComposePhoto(3, ref = "/media/3.webp"), photosRefused = 2))
        onNodeWithTag(SellerTestTags.ADD_PHOTO).assertIsNotEnabled()
        assertTrue(shows("No more than 3 photos: the rest were not added."))
    }

    @Test
    fun aPlaceThatIsOwedNeedsTheAppsOwnControl() = runComposeUiTest {
        val owed = form(ComposeStep.Finish).let { it.copy(offer = it.offer?.copy(place = FieldRule.Required)) }
        // No control of the app's: a typed name would only be refused, so none is asked for and publishing is off.
        val show = compose(owed)
        assertTrue(exists(SellerTestTags.PLACE_UNAVAILABLE) && !exists(SellerTestTags.PLACE))
        onNodeWithTag(SellerTestTags.PUBLISH).assertIsNotEnabled()
        tap(SellerTestTags.PUBLISH)
        assertTrue(intents.none { it == ComposeIntent.Publish })
        // An optional place is a name, as before.
        show(form(ComposeStep.Finish))
        assertTrue(exists(SellerTestTags.PLACE) && !exists(SellerTestTags.PLACE_UNAVAILABLE))
        onNodeWithTag(SellerTestTags.PUBLISH).assertIsEnabled()
        // A listing off the board is saved and left, not published.
        show(form(ComposeStep.Finish).copy(status = ListingStatus.Paused))
        assertTrue(exists(SellerTestTags.OFF_THE_BOARD) && exists(SellerTestTags.DONE) && !exists(SellerTestTags.PUBLISH))
        tap(SellerTestTags.DONE)
        assertEquals(ComposeIntent.Close, intents.last())
    }

    @Test
    fun aPlaceThatIsOwedIsPickedWithTheAppsControl() = runComposeUiTest {
        val owed = form(ComposeStep.Finish).let { it.copy(offer = it.offer?.copy(place = FieldRule.Required)) }
        compose(owed, ComposeSlots(place = ComposePlaceSlot { _, _, onPlace -> StapelButton("Pick", { onPlace(ListingPlace("Riverside", latitude = "41.5", longitude = "44.8")) }, testTag = "pick", event = stapel.listings.seller.ui.internal.FormOnly) }))
        assertTrue(!exists(SellerTestTags.PLACE_UNAVAILABLE))
        onNodeWithTag(SellerTestTags.PUBLISH).assertIsEnabled()
        tap("pick")
        assertEquals(ComposeIntent.SetPlace(ListingPlace("Riverside", latitude = "41.5", longitude = "44.8")), intents.last())
    }

    @Test
    fun anEditedPhotoReplacesThePickAfterItsEditorHasClosed() = runComposeUiTest {
        val renderer = FakeRenderer()
        val picked = ListingPicture(ImageSource("p.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }, "file:///p.jpg")
        val state = form(ComposeStep.Photos).copy(photos = listOf(ComposePhoto(4, ref = "/media/4.webp", picture = picked)))
        var shown by mutableStateOf(state)
        Stage(this).show {
            CompositionLocalProvider(LocalListingsImageEditRenderer provides renderer) { ComposeListingScreen(shown, { intents += it }, ComposeSlots(), onSignIn = {}) }
        }
        waitForIdle()
        fun press(tag: String) {
            waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            // The click action: a synthetic tap lands on whatever the overlay draws on top.
            onNode(hasTestTag(tag), useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitForIdle()
        }
        tap(SellerTestTags.photoMenu(4))
        onNodeWithText("Edit").performClick()
        waitForIdle()
        assertTrue(exists(SellerTestTags.PHOTO_EDITOR))
        press(ImageConfirmTags.CROP)
        press("stapel.image_editor.rotate.right")
        press(ImageEditorTags.DONE)
        press(ImageConfirmTags.PRIMARY)
        // The edited picture takes the pick's place as the editor closes, so nothing can publish the pick meanwhile.
        waitUntil(timeoutMillis = 5_000) { !exists(SellerTestTags.PHOTO_EDITOR) }
        val replaced = intents.filterIsInstance<ComposeIntent.ReplacePhoto>().single()
        assertEquals(4L to "edited-p.jpg", replaced.id to replaced.picture.source.fileName)
        assertEquals(1, replaced.picture.edited?.edit?.quarterTurns)
        assertTrue(replaced.picture.pristine === picked && replaced.picture.preview == null)
        // The small copy it is drawn by follows when it is ready.
        assertTrue(intents.none { it is ComposeIntent.PreviewPhoto })
        renderer.preview.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { intents.any { it is ComposeIntent.PreviewPhoto } }
        val drawn = intents.filterIsInstance<ComposeIntent.PreviewPhoto>().single()
        assertTrue(drawn.id == 4L && drawn.picture === replaced.picture && drawn.preview.startsWith("data:image/png;base64,"))
    }

    @Test
    fun theFieldsOfTheCategoryAreAskedByTheirKind() = runComposeUiTest {
        val stage = Stage(this)
        val state = form(ComposeStep.Details("Basics"))
        val show = compose(state, stage = stage)
        stage.eachVariant { variant -> assertTrue(shows("Condition *") && exists(SellerTestTags.field("age")), variant) }
        tap(SellerTestTags.option("kind", "used"))
        assertEquals(ComposeIntent.SetAnswer("kind", AttributeValue.Choice(listOf("used"))), intents.single())
        type(SellerTestTags.field("age"), "7")
        assertEquals(ComposeIntent.SetAnswer("age", AttributeValue.Number(7.0)), intents.last())

        intents.clear()
        val used = state.content.copy(answers = mapOf("kind" to AttributeValue.Choice(listOf("used")), "colour" to AttributeValue.Choice(listOf("blue"))))
        show(form(ComposeStep.More, used))
        assertFalse(exists(SellerTestTags.option("colour", "blue")))
        tap(SellerTestTags.section("Look"))
        onNodeWithTag(SellerTestTags.option("colour", "red")).assertIsNotEnabled()
        tap(SellerTestTags.option("colour", "blue"))
        assertEquals(ComposeIntent.SetAnswer("colour", null), intents.single())
        tap(SellerTestTags.option("boxed", "false"))
        assertEquals(ComposeIntent.SetAnswer("boxed", AttributeValue.Flag(false)), intents.last())
        // More options than fit on a glance open as a list.
        tap(SellerTestTags.field("maker"))
        tap(SellerTestTags.option("maker", "g"))
        assertEquals(ComposeIntent.SetAnswer("maker", AttributeValue.Choice(listOf("g"))), intents.last())
        // A kind this library does not draw is named and says why it has no control.
        assertTrue(shows("Made on") && shows("This field cannot be filled in here yet"))
    }

    @Test
    fun aNumberIsReadOrKeptAsTypedAndSaid() = runComposeUiTest {
        val number = { it: Double -> AttributeValue.Number(it) }
        for ((typed, read) in listOf("7" to 7.0, "7." to 7.0, "1,5" to 1.5, "-0.25" to -0.25, " 3 " to 3.0, "007" to 7.0, "3000000000" to 3e9, "9".repeat(300) to "9".repeat(300).toDouble())) {
            assertEquals(AttributeValue.Number(read), amountOf(typed, whole = false, number), typed)
        }
        // Thousands: spaces are read over, and a point before three digits is never a decimal one in a whole field.
        for (typed in listOf("150 000", "150\u00A0000", "150\u202F000")) for (whole in listOf(true, false)) assertEquals(AttributeValue.Number(150_000.0), amountOf(typed, whole, number), typed)
        for (typed in listOf("150.000", "1,000", "-1.000", "1.500.000", "1500.000", "150.0000")) assertEquals(AttributeValue.Text(typed), amountOf(typed, whole = true, number), typed)
        assertEquals(AttributeValue.Number(1.125), amountOf("1.125", whole = false, number))
        assertEquals(AttributeValue.Number(150.0), amountOf("150.00", whole = true, number))
        for (typed in listOf("-", ".", ".5", "12 34", "1 23", "1  234", "1.234,56", "1,234,567", "1e5", "NaN", "Infinity", "12abc", "9".repeat(400))) assertEquals(AttributeValue.Text(typed), amountOf(typed, whole = false, number), typed)
        for (typed in listOf("", "  ")) assertEquals(null, amountOf(typed, whole = false, number))
        // What cannot be read stays in the field, with the reason under it.
        val stage = Stage(this)
        val show = compose(form(ComposeStep.Details("Basics")), stage = stage)
        type(SellerTestTags.field("age"), "1.234")
        assertEquals(ComposeIntent.SetAnswer("age", AttributeValue.Text("1.234")), intents.last())
        show(form(ComposeStep.Details("Basics"), DraftContent(categoryId = "12", answers = mapOf("kind" to AttributeValue.Choice(listOf("used")), "age" to AttributeValue.Text("1.234")))))
        assertTrue(shows("1.234") && "Check the format" in texts())
    }

    @Test
    fun aMeasureWithoutUnitsToPickSaysWhichOneItIsIn() = runComposeUiTest {
        val lengths = AttributeSchema.parse(Json.parseToJsonElement("""[{"slug":"wheel","name":"Wheel","config":{"type":"convertible_unit","unitType":"length"}}]""").jsonArray.map { it.jsonObject })
        compose(form(ComposeStep.More).copy(fields = FieldsState.Ready(lengths), attributes = lengths.states(emptyMap())))
        assertTrue(shows("m"), texts())
    }

    @Test
    fun aFormThatCouldNotBeLeftSaysWhyAndLetsTheSellerGo() = runComposeUiTest {
        val stage = Stage(this)
        val state = form(ComposeStep.Describe)
        val show = compose(state.copy(leaving = LeaveState.NotSaved), stage = stage)
        stage.eachVariant { variant -> assertTrue(exists(SellerTestTags.LEAVING), variant) }
        onNodeWithText("Leave").performClick()
        assertEquals(ComposeIntent.Leave, intents.last())
        show(state.copy(leaving = LeaveState.Publishing))
        assertTrue(shows("The listing is still being published. You can leave: publishing goes on."))
        show(state.copy(leaving = LeaveState.Waiting))
        assertTrue(!exists(SellerTestTags.LEAVING))
    }

    @Test
    fun aFormBehindAnotherOneAsksWhoseTextStays() = runComposeUiTest {
        val stage = Stage(this, bundle = SellerUiBundle)
        compose(form(ComposeStep.Describe).copy(behind = true), stage = stage)
        stage.eachVariant { variant -> assertTrue(exists(SellerTestTags.BEHIND), variant) }
        onNodeWithText("Take the newer version").performClick()
        assertEquals(ComposeIntent.TakeNewer, intents.last())
        onNodeWithText("Keep what is written here").performClick()
        assertEquals(ComposeIntent.KeepMine, intents.last())
    }

    @Test
    fun clearedAnswersAreSaidByWhatClearedThem() = runComposeUiTest {
        val show = compose(form(ComposeStep.Describe).copy(dropped = 2))
        assertTrue(shows("Answers that do not fit the new category were cleared: 2."), texts())
        show(form(ComposeStep.Describe).copy(dropped = 2, droppedInPlace = true))
        assertTrue(shows("Answers this category no longer takes were cleared: 2."), texts())
    }

    @Test
    fun theLastStepAsksThePriceAndThePlaceAndPublishes() = runComposeUiTest {
        val state = form(ComposeStep.Finish).copy(save = SaveState.Saved)
        val show = compose(state)
        assertTrue(shows("Draft saved") && shows("Publish") && shows("€"))
        type(SellerTestTags.PRICE, "45")
        type(SellerTestTags.PLACE, "Riverside")
        tap(SellerTestTags.NO_PRICE)
        tap(SellerTestTags.PUBLISH)
        assertEquals(
            listOf(ComposeIntent.SetPrice("45"), ComposeIntent.SetPlace(ListingPlace("Riverside")), ComposeIntent.SetNoPrice(true), ComposeIntent.Publish),
            intents,
        )
        show(state.copy(status = ListingStatus.Published, block = ComposeBlock.PhotosPending, content = state.content.copy(noPrice = true)))
        assertTrue(shows("Publish changes") && exists(SellerTestTags.BLOCK) && shows("Wait until the photos finish uploading."))
        // A listing without a price takes none.
        assertTrue(
            onAllNodes(hasTestTag(SellerTestTags.PRICE) or hasAnyAncestor(hasTestTag(SellerTestTags.PRICE)), useUnmergedTree = true).fetchSemanticsNodes()
                .any { androidx.compose.ui.semantics.SemanticsProperties.Disabled in it.config },
        )
        show(state.copy(publishError = offline, save = SaveState.Failed(offline)))
        assertTrue(exists(SellerTestTags.PUBLISH_ERROR) && shows("Draft not saved"))
        // The price is named in the listing's own currency, not the app's.
        show(state.copy(content = state.content.copy(currency = "GBP")))
        assertTrue(shows("£") && !shows("€"))
    }

    @Test
    fun theHostsPartsOfTheFormAreDrawnWhereTheFormAsksForThem() = runComposeUiTest {
        val picked = mutableListOf<Pair<String, String?>>()
        val slots = ComposeSlots(
            category = { held, label, onPick -> stapel.ui.StapelButton("pick ${held.orEmpty()} ${label.orEmpty()}", { onPick("44", "Lamps"); picked += "44" to "Lamps" }, testTag = "host.category", event = stapel.runtime.Untracked("the test's")) },
            place = { place, _, onPlace -> stapel.ui.StapelButton("place ${place?.label.orEmpty()}", { onPlace(ListingPlace("Harbour", "p1", "1.5", "2.5")) }, testTag = "host.place", event = stapel.runtime.Untracked("the test's")) },
            contacts = { _, error, onAnswered -> stapel.ui.StapelButton("contacts ${error.orEmpty()}", { onAnswered(true) }, testTag = "host.contacts", event = stapel.runtime.Untracked("the test's")) },
        )
        val state = form(ComposeStep.Category, DraftContent(categoryId = "12", categoryLabel = "Desks"))
        val show = compose(state, slots)
        assertTrue(shows("pick 12 Desks"))
        assertFalse(exists(SellerTestTags.CATEGORY))
        tap("host.category")
        show(state.copy(fields = FieldsState.Loading))
        assertTrue(onAllNodes(androidx.compose.ui.test.hasContentDescription("Loading the details of this category…")).fetchSemanticsNodes().isNotEmpty())
        show(state.copy(fields = FieldsState.Failed(offline)))
        assertTrue(exists(SellerTestTags.FIELDS_ERROR))
        show(state.copy(step = ComposeStep.Finish, offer = offer.copy(contacts = FieldRule.Required), flagged = setOf(ComposeStep.Finish), issues = listOf(DraftIssue(ComposeField.Contacts, AttributeProblem.Missing))))
        assertTrue(shows("contacts Required"))
        tap("host.place")
        tap("host.contacts")
        assertEquals(
            listOf(ComposeIntent.PickCategory("44", "Lamps"), ComposeIntent.SetPlace(ListingPlace("Harbour", "p1", "1.5", "2.5")), ComposeIntent.ContactsAnswered(true)),
            intents,
        )
        // Contacts the deployment does not offer are not drawn, whatever the host gave.
        show(state.copy(step = ComposeStep.Finish))
        assertFalse(exists("host.contacts"))
    }

    @Test
    fun theAssistantIsANoticeBesideTheForm() = runComposeUiTest {
        val state = form(ComposeStep.Describe)
        val show = compose(state.copy(assist = AssistState.Working))
        assertTrue(shows("Filling in from your photos…") && exists(SellerTestTags.TITLE), "the form is there while the assistant works")
        onNodeWithText("I will fill it in myself").performClick()
        show(state.copy(assist = AssistState.Failed(offline)))
        onNodeWithText("Try again").performClick()
        waitForIdle()
        assertEquals(listOf(ComposeIntent.AssistOptOut, ComposeIntent.AssistAgain), intents)
        show(state.copy(assist = AssistState.Done))
        assertFalse(exists(SellerTestTags.ASSIST), "nothing to say when nothing was written")
        show(state.copy(assist = AssistState.Done, assistedParts = setOf(ComposeField.Title)))
        assertTrue(exists(SellerTestTags.ASSIST))
        show(state.copy(assist = AssistState.Off))
        assertFalse(exists(SellerTestTags.ASSIST))
    }

    private fun mine(id: Int, status: ListingStatus, moves: List<ListingStatus> = emptyList(), moderation: ModerationState = ModerationState.NotSubmitted) =
        MyListing(id, "Item $id", "/media/$id.webp", ListingPrice("1200", "EUR"), status, moderation, moves)

    private fun rows(vararg listings: MyListing, tab: MyListingsTab = MyListingsTab.Active, counters: MyCounters? = MyCounters(2, 1, 0, 0)) =
        MyListingsState(tab = tab, counters = counters, rows = PagingState(Resource.Ready(listings.toList(), Freshness.network(0)), AppendStatus.EndReached))

    private fun ComposeUiTest.listings(state: MyListingsState, stage: Stage = Stage(this), onOpen: (MyListing) -> Unit = {}, onEdit: (MyListing) -> Unit = {}, onCompose: (() -> Unit)? = {}): (MyListingsState) -> Unit {
        var shown by mutableStateOf(state)
        stage.show { MyListingsScreen(shown, { mineIntents += it }, onOpen, onEdit, onCompose, onSignIn = {}) }
        waitForIdle()
        return { shown = it; waitForIdle() }
    }

    @Test
    fun ownListingsAreShownByTabWithWhatMayBeDoneToEach() = runComposeUiTest {
        val stage = Stage(this)
        val opened = mutableListOf<Int>()
        val edited = mutableListOf<Int>()
        val live = mine(1, ListingStatus.Published, listOf(ListingStatus.Paused, ListingStatus.Sold, ListingStatus.Archived), ModerationState.Pending)
        val show = listings(rows(live, mine(2, ListingStatus.Pending)), stage, { opened += it.id }, { edited += it.id })
        stage.eachVariant { variant -> assertTrue(exists(SellerTestTags.row(1)) && exists(SellerTestTags.row(2)) && exists(SellerTestTags.TABS), variant) }
        // The removed listings have no tab while there are none.
        assertTrue(shows("Active 2") && shows("Drafts 1") && shows("Archive 0") && !shows("Removed 0"))
        assertTrue(shows("Published; changes are under review") && shows("Awaiting review"))
        onNodeWithText("Drafts 1").performClick()
        tap(SellerTestTags.row(1))
        tap(SellerTestTags.rowMenu(1))
        // A listing on the board is taken down, never deleted, and archived only after that.
        assertFalse(shows("Delete"))
        assertTrue(onAllNodesWithText("Archive").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Take down").performClick()
        tap(SellerTestTags.rowMenu(1))
        onNodeWithText("Edit").performClick()
        waitForIdle()
        assertEquals(listOf(MyListingsIntent.Select(MyListingsTab.Drafts), MyListingsIntent.Move(1, ListingStatus.Paused)), mineIntents)
        assertEquals(listOf(1) to listOf(1), opened to edited)
        // Nothing is asked twice of a listing something is being done to.
        show(rows(live).copy(busy = setOf(1), errors = mapOf(1 to offline)))
        assertFalse(exists(SellerTestTags.rowMenu(1)))
        assertTrue(exists(SellerTestTags.rowError(1)))
        assertEquals(
            mapOf("id" to "1", "action" to "paused"),
            stage.recorder.tracked.last { it.first == "listings.mine.action.pressed" && it.second["action"] == "paused" }.second,
        )
    }

    private val vocabulary = AttributeSchema.parse(
        Json.parseToJsonElement(
            """[{"slug":"make","name":"Make","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"v","level":"Make"}}},
                {"slug":"model","name":"Model","config":{"type":"ref_select","optionsRef":{"vocabulary":"v","level":"Model","parentFeature":"make"}}},
                {"slug":"extras","name":"Extras","config":{"type":"ref_select","maxSelected":2,"optionsRef":{"vocabulary":"e","level":"Extra"}}}]""",
        ).jsonArray.map { it.jsonObject },
    )

    private fun terms(answers: Map<String, AttributeValue> = emptyMap(), search: TermSearch? = null) =
        form(ComposeStep.Details(null), DraftContent(categoryId = "12", answers = answers)).copy(fields = FieldsState.Ready(vocabulary), attributes = vocabulary.states(answers), terms = search)

    private val makes = listOf(AttributeOption("a", "Acorn"), AttributeOption("b", "Birch"))

    @Test
    fun aTermIsPickedInASheetOnAPhone() = runComposeUiTest {
        pickATerm(Stage(this))
    }

    @Test
    fun aTermIsPickedInADialogOnAWideWindow() = runComposeUiTest { pickATerm(Stage(this, width = 1024.dp)) }

    private fun ComposeUiTest.pickATerm(stage: Stage) {
        val show = compose(terms(), stage = stage)
        tap(SellerTestTags.field("make"))
        assertEquals<List<ComposeIntent>>(listOf(ComposeIntent.OpenTerms("make")), intents)
        intents.clear()
        show(terms(search = TermSearch("make")))
        assertTrue(exists(SellerTestTags.terms("make")))
        show(terms(search = TermSearch("make", terms = makes, popular = 1, loading = false)))
        assertTrue(shows("Popular") && shows("All") && shows("Acorn"))
        onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(SellerTestTags.terms("make")))).performTextInput("bi")
        waitForIdle()
        assertEquals<ComposeIntent>(ComposeIntent.FindTerms("bi"), intents.last())
        tap(SellerTestTags.option("make", "b"))
        assertEquals(listOf(ComposeIntent.SetAnswer("make", AttributeValue.Terms(listOf("b"), mapOf("b" to "Birch"), "v", "Make")), ComposeIntent.CloseTerms), intents.takeLast(2))
        show(terms(search = TermSearch("make", text = "zz", loading = false)))
        assertTrue(shows("Nothing found"))
        show(terms(search = TermSearch("make", loading = false, error = offline)))
        assertTrue(exists(SellerTestTags.termsError("make")))
        onNodeWithText("Try again").performClick()
        assertEquals<ComposeIntent>(ComposeIntent.MoreTerms, intents.last())
    }

    @Test
    fun theOneTermPickedIsTakenBackWhereItWasPicked() = runComposeUiTest {
        val held = AttributeValue.Terms(listOf("a"), mapOf("a" to "Acorn"), "v", "Make")
        compose(terms(mapOf("make" to held), TermSearch("make", terms = makes, loading = false)))
        // Pressed again it is the answer again: nothing that hangs on it goes.
        tap(SellerTestTags.option("make", "a"))
        assertEquals<List<ComposeIntent>>(listOf(ComposeIntent.CloseTerms), intents)
        onNodeWithText("Clear the answer").performClick()
        assertEquals<List<ComposeIntent>>(listOf(ComposeIntent.SetAnswer("make", null), ComposeIntent.CloseTerms), intents.takeLast(2))
    }

    @Test
    fun theOneOptionPickedIsKeptWhenPressedAgainAndTakenBackByItsOwnButton() = runComposeUiTest {
        compose(form(ComposeStep.More, DraftContent(categoryId = "12", answers = mapOf("maker" to AttributeValue.Choice(listOf("b"))))))
        tap(SellerTestTags.section("Look"))
        tap(SellerTestTags.field("maker"))
        tap(SellerTestTags.option("maker", "b"))
        assertEquals(emptyList(), intents)
        tap(SellerTestTags.field("maker"))
        onNodeWithText("Clear the answer").performClick()
        assertEquals<List<ComposeIntent>>(listOf(ComposeIntent.SetAnswer("maker", null)), intents)
    }

    @Test
    fun nothingOfAChainGoesWhenWhatIsPickedIsPressedAgain() = runComposeUiTest {
        val chain = AttributeSchema.parse(
            Json.parseToJsonElement(
                listOf(null, "make", "model", "trim").zipWithNext { above, slug ->
                    """{"slug":"$slug","name":"$slug","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"v","level":"$slug"${above?.let { ""","parentFeature":"$it"""" }.orEmpty()}}}}"""
                }.joinToString(",", "[", "]"),
            ).jsonArray.map { it.jsonObject },
        )
        val answers = listOf("make", "model", "trim").associateWith<String, AttributeValue> { AttributeValue.Terms(listOf("$it-1"), mapOf("$it-1" to "The $it"), "v", it) }
        val state = form(ComposeStep.Details(null), DraftContent(categoryId = "12", answers = answers)).copy(fields = FieldsState.Ready(chain), attributes = chain.states(answers))
        val show = compose(state)
        for (slug in answers.keys) {
            show(state.copy(terms = TermSearch(slug, terms = listOf(AttributeOption("$slug-1", "The $slug"), AttributeOption("$slug-2", "Another")), loading = false)))
            intents.clear()
            tap(SellerTestTags.option(slug, "$slug-1"))
            assertEquals<List<ComposeIntent>>(listOf(ComposeIntent.CloseTerms), intents, slug)
        }
    }

    @Test
    fun aLiveListingIsTakenDownAndOnlyAfterThatArchived() {
        assertEquals(listOf(ListingStatus.Paused, ListingStatus.Sold), offered(listOf(ListingStatus.Archived, ListingStatus.Paused, ListingStatus.Sold)))
        assertEquals(listOf(ListingStatus.Published, ListingStatus.Archived), offered(listOf(ListingStatus.Archived, ListingStatus.Published)))
        // A move that is none of the seller's is left out by its name, not lost here.
        assertEquals(setOf(ListingStatus.Other, ListingStatus.Draft), offered(listOf(ListingStatus.Other, ListingStatus.Draft)).toSet())
    }

    @Test
    fun theAssistantsFailureStaysWithThePhotosOnceTheSellerWentOn() = runComposeUiTest {
        val failed = form(ComposeStep.Describe).copy(assist = AssistState.Failed(offline))
        val show = compose(failed)
        assertTrue(exists(SellerTestTags.ASSIST))
        show(failed.copy(assistPassed = true))
        assertFalse(exists(SellerTestTags.ASSIST))
        show(failed.copy(assistPassed = true, step = ComposeStep.Photos))
        assertTrue(exists(SellerTestTags.ASSIST))
    }

    @Test
    fun severalTermsAreTakenUpToTheMostAndOneThatIsGoneStaysInSight() = runComposeUiTest {
        val held = AttributeValue.Terms(listOf("gone"), mapOf("gone" to "Old case"), "e", "Extra")
        val options = listOf(AttributeOption("x", "Case"), AttributeOption("y", "Charger"))
        val show = compose(terms(mapOf("extras" to held), TermSearch("extras", terms = options, loading = false)))
        assertTrue(shows("Old case"))
        tap(SellerTestTags.option("extras", "x"))
        val both = AttributeValue.Terms(listOf("gone", "x"), mapOf("gone" to "Old case", "x" to "Case"), "e", "Extra")
        assertEquals<List<ComposeIntent>>(listOf(ComposeIntent.SetAnswer("extras", both)), intents)
        show(terms(mapOf("extras" to both), TermSearch("extras", terms = options, loading = false)))
        onNodeWithTag(SellerTestTags.option("extras", "y")).assertIsNotEnabled()
        tap(SellerTestTags.option("extras", "gone"))
        assertEquals<ComposeIntent>(ComposeIntent.SetAnswer("extras", AttributeValue.Terms(listOf("x"), mapOf("x" to "Case"), "e", "Extra")), intents.last())
    }

    @Test
    fun aFieldSaysWhyItsTermWentAndWhyItsListIsNotThere() = runComposeUiTest {
        val show = compose(terms().copy(clearedAnswers = setOf("model"), unreadTerms = setOf("make")))
        assertTrue("Cleared: “Make” was changed. Choose again." in texts() && "The list could not be loaded. Tap to try again." in texts(), texts())
        show(terms(mapOf("model" to AttributeValue.Terms(listOf("a1")))).copy(onlyAnswers = setOf("model")))
        // A term nobody has a name for is shown by its code.
        assertTrue("The only option" in texts() && "a1" in texts(), texts())
    }

    @Test
    fun aDraftOpensInTheFormAndIsDeletedOnlyAfterTheSellerSaidSo() = runComposeUiTest {
        val edited = mutableListOf<Int>()
        val draft = mine(3, ListingStatus.Draft)
        val show = listings(rows(draft, tab = MyListingsTab.Drafts), onEdit = { edited += it.id })
        tap(SellerTestTags.row(3))
        assertEquals(listOf(3), edited)
        tap(SellerTestTags.rowMenu(3))
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf<MyListingsIntent>(MyListingsIntent.AskDelete(draft)), mineIntents)
        assertFalse(exists(SellerTestTags.DELETE_DIALOG))
        show(rows(draft, tab = MyListingsTab.Drafts).copy(deleting = draft))
        assertTrue(exists(SellerTestTags.DELETE_DIALOG) && shows("Delete this listing?") && shows("It cannot be restored."))
        tap(SellerTestTags.DELETE_CONFIRM)
        assertEquals(MyListingsIntent.ConfirmDelete, mineIntents.last())
    }

    @Test
    fun anEmptyTabAFailedReadAndASignedOutReaderEachSaySo() = runComposeUiTest {
        var composed = 0
        val show = listings(rows(tab = MyListingsTab.Drafts), onCompose = { composed++ })
        assertTrue(exists(SellerTestTags.MINE_EMPTY) && shows("No drafts"))
        onNodeWithText("Post a listing").performClick()
        assertEquals(1, composed)
        show(MyListingsState(rows = PagingState(Resource.Failed(offline)), countersFailed = true))
        assertTrue(exists(SellerTestTags.MINE_ERROR) && exists(SellerTestTags.COUNTERS_ERROR))
        // Without the numbers the tabs still work.
        assertTrue(shows("Active") && shows("Drafts"))
        show(MyListingsState(signInRequired = true))
        assertTrue(exists(SellerTestTags.MINE_SIGN_IN))
        assertFalse(exists(SellerTestTags.TABS))
        show(rows(mine(9, ListingStatus.Blocked), tab = MyListingsTab.Removed, counters = MyCounters(0, 0, 0, 1)))
        assertTrue(shows("Removed 1"))
    }
}
