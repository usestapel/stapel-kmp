@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.Fixture
import stapel.listings.model.ListingStatus
import stapel.listings.seller.presentation.AssistState
import stapel.listings.seller.presentation.ComposeEffect
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.LeaveState
import stapel.listings.seller.presentation.SaveState
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.session.SessionState

private const val PLAIN = """[{"slug":"note","name":"Note","config":{"type":"string","maxLength":10}}]"""

/** Leaving the form, and what goes on around a publication: nothing written is lost in silence. */
class ComposeLeavingTest {
    private fun TestScope.compose(f: SellerFixture, address: String? = null): ComposePresenter = ComposePresenter(f.seller, f.context, address).also { runCurrent() }

    private fun TestScope.send(p: ComposePresenter, vararg intents: ComposeIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    private fun TestScope.pass(millis: Int) {
        advanceTimeBy(millis.milliseconds)
        runCurrent()
    }

    private fun TestScope.effects(p: ComposePresenter): List<ComposeEffect> = mutableListOf<ComposeEffect>().also { seen -> backgroundScope.launch { p.effects.collect { seen += it } } }

    private fun TestScope.fill(p: ComposePresenter) = send(
        p,
        ComposeIntent.AddPhotos(listOf(picture("a.jpg"))),
        ComposeIntent.SetTitle("Desk lamp"),
        ComposeIntent.SetDescription("Works well."),
        ComposeIntent.PickCategory("12", "Lamps"),
        ComposeIntent.SetPrice("45"),
    )

    @Test
    fun aFormThatCannotBeSavedStaysAndSaysSo() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        f.next(SellerOps.CREATE, Fate.Missed)
        send(p, ComposeIntent.Close)
        assertEquals(emptyList(), effects)
        assertEquals(LeaveState.NotSaved to "Desk lamp", p.state.value.leaving to p.state.value.content.title)
        // The seller stays, and closes again once the link is back.
        send(p, ComposeIntent.DismissNotices)
        assertNull(p.state.value.leaving)
        send(p, ComposeIntent.Close)
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Closed), effects)
        assertEquals("Desk lamp", f.drafts.getValue(100).titleDraft)
        // Or leaves all the same: that is their word, not a guess.
        fill(p)
        f.next(SellerOps.CREATE, Fate.Missed)
        send(p, ComposeIntent.Close, ComposeIntent.Leave)
        assertEquals(2 to DraftContent(), effects.size to p.state.value.content)
    }

    @Test
    fun aPhotoOrAnAnswerThatCannotBeStoredKeepsTheForm() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        f.uploader.failing["a.jpg"] = stapel.result.TransportFailure.Offline("test")
        fill(p)
        send(p, ComposeIntent.Close)
        assertEquals(emptyList<ComposeEffect>() to LeaveState.NotSaved, effects to p.state.value.leaving)
        send(p, ComposeIntent.RetryPhoto(p.state.value.photos.single().id), ComposeIntent.Close)
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Closed), effects)
    }

    @Test
    fun whatIsTypedWhileASaveIsSlowIsSavedBeforeTheFormIsLeft() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        val held = f.transport.holdNext(SellerOps.CREATE)
        pass(1401)
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"), ComposeIntent.Close)
        // Pressing again changes nothing: the wait is not started over.
        pass(3_000)
        send(p, ComposeIntent.Close)
        assertEquals(LeaveState.Waiting, p.state.value.leaving)
        pass(2_100)
        assertEquals(emptyList<ComposeEffect>() to LeaveState.NotSaved, effects to p.state.value.leaving)
        assertEquals("Desk lamp, brass", p.state.value.content.title)
        held.complete(Unit)
        runCurrent()
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Closed), effects)
        assertEquals("Desk lamp, brass", f.drafts.getValue(100).titleDraft)
    }

    @Test
    fun aFormTakenOffTheScreenIsStillSaved() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val p = ComposePresenter(f.seller, PresenterContext(scope), null)
        runCurrent()
        fill(p)
        val held = f.transport.holdNextLoosely(SellerOps.CREATE)
        pass(1401)
        // The save under way is not given up, and what was typed after it follows.
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"))
        scope.cancel()
        runCurrent()
        held.complete(Unit)
        runCurrent()
        assertEquals("Desk lamp, brass", f.drafts.values.single().titleDraft)
    }

    @Test
    fun closingWaitsForAPublicationAndNeverCancelsIt() = runTest {
        for (step in listOf(SellerOps.CREATE, SellerOps.PUBLISH)) {
            val f = SellerFixture(this, form = PLAIN)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            val held = f.transport.holdNextLoosely(step)
            send(p, ComposeIntent.Publish, ComposeIntent.Close)
            pass(5_100)
            assertEquals(LeaveState.Publishing to true, p.state.value.leaving to p.state.value.publishing)
            assertEquals(emptyList(), effects)
            held.complete(Unit)
            runCurrent()
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
            assertNull(p.state.value.leaving)
        }
    }

    @Test
    fun aPublicationGoesOnWhenTheSellerLeaves() = runTest {
        for (step in listOf(SellerOps.CREATE, SellerOps.PUBLISH)) {
            val f = SellerFixture(this, form = PLAIN)
            val p = compose(f)
            val effects = effects(p)
            fill(p)
            val held = f.transport.holdNextLoosely(step)
            send(p, ComposeIntent.Publish, ComposeIntent.Leave)
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Closed), effects)
            held.complete(Unit)
            runCurrent()
            assertEquals(listOf(100), f.submissions)
            // Nobody waits for the word any more; the form is ready for another listing.
            assertEquals(1 to DraftContent(), effects.size to p.state.value.content)
        }
        // One that could not be published is found in the form again.
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        fill(p)
        val held = f.transport.holdNextLoosely(SellerOps.CREATE)
        f.next(SellerOps.PUBLISH, Fate.Refused)
        send(p, ComposeIntent.Publish, ComposeIntent.Leave)
        held.complete(Unit)
        runCurrent()
        assertEquals("Desk lamp" to true, p.state.value.content.title to (p.state.value.publishError != null))
    }

    @Test
    fun aPublicationThatFailsWhileTheFormClosesIsSaidThere() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        val held = f.transport.holdNext(SellerOps.PUBLISH)
        f.next(SellerOps.PUBLISH, Fate.Refused)
        send(p, ComposeIntent.Publish, ComposeIntent.Close)
        held.complete(Unit)
        runCurrent()
        assertEquals(emptyList(), effects)
        assertEquals(null to true, p.state.value.leaving to (p.state.value.publishError != null))
        assertEquals("Desk lamp", p.state.value.content.title)
    }

    @Test
    fun whatIsTypedWhileAListingIsPublishedIsKeptAndNotCalledPublished() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        val held = f.transport.holdNext(SellerOps.PUBLISH)
        send(p, ComposeIntent.Publish)
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"))
        held.complete(Unit)
        runCurrent()
        assertEquals(emptyList(), effects)
        assertEquals("Desk lamp, brass" to ListingStatus.Pending, p.state.value.content.title to p.state.value.status)
        pass(1401)
        assertEquals("Desk lamp, brass", f.drafts.getValue(100).titleDraft)
        send(p, ComposeIntent.Publish)
        assertEquals(listOf<ComposeEffect>(ComposeEffect.Published(100, ListingStatus.Pending)), effects)
        assertEquals(f.versions[100], f.board[100])
    }

    @Test
    fun aSessionThatEndsBeforeTheSaveIsAnsweredPublishesNothing() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        val held = f.transport.holdNext(SellerOps.CREATE)
        pass(1401)
        send(p, ComposeIntent.SetTitle("Desk lamp, brass"), ComposeIntent.Publish)
        f.sessions.value = SessionState.Unauthenticated(null)
        runCurrent()
        held.complete(Unit)
        runCurrent()
        assertEquals(0, f.count(SellerOps.PUBLISH))
        assertEquals(false to "Desk lamp, brass", p.state.value.publishing to p.state.value.content.title)
        // The same seller is back: the form is saved and published as it stands.
        f.sessions.value = SessionState.Authenticated(2, "u1")
        runCurrent()
        send(p, ComposeIntent.Publish)
        assertEquals(1, effects.size)
        assertEquals("Desk lamp, brass", f.drafts.getValue(100).titleDraft)
        assertTrue(f.transport.madeFor.filter { it.first == SellerOps.PATCH || it.first == SellerOps.PUBLISH }.all { it.second == "u1" })
    }

    @Test
    fun anotherAccountsPublicationIsNeverMadeByTheFirstOnesPress() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        val effects = effects(p)
        fill(p)
        val held = f.transport.holdNext(SellerOps.CREATE)
        send(p, ComposeIntent.Publish)
        f.sessions.value = Fixture.member(2)
        runCurrent()
        held.complete(Unit)
        runCurrent()
        assertEquals(0 to emptyList<ComposeEffect>(), f.count(SellerOps.PUBLISH) to effects)
        assertEquals(DraftContent() to false, p.state.value.content to p.state.value.publishing)
    }

    @Test
    fun aRequestThatThrowsLeavesNothingOpen() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        fill(p)
        f.fake.on(SellerOps.CREATE) { throw IllegalStateException("private text") }
        send(p, ComposeIntent.Publish)
        assertEquals(false to true, p.state.value.publishing to (p.state.value.publishError != null))
        val failed = assertIs<SaveState.Failed>(p.state.value.save)
        assertTrue("private text" !in failed.error.toString())
        // Saving goes on.
        val g = SellerFixture(this, form = PLAIN)
        val q = compose(g)
        fill(q)
        pass(1401)
        g.fake.on(SellerOps.PATCH) { throw IllegalStateException("broken") }
        send(q, ComposeIntent.SetTitle("Desk"))
        pass(1401)
        g.restorePatch()
        send(q, ComposeIntent.SetTitle("Desk, brass"))
        pass(1401)
        assertEquals("Desk, brass", g.drafts.getValue(100).titleDraft)
    }

    @Test
    fun anAssistantIsStoppedByPublishing() = runTest {
        val word = kotlinx.coroutines.CompletableDeferred<Unit>()
        val assistant = ListingAssistant { _ -> flow { word.await(); emit(AssistUpdate.Suggestion(answers = mapOf("note" to stapel.listings.seller.attributes.fields("""[{"type":"string","value":"shiny"}]""").single()))) } }
        val f = SellerFixture(this, config = SellerConfig(assistance = true, place = FieldRule.Off), assistant = assistant, form = PLAIN)
        val p = compose(f)
        fill(p)
        pass(1401)
        assertEquals(AssistState.Working, p.state.value.assist)
        val held = f.transport.holdNext(SellerOps.PATCH)
        // Publishing waits for a save under way; what the assistant says in the meantime is not in the listing.
        send(p, ComposeIntent.SetTitle("Lamp"))
        pass(1401)
        send(p, ComposeIntent.Publish)
        word.complete(Unit)
        runCurrent()
        held.complete(Unit)
        runCurrent()
        assertEquals(listOf(100) to true, f.submissions to f.drafts.getValue(100).featuresDraft.isNullOrEmpty())
    }

    @Test
    fun anEditedPhotoHoldsPublishingFromTheMomentItIsReplaced() = runTest {
        val f = SellerFixture(this, form = PLAIN)
        val p = compose(f)
        fill(p)
        val photo = p.state.value.photos.single()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>().also { f.uploader.gates["b.jpg"] = it }
        val edited = ListingPicture(picture("b.jpg").source)
        send(p, ComposeIntent.ReplacePhoto(photo.id, edited), ComposeIntent.Publish)
        assertEquals(0 to 0, f.count(SellerOps.CREATE) to f.count(SellerOps.PUBLISH))
        // The copy it is drawn by comes later, and only to the picture it is of.
        send(p, ComposeIntent.PreviewPhoto(photo.id, picture("c.jpg"), "preview/c"))
        assertNull(p.state.value.photos.single().preview)
        send(p, ComposeIntent.PreviewPhoto(photo.id, edited, "preview/b"))
        assertEquals("preview/b", p.state.value.photos.single().preview)
        gate.complete(Unit)
        runCurrent()
        send(p, ComposeIntent.Publish)
        assertEquals(listOf("stored/b.jpg"), f.drafts.getValue(100).imagesDraft)
    }

    @Test
    fun aGatesOwnWriteIsNotThePublication() = runTest {
        // The app's gate touches the listing before it is published; the publication itself never arrives.
        lateinit var f: SellerFixture
        f = SellerFixture(this, form = PLAIN, gate = { id -> f.touch(id); StapelResult.Ok(Unit) })
        f.draft(7, category = "12", title = "Lamp", status = stapel.listings.api.model.ListingStatusEnum.Published)
        f.next(SellerOps.PUBLISH, Fate.Missed)
        val saved = (f.seller.open(7) as StapelResult.Ok).value
        assertIs<PublishResult.Failed>(f.seller.publish(7, saved))
        assertEquals(emptyList(), f.submissions)
        assertIs<PublishResult.Done>(f.seller.publish(7))
        assertEquals(listOf(7), f.submissions)
    }
}
