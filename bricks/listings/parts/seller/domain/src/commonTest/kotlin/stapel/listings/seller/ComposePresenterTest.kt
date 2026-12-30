@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.api.model.FeatureValidationResult
import stapel.listings.api.model.FeatureValidationResultStatus
import stapel.listings.api.model.ListingDraftRequest
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ModerationStatus
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.FORM
import stapel.listings.seller.attributes.fields
import stapel.listings.seller.presentation.AssistState
import stapel.listings.seller.presentation.ComposeBlock
import stapel.listings.seller.presentation.ComposeEffect
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.ComposeStep
import stapel.listings.seller.presentation.FieldsState
import stapel.listings.seller.presentation.LeaveState
import stapel.listings.seller.presentation.SaveState
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.wire.Maybe

private const val SIMPLE = """[{"slug":"note","name":"Note","config":{"type":"string","maxLength":10}}]"""

class ComposePresenterTest {
    private fun TestScope.compose(f: SellerFixture, address: String? = null): ComposePresenter = ComposePresenter(f.seller, f.context, address).also { runCurrent() }

    private fun TestScope.send(p: ComposePresenter, vararg intents: ComposeIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    /** The form rests long enough to be saved, also when something changed it during the first wait. */
    private fun TestScope.rest() {
        advanceTimeBy(1401.milliseconds)
        runCurrent()
    }

    private fun TestScope.effects(p: ComposePresenter): List<ComposeEffect> = mutableListOf<ComposeEffect>().also { seen -> backgroundScope.launch { p.effects.collect { seen += it } } }

    /** Everything a listing of the plain category owes. */
    private fun TestScope.fill(p: ComposePresenter) = send(
        p,
        ComposeIntent.AddPhotos(listOf(picture("a.jpg"))),
        ComposeIntent.SetTitle("Desk lamp"),
        ComposeIntent.SetDescription("Works well."),
        ComposeIntent.PickCategory("12", "Lamps"),
        ComposeIntent.SetPrice("45"),
    )

    @Test
    fun nothingOptionalIsOfferedBeforeTheDeploymentAnswered() = runTest {
        val answer = CompletableDeferred<SellerCapabilities>()
        val f = SellerFixture(this, capabilities = { StapelResult.Ok(answer.await()) })
        val p = compose(f)
        assertEquals(true to null, p.state.value.loading to p.state.value.offer)
        assertEquals(listOf(ComposeStep.Describe, ComposeStep.Category, ComposeStep.Finish), p.state.value.steps)
        answer.complete(SellerCapabilities(maxPhotos = 3))
        runCurrent()
        val s = p.state.value
        assertEquals(false to 3, s.loading to s.offer?.maxPhotos)
        assertEquals(listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Finish), s.steps)
        assertEquals(ComposeStep.Photos, s.step)
        assertEquals(AssistState.Off, s.assist)
    }

    @Test
    fun onlyAMemberWritesAListing() = runTest {
        val f = SellerFixture(this, session = SessionState.Initializing)
        val p = compose(f)
        assertEquals(true to false, p.state.value.loading to p.state.value.signInRequired)
        f.sessions.value = SessionState.Anonymous(1, "guest")
        runCurrent()
        assertEquals(false to true, p.state.value.loading to p.state.value.signInRequired)
        f.sessions.value = SessionState.Unauthenticated(null)
        runCurrent()
        assertTrue(p.state.value.signInRequired)
        f.sessions.value = member(2)
        runCurrent()
        assertEquals(false, p.state.value.signInRequired)
        assertEquals(0, f.fake.calls.size)
    }

    @Test
    fun theFormIsSavedOnceItRestsAndADraftIsCreatedOnce() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        rest()
        // An empty form is nothing worth keeping.
        assertEquals(0, f.count(SellerOps.CREATE))
        send(p, ComposeIntent.SetTitle("Desk"))
        advanceTimeBy(400.milliseconds)
        send(p, ComposeIntent.SetTitle("Desk lamp"))
        advanceTimeBy(400.milliseconds)
        runCurrent()
        assertEquals(0, f.count(SellerOps.CREATE))
        rest()
        assertEquals(1, f.count(SellerOps.CREATE))
        assertEquals("Desk lamp", (f.bodies(SellerOps.CREATE).single() as ListingDraftRequest).titleDraft)
        assertEquals(100 to SaveState.Saved, p.state.value.draftId to p.state.value.save)
        assertEquals(ListingStatus.Draft, p.state.value.status)
        rest()
        assertEquals(0, f.count(SellerOps.PATCH))
        send(p, ComposeIntent.SetDescription("Works well."))
        rest()
        assertEquals(1 to 1, f.count(SellerOps.CREATE) to f.count(SellerOps.PATCH))
        assertEquals("Works well.", f.drafts.getValue(100).descriptionDraft)
    }

    @Test
    fun savesNeverOverlapAndTheLastWordWins() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        val gate = f.transport.holdNext(SellerOps.CREATE)
        send(p, ComposeIntent.SetTitle("Desk"))
        rest()
        assertEquals(SaveState.Saving, p.state.value.save)
        send(p, ComposeIntent.SetTitle("Desk lamp"))
        rest()
        rest()
        // The second save waits for the first: there is one draft, and nothing was written to it yet.
        assertEquals(1 to 0, f.count(SellerOps.CREATE) to f.count(SellerOps.PATCH))
        gate.complete(Unit)
        rest()
        assertEquals(1 to 1, f.count(SellerOps.CREATE) to f.count(SellerOps.PATCH))
        assertEquals("Desk lamp", f.drafts.getValue(100).titleDraft)
    }

    @Test
    fun aSaveThatFailedIsTriedAgainByTheNextChange() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        f.fake.on(SellerOps.CREATE) { refusal("error.500.server", 500) }
        send(p, ComposeIntent.SetTitle("Desk"))
        rest()
        assertIs<SaveState.Failed>(p.state.value.save)
        rest()
        assertEquals(1, f.count(SellerOps.CREATE))
        f.fake.on(SellerOps.CREATE) { call -> stapel.testing.FakeAnswer.Value(f.draft(100, title = (call.body as ListingDraftRequest).titleDraft)) }
        // The lost answer may have made a draft: it is looked for before another is made.
        send(p, ComposeIntent.SetTitle("Desk lamp"))
        rest()
        assertEquals(1, f.count(SellerOps.MINE))
        assertEquals(100 to SaveState.Saved, p.state.value.draftId to p.state.value.save)
    }

    @Test
    fun withoutDraftsNothingIsSavedUntilPublishing() = runTest {
        val f = SellerFixture(this, config = SellerConfig(drafts = false, place = FieldRule.Off), form = SIMPLE)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        rest()
        send(p, ComposeIntent.GoTo(ComposeStep.Finish), ComposeIntent.GoTo(ComposeStep.Describe))
        assertEquals(0, f.fake.calls.size)
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(SellerOps.CREATE, SellerOps.PUBLISH), f.fake.calls.map { it.first })
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
        // An empty form is left at once; one that holds something says that it is kept nowhere.
        send(p, ComposeIntent.Close)
        assertEquals(ComposeEffect.Closed, effects.last())
        send(p, ComposeIntent.SetTitle("Chair"), ComposeIntent.Close)
        assertEquals(2 to LeaveState.NotSaved, effects.size to p.state.value.leaving)
        send(p, ComposeIntent.Leave)
        assertEquals(2 to 3, f.fake.calls.size to effects.size)
    }

    @Test
    fun theCategoryBringsItsFormAndTheStepsGrow() = runTest {
        val f = SellerFixture(this, form = FORM)
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Lamps"))
        val s = p.state.value
        assertIs<FieldsState.Ready>(s.fields)
        assertEquals(
            listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Details("Basics"), ComposeStep.More, ComposeStep.Finish),
            s.steps,
        )
        // The caption is shown, the field its rule hides is not.
        assertEquals(listOf("about", "kind"), s.fieldsOf(ComposeStep.Details("Basics")).map { it.slug })
        send(p, ComposeIntent.SetAnswer("kind", AttributeValue.Choice(listOf("used"))))
        assertEquals(listOf("about", "kind", "age"), p.state.value.fieldsOf(ComposeStep.Details("Basics")).map { it.slug })
        assertTrue(p.state.value.attributes.getValue("age").required)
        assertTrue(DraftIssue(ComposeField.Attribute, AttributeProblem.Missing, "age") in p.state.value.issues)
        // The answers go to the server with the form known, the hidden ones left out.
        send(p, ComposeIntent.SetAnswer("age", AttributeValue.Number(3.0)), ComposeIntent.SetAnswer("kind", AttributeValue.Choice(listOf("new"))))
        rest()
        assertEquals(setOf("kind"), f.drafts.getValue(100).featuresDraft?.keys)
    }

    @Test
    fun anotherCategoryKeepsWhatItsFormTakesAndSaysWhatItDropped() = runTest {
        val f = SellerFixture(this, form = FORM)
        f.forms["13"] = SIMPLE
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12"), ComposeIntent.SetAnswer("kind", AttributeValue.Choice(listOf("new"))), ComposeIntent.SetAnswer("note", AttributeValue.Text("abc")))
        send(p, ComposeIntent.GoTo(ComposeStep.Details("Basics")), ComposeIntent.PickCategory("13"))
        val s = p.state.value
        assertEquals(mapOf<String, AttributeValue>("note" to AttributeValue.Text("abc")), s.content.answers)
        assertEquals(1 to false, s.dropped to s.droppedInPlace)
        // The step the old form had is gone with it.
        assertEquals(ComposeStep.Category, s.step)
        assertEquals(listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.More, ComposeStep.Finish), s.steps)
        send(p, ComposeIntent.DismissNotices)
        assertEquals(0, p.state.value.dropped)
    }

    @Test
    fun aFormThatCannotBeReadKeepsTheAnswersUnsentAndHoldsPublishing() = runTest {
        val f = SellerFixture(this)
        val p = compose(f)
        fill(p)
        assertIs<FieldsState.Failed>(p.state.value.fields)
        rest()
        assertNull((f.bodies(SellerOps.CREATE).single() as ListingDraftRequest).featuresDraft)
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"))
        rest()
        assertEquals(Maybe.Absent, (f.bodies(SellerOps.PATCH).single() as PatchedListingDraft).featuresDraft)
        send(p, ComposeIntent.Publish)
        assertEquals(ComposeBlock.FieldsUnavailable, p.state.value.block)
        assertEquals(0, f.count(SellerOps.PUBLISH))
        f.forms["12"] = SIMPLE
        send(p, ComposeIntent.Retry)
        assertIs<FieldsState.Ready>(p.state.value.fields)
        send(p, ComposeIntent.Publish)
        assertEquals(1, f.count(SellerOps.PUBLISH))
    }

    @Test
    fun aStepThatOwesSomethingIsNotLeftAndSaysWhat() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        send(p, ComposeIntent.Next)
        var s = p.state.value
        assertEquals(ComposeStep.Photos, s.step)
        assertEquals(listOf(DraftIssue(ComposeField.Photos, AttributeProblem.Missing)), s.shown(ComposeStep.Photos))
        // Nothing is marked on a step the seller has not tried to leave.
        assertEquals(emptyList(), s.shown(ComposeStep.Describe))
        send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
        send(p, ComposeIntent.Next, ComposeIntent.SetTitle("Lamp"), ComposeIntent.SetDescription("abc"), ComposeIntent.Next)
        s = p.state.value
        assertEquals(ComposeStep.Describe, s.step)
        assertEquals(listOf(DraftIssue(ComposeField.Description, AttributeProblem.Below, bound = 4.0)), s.shown(ComposeStep.Describe))
        send(p, ComposeIntent.SetDescription("abcd"), ComposeIntent.Next)
        assertEquals(ComposeStep.Category, p.state.value.step)
        send(p, ComposeIntent.Back, ComposeIntent.Back)
        assertEquals(ComposeStep.Photos, p.state.value.step)
    }

    @Test
    fun publishingWaitsForWhatIsOwedAndThenPublishesOnce() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        val effects = effects(p)
        val gate = CompletableDeferred<Unit>().also { f.uploader.gates["a.jpg"] = it }
        fill(p)
        send(p, ComposeIntent.SetPrice(""), ComposeIntent.Publish)
        assertEquals(ComposeBlock.PhotosPending, p.state.value.block)
        gate.complete(Unit)
        runCurrent()
        send(p, ComposeIntent.Publish)
        assertEquals(ComposeBlock.Incomplete to ComposeStep.Finish, p.state.value.block to p.state.value.step)
        assertEquals(listOf(DraftIssue(ComposeField.Price, AttributeProblem.Missing)), p.state.value.shown(ComposeStep.Finish))
        assertEquals(0, f.count(SellerOps.PUBLISH))
        send(p, ComposeIntent.SetNoPrice(true))
        val held = f.transport.holdNext(SellerOps.PUBLISH)
        send(p, ComposeIntent.Publish, ComposeIntent.Publish)
        assertTrue(p.state.value.publishing)
        held.complete(Unit)
        runCurrent()
        assertEquals(1, f.count(SellerOps.PUBLISH))
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
        // What was published is what the form held.
        val kept = f.drafts.getValue(100)
        assertEquals(listOf("stored/a.jpg") to null, kept.imagesDraft to kept.priceDraft)
        assertTrue(f.seller.open(100).let { (it as StapelResult.Ok).value.content.noPrice })
    }

    @Test
    fun aPhotoThatFailedHoldsPublishingUntilItIsStoredOrTakenOut() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        f.uploader.failing["b.jpg"] = TransportFailure.Offline("test")
        fill(p)
        send(p, ComposeIntent.AddPhotos(listOf(picture("b.jpg"))))
        send(p, ComposeIntent.Publish)
        assertEquals(ComposeBlock.PhotosFailed, p.state.value.block)
        assertEquals(0, f.count(SellerOps.PUBLISH))
        send(p, ComposeIntent.RetryPhoto(p.state.value.photos.last().id))
        send(p, ComposeIntent.Publish)
        assertEquals(1, f.count(SellerOps.PUBLISH))
        assertEquals(listOf("stored/a.jpg", "stored/b.jpg"), f.drafts.getValue(100).imagesDraft)
    }

    @Test
    fun whatTheServerRefusesIsMarkedOnItsStepUntilItIsChanged() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        fill(p)
        f.fake.on(SellerOps.PUBLISH) { refusal("stapel.http.400", 400) }
        f.verdict = listOf(FeatureValidationResult(slug = "note", status = FeatureValidationResultStatus.ValidationFailed, error = stapel.listings.api.model.Error.of("mandatory_missing")))
        send(p, ComposeIntent.Publish)
        var s = p.state.value
        assertEquals(ComposeStep.More to false, s.step to s.publishing)
        assertEquals(listOf(DraftIssue(ComposeField.Attribute, AttributeProblem.Missing, "note")), s.shown(ComposeStep.More))
        assertNull(s.publishError)
        send(p, ComposeIntent.SetAnswer("note", AttributeValue.Text("x")))
        assertEquals(emptyList(), p.state.value.shown(ComposeStep.More))
        // A refusal that names nothing is shown as it is.
        f.verdict = emptyList()
        send(p, ComposeIntent.Publish)
        s = p.state.value
        assertEquals(400, s.publishError?.status)
        f.fake.on(SellerOps.PUBLISH) { silence }
        send(p, ComposeIntent.Publish)
        assertEquals(false, p.state.value.publishing)
        assertTrue(p.state.value.publishError != null)
    }

    @Test
    fun aListingIsOpenedAgainWithWhatItHolds() = runTest {
        val f = SellerFixture(this, form = FORM)
        val kind = stapel.wire.WireJson.decodeFromString(stapel.listings.api.model.FeatureDto.serializer(), """{"type":"select","value":["used"]}""")
        f.draft(7, category = "12", title = "Lamp", description = "Works.", price = "45.00", images = listOf("stored/a", "stored/b"), features = mapOf("kind" to kind), status = ListingStatusEnum.Published)
        val p = compose(f, "7")
        val s = p.state.value
        assertEquals(7 to ListingStatus.Published, s.draftId to s.status)
        assertTrue(s.live)
        assertEquals("Lamp" to "45", s.content.title to s.content.price)
        assertEquals(listOf("stored/a", "stored/b"), s.photos.mapNotNull { it.ref })
        assertEquals(mapOf<String, AttributeValue>("kind" to AttributeValue.Choice(listOf("used"))), s.content.answers)
        assertEquals(listOf(DraftIssue(ComposeField.Attribute, AttributeProblem.Missing, "age")), s.issues)
        rest()
        // Opening writes nothing.
        assertEquals(0, f.count(SellerOps.PATCH) + f.count(SellerOps.CREATE))
        val missing = compose(f, "9")
        assertEquals(stapel.listings.error.ListingsErrorReason.NotFound, missing.state.value.loadError?.reason)
        f.draft(9, title = "Found")
        send(missing, ComposeIntent.Retry)
        assertEquals("Found", missing.state.value.content.title)
    }

    /** One listing, published once, however the answers were lost. */
    private fun assertOnce(f: SellerFixture, id: Int = 100) {
        assertEquals(listOf(id), f.drafts.keys.toList())
        assertEquals(listOf(id), f.submissions)
    }

    @Test
    fun aPublicationWhoseAnswerWasLostIsNotMadeTwice() = runTest {
        // The server publishes; the client hears nothing, or something it cannot read, and the seller presses again.
        for (heard in listOf(silence, garbled(SellerOps.PUBLISH))) {
            for (drafts in listOf(true, false)) {
                val f = SellerFixture(this, config = SellerConfig(place = FieldRule.Off, drafts = drafts), form = SIMPLE)
                val p = compose(f)
                val effects = effects(p)
                fill(p)
                if (drafts) rest()
                // The answer is lost, and so is the look at the listing right after it.
                f.publishHeard += heard
                // A saved listing is read once before it is published; every look after that fails.
                val looked = f.draftReads + if (drafts) 1 else 0
                f.draftHeard = { read -> silence.takeIf { read > looked } }
                send(p, ComposeIntent.Publish)
                assertEquals(false to true, p.state.value.publishing to (p.state.value.publishError != null))
                assertEquals(emptyList(), effects)
                // The link is still down: pressing again asks the server for nothing it may already have done.
                send(p, ComposeIntent.Publish)
                assertEquals(1, f.count(SellerOps.PUBLISH))
                f.draftHeard = { null }
                send(p, ComposeIntent.Publish, ComposeIntent.Publish)
                assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
                assertEquals(1, f.count(SellerOps.PUBLISH))
                assertOnce(f)
            }
        }
    }

    @Test
    fun aPublicationReadBackAtOnceIsNotMadeTwice() = runTest {
        for (heard in listOf(silence, garbled(SellerOps.PUBLISH))) {
            val f = SellerFixture(this, config = SellerConfig(place = FieldRule.Off, drafts = false), form = SIMPLE)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            f.publishHeard += heard
            send(p, ComposeIntent.Publish, ComposeIntent.Publish)
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
            assertOnce(f)
        }
    }

    @Test
    fun aDoubleTapPublishesOnce() = runTest {
        for (drafts in listOf(true, false)) {
            val f = SellerFixture(this, config = SellerConfig(place = FieldRule.Off, drafts = drafts), form = SIMPLE)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            val held = f.transport.holdNext(if (drafts) SellerOps.PUBLISH else SellerOps.CREATE)
            send(p, ComposeIntent.Publish, ComposeIntent.Publish)
            send(p, ComposeIntent.Publish)
            held.complete(Unit)
            runCurrent()
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
            assertOnce(f)
        }
    }

    @Test
    fun aSessionThatEndsWhileAListingIsPublishedPublishesItOnce() = runTest {
        for (drafts in listOf(true, false)) {
            val f = SellerFixture(this, config = SellerConfig(place = FieldRule.Off, drafts = drafts), form = SIMPLE)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            if (drafts) rest()
            // The server has published; its answer is still on its way when the session ends and the same seller is back.
            val held = f.transport.holdNextLoosely(SellerOps.PUBLISH)
            send(p, ComposeIntent.Publish)
            assertEquals(listOf(100), f.submissions)
            f.sessions.value = SessionState.Unauthenticated(null)
            runCurrent()
            f.sessions.value = SessionState.Authenticated(2, "u1")
            runCurrent()
            assertTrue(p.state.value.publishing)
            send(p, ComposeIntent.Publish)
            assertEquals(1, f.count(SellerOps.PUBLISH))
            held.complete(Unit)
            runCurrent()
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
            assertOnce(f)
        }
    }

    @Test
    fun aListingCreatedWithoutAnAnswerIsFoundAndPublishedOnce() = runTest {
        // Publishing before anything was saved: the creation's answer is lost, or cannot be read.
        for (heard in listOf(silence, garbled(SellerOps.CREATE))) {
            val f = SellerFixture(this, config = SellerConfig(place = FieldRule.Off, drafts = false), form = SIMPLE)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            f.createHeard += heard
            send(p, ComposeIntent.Publish)
            assertEquals(null to true, p.state.value.draftId to (p.state.value.publishError != null))
            assertEquals(listOf(100), f.drafts.keys.toList())
            // The draft is found, but the save that follows fails: the form must still come back to that draft.
            f.fake.on(SellerOps.PATCH) { silence }
            send(p, ComposeIntent.Publish)
            assertEquals(emptyList(), f.submissions)
            f.fake.on(SellerOps.PATCH) { refusal("stapel.http.503", 503) }
            send(p, ComposeIntent.Publish)
            // Newer drafts push the lost one out of the newest: the form remembers where its own is.
            repeat(6) { f.draft(200 + it) }
            f.restorePatch()
            send(p, ComposeIntent.Publish)
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
            assertEquals(1, f.count(SellerOps.CREATE))
            assertEquals(listOf(100), f.submissions)
            assertEquals(7, f.drafts.size)
        }
    }

    @Test
    fun whatChangedAfterALostPublicationIsSavedAndPublishedAgain() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        rest()
        f.publishHeard += silence
        val looked = f.draftReads + 1
        f.draftHeard = { read -> silence.takeIf { read > looked } }
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(100), f.submissions)
        f.draftHeard = { null }
        // The seller changes the text and it is saved before they press again: the listing on its way must carry it.
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"))
        rest()
        assertEquals(1, f.count(SellerOps.PATCH))
        send(p, ComposeIntent.Publish)
        assertEquals("Desk lamp, brass", f.drafts.getValue(100).titleDraft)
        assertEquals(listOf(100, 100), f.submissions)
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
    }

    @Test
    fun anEditOfALiveListingIsNotTakenForItsLostPublication() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        f.draft(7, category = "12", title = "Lamp", description = "Works.", price = "45.00", images = listOf("stored/a"), status = ListingStatusEnum.Published)
        val p = compose(f, "7")
        val effects = effects(p)
        f.next(SellerOps.PUBLISH, Fate.Missed)
        send(p, ComposeIntent.Publish)
        assertEquals(emptyList(), f.submissions)
        // The save moves the time of the last change: that is this form's own doing.
        send(p, ComposeIntent.SetTitle("Lamps"))
        rest()
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(7), f.submissions)
        assertEquals(f.versions[7], f.board[7])
        assertEquals(1, effects.size)
    }

    @Test
    fun aVerdictBeforeTheReadDoesNotHideThePublication() = runTest {
        for (word in listOf(ModerationStatus.Rejected, ModerationStatus.Approved)) {
            val f = SellerFixture(this, form = SIMPLE)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            f.next(SellerOps.PUBLISH, Fate.Lost)
            f.next(SellerOps.DRAFT, Fate.Ok, Fate.Lost)
            rest()
            send(p, ComposeIntent.Publish)
            assertEquals(listOf(100) to 0, f.submissions to effects.size)
            f.moderate(100, word)
            send(p, ComposeIntent.Publish)
            assertOnce(f)
            assertEquals(1, effects.size)
        }
    }

    @Test
    fun aListingWhoseOwnCategoryTakesLessThanItHoldsIsNotSaidToHaveMoved() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val kind = stapel.wire.WireJson.decodeFromString(stapel.listings.api.model.FeatureDto.serializer(), """{"type":"select","value":["new"]}""")
        f.draft(7, category = "12", title = "Chair", description = "Oak.", price = "900.00", images = listOf("stored/a"), features = mapOf("note" to kind))
        assertEquals(1 to true, compose(f, "7").state.value.let { it.dropped to it.droppedInPlace })
    }

    @Test
    fun anotherCategoryTakesNothingOfAFieldItCannotDraw() = runTest {
        val f = SellerFixture(this, form = """[{"slug":"made","name":"Made","config":{"type":"string"}},{"slug":"year","name":"Year","config":{"type":"int","optionsRef":{"vocabulary":"a"}}}]""")
        f.forms["13"] = """[{"slug":"made","name":"Made","config":{"type":"date"}},{"slug":"year","name":"Year","mandatory":true,"config":{"type":"int"}}]"""
        f.forms["14"] = """[{"slug":"year","name":"Year","config":{"type":"int","optionsRef":{"vocabulary":"b"}}}]"""
        val year = stapel.wire.WireJson.decodeFromString(stapel.listings.api.model.FeatureDto.serializer(), """{"type":"int","value":2019}""")
        f.draft(7, category = "12", title = "Car", description = "Runs.", price = "900.00", images = listOf("stored/a"), features = mapOf("year" to year))
        val p = compose(f, "7")
        send(p, ComposeIntent.SetAnswer("made", AttributeValue.Text("spring")), ComposeIntent.PickCategory("13"))
        // A field that can be drawn takes the stored answer; a date takes no text.
        assertEquals(mapOf<String, AttributeValue>("year" to AttributeValue.Number(2019.0)) to 1, p.state.value.content.answers to p.state.value.dropped)
        rest()
        assertEquals(setOf("year"), f.drafts.getValue(7).featuresDraft?.keys)
        // Checked against another vocabulary the answer is another one: it could be neither judged nor taken back here.
        send(p, ComposeIntent.SetAnswer("year", AttributeValue.Number(2020.0)), ComposeIntent.PickCategory("14"))
        assertEquals(emptyMap<String, AttributeValue>() to 1, p.state.value.content.answers to p.state.value.dropped)
        rest()
        assertEquals(true, f.drafts.getValue(7).featuresDraft.isNullOrEmpty())
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(7), f.submissions)
    }

    @Test
    fun whatAFieldWithoutAControlHoldsSurvivesOpeningAndSaving() = runTest {
        val form = """[{"slug":"year","name":"Year","mandatory":true,"config":{"type":"int","optionsRef":{"vocabulary":"years"}}},
            {"slug":"trim","name":"Trim","config":{"type":"select","options":[{"value":"a","label":"A"}]},"rules":[{"effect":"sparkle"}]},
            {"slug":"made","name":"Made","config":{"type":"date"}},
            {"slug":"note","name":"Note","config":{"type":"string","maxLength":10}}]"""
        val f = SellerFixture(this, form = form)
        fun feature(json: String) = stapel.wire.WireJson.decodeFromString(stapel.listings.api.model.FeatureDto.serializer(), json)
        val held = mapOf(
            "year" to feature("""{"type":"int","value":2019}"""),
            "trim" to feature("""{"type":"select","value":["zz"]}"""),
            "made" to feature("""{"type":"date","value":1767312000}"""),
            "note" to feature("""{"type":"string","value":"ok"}"""),
        )
        f.draft(7, category = "12", title = "Car", description = "Runs.", price = "900.00", images = listOf("stored/a"), features = held, status = ListingStatusEnum.Published)
        val p = compose(f, "7")
        var s = p.state.value
        assertEquals(0 to setOf("year", "trim", "made", "note"), s.dropped to s.content.answers.keys)
        // The answer a mandatory field holds is an answer, control or not.
        assertEquals(emptyList(), s.issues)
        // Opening writes nothing.
        rest()
        assertEquals(0, f.count(SellerOps.PATCH))
        send(p, ComposeIntent.SetTitle("Cars"))
        rest()
        assertEquals(1, f.count(SellerOps.PATCH))
        assertEquals(held, f.drafts.getValue(7).featuresDraft)
        send(p, ComposeIntent.Publish)
        s = p.state.value
        assertEquals(null to 1, s.block to f.count(SellerOps.PUBLISH))
        assertEquals(held, f.drafts.getValue(7).featuresDraft)
    }

    @Test
    fun aListingKeepsItsOwnCurrencyThroughEverySave() = runTest {
        // The app's currency is USD; the listing was written elsewhere in another one.
        val f = SellerFixture(this, form = SIMPLE)
        f.draft(7, category = "12", title = "Lamp", description = "Works.", price = "1000.00", images = listOf("stored/a"), status = ListingStatusEnum.Published, currency = "EUR")
        val p = compose(f, "7")
        assertEquals("EUR", p.state.value.content.currency)
        send(p, ComposeIntent.SetTitle("Lamps"))
        rest()
        assertEquals(1, f.count(SellerOps.PATCH))
        assertEquals(Maybe.Absent, (f.bodies(SellerOps.PATCH).single() as PatchedListingDraft).currency)
        assertEquals("Lamps" to "EUR", f.drafts.getValue(7).let { it.titleDraft to it.currency })
        send(p, ComposeIntent.Publish)
        assertEquals("EUR", f.drafts.getValue(7).currency)
        // A new listing gets the app's.
        val fresh = compose(f)
        send(fresh, ComposeIntent.SetTitle("Chair"))
        rest()
        assertEquals("USD", (f.bodies(SellerOps.CREATE).single() as ListingDraftRequest).currency)
    }

    @Test
    fun aFormForANewListingStartsOverOnceItsListingIsPublishedOrLeft() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        send(p, ComposeIntent.Publish)
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
        // The form stays where it is (a tab keeps it): it holds nothing of the published listing.
        var s = p.state.value
        assertEquals(DraftContent() to null, s.content to s.draftId)
        assertEquals(Triple(null, false, emptyList<ComposePhoto>()), Triple(s.status, s.live, s.photos))
        assertEquals(false to ComposeStep.Photos, s.loading to s.step)
        // The next listing written there is another listing.
        send(p, ComposeIntent.AddPhotos(listOf(picture("b.jpg"))), ComposeIntent.SetTitle("Chair"), ComposeIntent.SetDescription("Sits well."), ComposeIntent.PickCategory("12", "Lamps"), ComposeIntent.SetPrice("9"))
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(100, 101), f.submissions)
        assertEquals("Desk lamp" to "Chair", f.drafts.getValue(100).titleDraft to f.drafts.getValue(101).titleDraft)
        // A form that is closed keeps its draft on the server and starts over too.
        send(p, ComposeIntent.SetTitle("Table"))
        rest()
        send(p, ComposeIntent.Close)
        assertEquals(ComposeEffect.Closed, effects.last())
        assertEquals("Table" to DraftContent(), f.drafts.getValue(102).titleDraft to p.state.value.content)
        // A listing opened for editing stays the listing it is.
        val edit = compose(f, "102")
        send(edit, ComposeIntent.Close)
        assertEquals(102, edit.state.value.draftId)
    }

    @Test
    fun aPlaceThatIsOwedIsAPointOnTheMap() = runTest {
        // The app calls the place optional; the server publishes nothing without a point.
        val f = SellerFixture(this, config = SellerConfig(place = FieldRule.Optional), form = SIMPLE)
        f.placeRequired = true
        val p = compose(f)
        fill(p)
        send(p, ComposeIntent.SetPlace(ListingPlace("Riverside")), ComposeIntent.Publish)
        var s = p.state.value
        assertEquals(listOf(DraftIssue(ComposeField.Place, AttributeProblem.Missing)), s.refused)
        assertEquals(ComposeStep.Finish to FieldRule.Required, s.step to s.offer?.place)
        // From here on a name is not a place: the form says so itself and asks the server nothing.
        send(p, ComposeIntent.SetPlace(ListingPlace("Riverside, by the bridge")), ComposeIntent.Publish)
        s = p.state.value
        assertEquals(ComposeBlock.Incomplete to listOf(DraftIssue(ComposeField.Place, AttributeProblem.Missing)), s.block to s.issues)
        assertEquals(1, f.count(SellerOps.PUBLISH))
        send(p, ComposeIntent.SetPlace(ListingPlace("Riverside", latitude = "41.5", longitude = "44.8")), ComposeIntent.Publish)
        assertEquals(listOf(100), f.submissions)
        // Where the deployment says a place is owed the form knows from the start.
        val known = SellerFixture(this, config = SellerConfig(place = FieldRule.Optional), capabilities = { StapelResult.Ok(SellerCapabilities(placeRequired = true)) }, form = SIMPLE)
        val q = compose(known)
        fill(q)
        send(q, ComposeIntent.SetPlace(ListingPlace("Riverside")), ComposeIntent.Publish)
        assertEquals(ComposeBlock.Incomplete to 0, q.state.value.block to known.count(SellerOps.PUBLISH))
    }

    @Test
    fun aListingOffTheBoardIsSavedAndNotPublishedFromTheForm() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        f.draft(7, category = "12", title = "Lamp", description = "Works.", price = "45.00", images = listOf("stored/a"), status = ListingStatusEnum.Paused)
        val p = compose(f, "7")
        assertEquals(false, p.state.value.publishable)
        send(p, ComposeIntent.SetTitle("Lamps"), ComposeIntent.Publish)
        assertEquals(ComposeBlock.OffTheBoard to 0, p.state.value.block to f.count(SellerOps.PUBLISH))
        rest()
        assertEquals("Lamps", f.drafts.getValue(7).titleDraft)
    }

    @Test
    fun aSaveIsNeverOvertakenByANewerOne() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        fill(p)
        rest()
        assertEquals(1, f.count(SellerOps.CREATE))
        // A save is on its way when the seller moves on, writes more and moves on again: whoever asked for the
        // first save is gone, the save is not, and the newer one waits for its answer.
        val first = f.transport.holdNextLoosely(SellerOps.PATCH)
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"), ComposeIntent.GoTo(ComposeStep.Category))
        assertEquals(1, f.count(SellerOps.PATCH))
        send(p, ComposeIntent.SetTitle("Desk lamp, brass, heavy"), ComposeIntent.GoTo(ComposeStep.Finish))
        assertEquals(1, f.count(SellerOps.PATCH))
        // Publishing waits for it too.
        send(p, ComposeIntent.Publish)
        assertEquals(1 to 0, f.count(SellerOps.PATCH) to f.count(SellerOps.PUBLISH))
        first.complete(Unit)
        runCurrent()
        assertEquals(2 to 1, f.count(SellerOps.PATCH) to f.count(SellerOps.PUBLISH))
        assertEquals("Desk lamp, brass, heavy", f.drafts.getValue(100).titleDraft)
        assertEquals(listOf(SellerOps.PATCH, SellerOps.PATCH, SellerOps.PUBLISH), f.fake.calls.map { it.first }.filter { it == SellerOps.PATCH || it == SellerOps.PUBLISH })
    }

    @Test
    fun closingWaitsForASaveAndSaysSo() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        val held = f.transport.holdNext(SellerOps.CREATE)
        send(p, ComposeIntent.Close)
        advanceTimeBy(4_000.milliseconds)
        runCurrent()
        assertEquals(emptyList(), effects)
        advanceTimeBy(1_100.milliseconds)
        runCurrent()
        assertEquals(emptyList<ComposeEffect>() to LeaveState.NotSaved, effects to p.state.value.leaving)
        // The form leaves by itself once the save comes to its answer.
        held.complete(Unit)
        runCurrent()
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Closed), effects)
        assertEquals("Desk lamp", f.drafts.getValue(100).titleDraft)
    }

    @Test
    fun aSessionThatEndsLeavesTheFormToTheSameSeller() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        fill(p)
        rest()
        send(p, ComposeIntent.SetDescription("Works well. Brass."), ComposeIntent.SetAnswer("note", AttributeValue.Text("heavy")))
        val written = p.state.value.content
        val photos = p.state.value.photos
        // The session runs out before the form rested.
        f.sessions.value = SessionState.Unauthenticated(null)
        runCurrent()
        var s = p.state.value
        assertEquals(true to written, s.signInRequired to s.content)
        assertEquals(photos to 100, s.photos to s.draftId)
        // Nothing is saved or published as nobody.
        val calls = f.fake.calls.size
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"), ComposeIntent.Publish)
        rest()
        assertEquals(calls, f.fake.calls.size)
        // The same seller signs in again: the form is as it was left, and is saved to the same draft.
        f.sessions.value = SessionState.Authenticated(2, "u1")
        runCurrent()
        s = p.state.value
        assertEquals(false to written.copy(title = "Desk lamp, brass"), s.signInRequired to s.content)
        assertEquals(photos, s.photos)
        rest()
        assertEquals(listOf(100), f.drafts.keys.toList())
        assertEquals("Desk lamp, brass" to "Works well. Brass.", f.drafts.getValue(100).let { it.titleDraft to it.descriptionDraft })
        // Somebody else signing in after a session ended gets an empty form.
        f.sessions.value = SessionState.Unauthenticated(null)
        runCurrent()
        f.sessions.value = SessionState.Authenticated(3, "u2")
        runCurrent()
        s = p.state.value
        assertEquals(DraftContent() to null, s.content to s.draftId)
        assertEquals(emptyList(), s.photos)
    }

    @Test
    fun anotherAccountStartsWithAnEmptyForm() = runTest {
        val f = SellerFixture(this, form = SIMPLE)
        val p = compose(f)
        fill(p)
        rest()
        assertEquals(100, p.state.value.draftId)
        f.sessions.value = member(2)
        runCurrent()
        val s = p.state.value
        assertEquals(null to "", s.draftId to s.content.title)
        assertEquals(emptyList(), s.photos)
        send(p, ComposeIntent.SetTitle("Chair"))
        rest()
        // The new account's draft is its own, made as that account.
        assertEquals(2, f.count(SellerOps.CREATE))
        assertEquals("u2", f.transport.madeFor.last { it.first == SellerOps.CREATE }.second)
        fill(p)
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(101), f.submissions)
        assertEquals(setOf<String?>("u2"), f.transport.madeFor.filter { it.first == SellerOps.PATCH || it.first == SellerOps.PUBLISH }.map { it.second }.toSet())
        send(p, ComposeIntent.SetTitle("Chair"))
        // A session refreshed, or not settled for a moment, is the same seller: the form stays.
        f.sessions.value = SessionState.Undetermined
        f.sessions.value = SessionState.Authenticated(3, "u2")
        runCurrent()
        assertEquals("Chair", p.state.value.content.title)
    }

    @Test
    fun photosOverTheLimitAreCounted() = runTest {
        val f = SellerFixture(this, config = SellerConfig(photos = PhotoRules(max = 2), place = FieldRule.Off), form = SIMPLE)
        val p = compose(f)
        send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"), picture("b.jpg"), picture("c.jpg"))))
        assertEquals(1 to listOf("stored/a.jpg", "stored/b.jpg"), p.state.value.photosRefused to p.state.value.content.photos)
        val ids = p.state.value.photos.map { it.id }
        send(p, ComposeIntent.MovePhoto(ids[1], -1), ComposeIntent.RemovePhoto(ids[0]))
        assertEquals(listOf("stored/b.jpg"), p.state.value.content.photos)
    }

    @Test
    fun theAssistantAddsToWhatIsEmptyAndIsAskedOncePerSetOfPhotos() = runTest {
        val asked = mutableListOf<AssistRequest>()
        val assistant = ListingAssistant { request ->
            asked += request
            flow {
                emit(AssistUpdate.Suggestion(title = "Brass lamp"))
                emit(
                    AssistUpdate.Suggestion(
                        title = "Brass desk lamp", description = "A lamp.", categoryId = "12", categoryLabel = "Lamps",
                        answers = mapOf("note" to fields("""[{"type":"string","value":"shiny"}]""").single(), "nowhere" to fields("""[{"type":"string","value":"x"}]""").single()),
                    ),
                )
            }
        }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        val p = compose(f)
        assertEquals(AssistState.Idle, p.state.value.assist)
        send(p, ComposeIntent.SetDescription("Mine."), ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
        assertEquals(0, asked.size)
        rest()
        val request = asked.single()
        assertEquals(100 to listOf("stored/a.jpg"), request.draftId to request.photos)
        assertEquals("" to "Mine.", request.title to request.description)
        var s = p.state.value
        assertEquals(AssistState.Done, s.assist)
        // The later word replaces the assistant's earlier one; the seller's text is left alone.
        assertEquals("Brass desk lamp" to "Mine.", s.content.title to s.content.description)
        assertEquals("12" to "Lamps", s.content.categoryId to s.content.categoryLabel)
        assertEquals(mapOf<String, AttributeValue>("note" to AttributeValue.Text("shiny")), s.content.answers)
        assertEquals(setOf(ComposeField.Title, ComposeField.Category) to setOf("note"), s.assistedParts to s.assistedAnswers)
        assertEquals(3, s.assisted)
        // What it wrote is saved like anything else, and never asks it again; nor does the seller's typing.
        rest()
        assertEquals("Brass desk lamp", f.drafts.getValue(100).titleDraft)
        send(p, ComposeIntent.SetTitle("My lamp"), ComposeIntent.SetAnswer("note", AttributeValue.Text("mine")))
        rest()
        s = p.state.value
        assertEquals(1, asked.size)
        assertEquals(setOf(ComposeField.Category) to emptySet<String>(), s.assistedParts to s.assistedAnswers)
        // Another photo is another question; what the seller wrote stays.
        send(p, ComposeIntent.AddPhotos(listOf(picture("b.jpg"))))
        rest()
        assertEquals(2, asked.size)
        assertEquals(setOf("note"), asked.last().sellerFilled)
        assertEquals("My lamp", asked.last().title)
        assertEquals("My lamp" to AttributeValue.Text("mine"), p.state.value.content.title to p.state.value.content.answers["note"])
    }

    @Test
    fun theAssistantIsAskedOnlyAboutAPhotoTheSellerAdds() = runTest {
        val asked = mutableListOf<AssistRequest>()
        val assistant = ListingAssistant { request ->
            asked += request
            flow { emit(AssistUpdate.Suggestion(title = "Brass lamp")) }
        }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        // A listing on the board is opened: nothing asks the assistant, and nothing of the listing changes.
        f.draft(7, category = "12", title = "", description = "Works.", price = "45.00", images = listOf("stored/a", "stored/b"), status = ListingStatusEnum.Published)
        val p = compose(f, "7")
        rest()
        assertEquals(AssistState.Idle to "", p.state.value.assist to p.state.value.content.title)
        // Writing, moving a photo, taking one out, saving: none of it does either.
        send(p, ComposeIntent.SetDescription("Works well."), ComposeIntent.MovePhoto(p.state.value.photos.first().id, 1))
        rest()
        send(p, ComposeIntent.RemovePhoto(p.state.value.photos.first().id))
        rest()
        assertEquals(2, f.count(SellerOps.PATCH))
        // Publishing saves and publishes, and asks nobody.
        send(p, ComposeIntent.SetTitle("Lamp"), ComposeIntent.Publish)
        rest()
        assertEquals(listOf(7), f.submissions)
        assertEquals(emptyList(), asked)
        // The same listing opened again in another form: still nobody.
        val again = compose(f, "7")
        rest()
        send(again, ComposeIntent.SetDescription("Works."))
        rest()
        assertEquals(emptyList(), asked)
        // A photo the seller adds is what asks it, once the photo is stored.
        send(again, ComposeIntent.AddPhotos(listOf(picture("c.jpg"))))
        rest()
        assertEquals(listOf(listOf("stored/a", "stored/c.jpg")), asked.map { it.photos })
        // And it is not asked about that photo twice.
        send(again, ComposeIntent.SetDescription("Works well again."))
        rest()
        assertEquals(1, asked.size)
        // The seller may ask.
        send(again, ComposeIntent.AssistAgain)
        assertEquals(2, asked.size)
    }

    @Test
    fun aNewPhotoPublishedBeforeTheFormRestedAsksNoAssistant() = runTest {
        val asked = mutableListOf<AssistRequest>()
        val assistant = ListingAssistant { request ->
            asked += request
            flow { emit(AssistUpdate.Suggestion(title = "Brass lamp")) }
        }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        val p = compose(f)
        fill(p)
        // The save is answered and the publication is still under way: the moment the assistant would start.
        val held = f.transport.holdNext(SellerOps.PUBLISH)
        send(p, ComposeIntent.Publish)
        rest()
        assertEquals(100 to emptyList(), p.state.value.draftId to asked.toList())
        held.complete(Unit)
        rest()
        assertEquals(listOf(100), f.submissions)
        assertEquals(emptyList(), asked)
        assertEquals("Desk lamp", f.drafts.getValue(100).titleDraft)
        // Without drafts there is no saved listing to ask about: the assistant is not offered at all.
        val plain = SellerFixture(this, config = SellerConfig(assistance = true, drafts = false, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        assertEquals(AssistState.Off, compose(plain).state.value.assist)
    }

    @Test
    fun aPictureTheFormDidNotStoreNeverReachesTheListing() = runTest {
        // An assistant answers with pictures, in every place an answer has; the form takes none of them.
        val foreign = "stored/elsewhere.jpg"
        val assistant = ListingAssistant { _ ->
            flow {
                emit(
                    AssistUpdate.Suggestion(
                        answers = mapOf("note" to fields("""[{"type":"string","value":"$foreign"}]""").single(), "images_draft" to fields("""[{"type":"string","value":"$foreign"}]""").single(), "photos" to fields("""[{"type":"select","value":["$foreign"]}]""").single()),
                    ),
                )
            }
        }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        val p = compose(f)
        send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))), ComposeIntent.PickCategory("12", "Lamps"))
        rest()
        rest()
        assertEquals(AssistState.Done, p.state.value.assist)
        fun attached() = f.bodies(SellerOps.PATCH).map { (it as PatchedListingDraft).imagesDraft } + f.bodies(SellerOps.CREATE).map { Maybe.Present((it as ListingDraftRequest).imagesDraft) }
        assertTrue(attached().isNotEmpty() && attached().all { it == Maybe.Present(listOf("stored/a.jpg")) })
        // A listing opened with the address of somebody else's pictures in its notes: the notes are not pictures.
        val notes = fields("""[{"stapel_compose":{"token":"t","photos":["$foreign"],"images_draft":["$foreign"]},"images":["$foreign"]}]""").single()
        f.draft(7, category = "12", title = "Lamp", description = "Works.", price = "45.00", images = listOf("stored/a"), meta = notes)
        val q = compose(f, "7")
        assertEquals(listOf("stored/a"), q.state.value.content.photos)
        send(q, ComposeIntent.SetTitle("Lamps"), ComposeIntent.Publish)
        assertEquals(listOf("stored/a"), f.drafts.getValue(7).imagesDraft)
        // Whatever a form is made to show, the listing is given only what it holds or what was stored here.
        val set = checkNotNull(f.seller.photos(backgroundScope))
        set.adopt(listOf("stored/a", foreign))
        assertEquals(listOf("stored/a", foreign), set.items.value.stored)
        f.seller.save(7, DraftContent(title = "Lamps", photos = set.items.value.stored), null)
        assertEquals(listOf("stored/a"), f.drafts.getValue(7).imagesDraft)
        assertTrue(attached().none { (it as? Maybe.Present)?.value.orEmpty().contains(foreign) })
    }

    @Test
    fun anAssistantThatFailsIsNotAskedAgainUntilTheSellerAsks() = runTest {
        var asked = 0
        val assistant = ListingAssistant { _ ->
            asked++
            flow { emit(AssistUpdate.Failed(TransportFailure.Offline("assistant"))) }
        }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        val p = compose(f)
        send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
        rest()
        assertIs<AssistState.Failed>(p.state.value.assist)
        // Said where it happened; once the seller went on, only there.
        assertEquals(false to ComposeStep.Photos, p.state.value.assistPassed to p.state.value.step)
        send(p, ComposeIntent.Next)
        assertEquals(true to ComposeStep.Describe, p.state.value.assistPassed to p.state.value.step)
        send(p, ComposeIntent.SetTitle("Lamp"))
        rest()
        rest()
        assertEquals(1, asked)
        send(p, ComposeIntent.AssistAgain)
        assertEquals(2 to false, asked to p.state.value.assistPassed)
        send(p, ComposeIntent.AssistOptOut, ComposeIntent.AddPhotos(listOf(picture("b.jpg"))))
        rest()
        assertEquals(2 to AssistState.OptedOut, asked to p.state.value.assist)
        // The form was usable throughout.
        assertEquals("Lamp", p.state.value.content.title)
    }

    @Test
    fun anAssistantsAnswerTheFormRefusesIsNotTaken() = runTest {
        val assistant = ListingAssistant { _ ->
            flow { emit(AssistUpdate.Suggestion(answers = mapOf("note" to fields("""[{"type":"string","value":"far too long for it"}]""").single()))) }
        }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = SIMPLE)
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12"), ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
        rest()
        assertEquals(AssistState.Done to emptyMap<String, AttributeValue>(), p.state.value.assist to p.state.value.content.answers)
    }
}
