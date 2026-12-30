@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.api.model.FeatureDto
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ModerationStatus
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.ComposeEffect
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.LeaveState
import stapel.listings.seller.presentation.SaveState
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.wire.Maybe
import stapel.wire.WireJson

internal const val NOTE = """[{"slug":"note","name":"Note","config":{"type":"string","maxLength":10}}]"""

/** Two forms of one listing on one device, and a form that was left: one of them writes at a time, and none over a text it has not shown. */
class TwoFormsTest {
    private class Screen(val presenter: ComposePresenter, val scope: CoroutineScope, val effects: List<ComposeEffect>)

    private fun TestScope.screen(f: SellerFixture, address: String? = "7"): Screen {
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val p = ComposePresenter(f.seller, PresenterContext(scope), address)
        val effects = mutableListOf<ComposeEffect>()
        backgroundScope.launch { p.effects.collect { effects += it } }
        runCurrent()
        return Screen(p, scope, effects)
    }

    private fun TestScope.send(on: Screen, vararg intents: ComposeIntent) {
        intents.forEach(on.presenter::dispatch)
        runCurrent()
    }

    private fun TestScope.pass(millis: Int) {
        advanceTimeBy(millis.milliseconds)
        runCurrent()
    }

    private fun TestScope.leave(on: Screen) {
        send(on, ComposeIntent.Close)
        pass(5_001)
        send(on, ComposeIntent.Leave)
        on.scope.cancel()
        runCurrent()
    }

    private fun SellerFixture.listing(status: ListingStatusEnum = ListingStatusEnum.Draft, features: String? = null) {
        draft(
            7, category = "12", title = "v0", description = "Works.", price = "45.00", images = listOf("stored/a"), status = status,
            features = features?.let { mapOf("note" to WireJson.decodeFromString(FeatureDto.serializer(), it)) },
        )
        versions[7] = 0
    }

    private fun SellerFixture.title(): String? = drafts.getValue(7).titleDraft

    @Test
    fun theAnswerToAnOlderPublicationSaysNothingOfTheTextWrittenAfterIt() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(ListingStatusEnum.Published) }
        val first = screen(f)
        val slow = f.transport.holdNext(SellerOps.PUBLISH)
        send(first, ComposeIntent.SetTitle("v1"), ComposeIntent.Publish)
        leave(first)
        // The form opened again waits for the publication under way, and holds what came of it.
        val second = screen(f)
        assertTrue(second.presenter.state.value.loading)
        slow.complete(Unit)
        runCurrent()
        assertEquals("v1", second.presenter.state.value.content.title)
        send(second, ComposeIntent.SetTitle("v2"))
        pass(1401)
        f.next(SellerOps.PUBLISH, Fate.Missed)
        send(second, ComposeIntent.Publish)
        assertEquals(emptyList(), second.effects)
        assertNotNull(second.presenter.state.value.publishError)
        send(second, ComposeIntent.Publish)
        assertEquals("v2" to 2, f.title() to f.board[7])
        assertIs<ComposeEffect.Published>(second.effects.single())
    }

    @Test
    fun twoFormsThatPublishAtOncePublishOnce() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(ListingStatusEnum.Published) }
        val first = screen(f)
        val second = screen(f)
        val slow = f.transport.delayNext(SellerOps.PUBLISH)
        send(first, ComposeIntent.Publish)
        send(second, ComposeIntent.Publish)
        assertEquals(true, second.presenter.state.value.publishing)
        slow.complete(Unit)
        runCurrent()
        assertEquals(1, f.published.size)
        assertIs<ComposeEffect.Published>(first.effects.single())
        assertIs<ComposeEffect.Published>(second.effects.single())
        // Asked for again once the seller was told, it is a publication of its own.
        send(second, ComposeIntent.Publish)
        assertEquals(2, f.published.size)
    }

    @Test
    fun aFormThatWasLeftWritesNothingMore() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing() }
        val first = screen(f)
        val slow = f.transport.holdNext(SellerOps.PATCH)
        send(first, ComposeIntent.SetTitle("v1"))
        pass(1401)
        send(first, ComposeIntent.SetTitle("v1b"))
        leave(first)
        slow.complete(Unit)
        val second = screen(f)
        send(second, ComposeIntent.SetTitle("v2"))
        pass(1401)
        send(second, ComposeIntent.Publish)
        assertEquals(listOf("v1", "v2"), f.writings.map { it.title })
        assertEquals("v2" to f.versions[7], f.title() to f.board[7])
        assertIs<ComposeEffect.Published>(second.effects.single())
        // Left while it rested, with the save still to come.
        val third = screen(f)
        send(third, ComposeIntent.SetTitle("v3"))
        send(third, ComposeIntent.Leave)
        pass(3_000)
        third.scope.cancel()
        runCurrent()
        assertEquals("v2", f.title())
    }

    @Test
    fun aFormThatIsBehindNeitherSavesNorPublishesUntilItsSellerChose() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing() }
        val old = screen(f)
        val new = screen(f)
        send(new, ComposeIntent.SetTitle("v2"), ComposeIntent.Publish)
        assertIs<ComposeEffect.Published>(new.effects.single())
        // Not one word was typed here: what is on the board is still not what this form shows.
        send(old, ComposeIntent.Publish)
        assertEquals(true to emptyList(), old.presenter.state.value.behind to old.effects)
        assertEquals("v0" to false, old.presenter.state.value.content.title to old.presenter.state.value.publishing)
        send(old, ComposeIntent.SetTitle("mine"), ComposeIntent.Publish)
        pass(1401)
        send(old, ComposeIntent.Close)
        assertEquals("mine" to LeaveState.NotSaved, old.presenter.state.value.content.title to old.presenter.state.value.leaving)
        assertEquals("v2" to 1, f.title() to f.published.size)
        // The newer one takes the place of what was written here only when the seller says so.
        f.next(SellerOps.DRAFT, Fate.Lost)
        send(old, ComposeIntent.TakeNewer)
        assertEquals("mine" to true, old.presenter.state.value.content.title to old.presenter.state.value.behind)
        send(old, ComposeIntent.TakeNewer)
        assertEquals("v2" to false, old.presenter.state.value.content.title to old.presenter.state.value.behind)
        send(old, ComposeIntent.SetTitle("v3"), ComposeIntent.Publish)
        assertEquals("v3" to 2, f.title() to f.published.size)
    }

    @Test
    fun aFormThatIsBehindMayKeepItsOwn() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing() }
        val old = screen(f)
        val new = screen(f)
        val photo = new.presenter.state.value.photos.single().id
        send(new, ComposeIntent.RemovePhoto(photo), ComposeIntent.SetTitle("v2"))
        pass(1401)
        assertEquals(emptyList(), f.drafts.getValue(7).imagesDraft)
        send(old, ComposeIntent.SetTitle("mine"))
        pass(1401)
        assertEquals("v2" to true, f.title() to old.presenter.state.value.behind)
        send(old, ComposeIntent.KeepMine)
        pass(1401)
        // The photo the other form took out is this one's too.
        assertEquals("mine" to listOf("stored/a"), f.title() to f.drafts.getValue(7).imagesDraft)
        send(old, ComposeIntent.Publish)
        assertIs<ComposeEffect.Published>(old.effects.single())
        // Now the other one is behind.
        send(new, ComposeIntent.SetTitle("v4"))
        pass(1401)
        assertEquals("mine" to true, f.title() to new.presenter.state.value.behind)
    }

    @Test
    fun aFormFindsItsLostDraftWrittenByAnotherOne() = runTest {
        val f = SellerFixture(this, form = NOTE)
        f.next(SellerOps.CREATE, Fate.Lost)
        val made = screen(f, null)
        send(made, ComposeIntent.SetTitle("v1"))
        pass(1401)
        val opened = screen(f, "100")
        send(opened, ComposeIntent.SetTitle("v2"))
        pass(1401)
        send(made, ComposeIntent.SetTitle("v1b"))
        pass(1401)
        assertEquals(Triple(true, 100, "v2"), Triple(made.presenter.state.value.behind, made.presenter.state.value.draftId, f.drafts.getValue(100).titleDraft))
        send(made, ComposeIntent.TakeNewer)
        assertEquals("v2" to false, made.presenter.state.value.content.title to made.presenter.state.value.behind)
        assertEquals(listOf(100), f.drafts.keys.toList())
    }

    @Test
    fun oneThingAtATimeIsDoneToAListing() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(ListingStatusEnum.Published) }
        val form = screen(f)
        val slow = f.transport.delayNext(SellerOps.PUBLISH)
        send(form, ComposeIntent.Publish)
        val moved = async { f.seller.move(7, ListingStatus.Paused) }
        runCurrent()
        assertEquals(0, f.count(SellerOps.MOVE))
        slow.complete(Unit)
        runCurrent()
        assertEquals(StapelResult.Ok(ListingStatus.Paused), moved.await())
        assertEquals(ListingStatusEnum.Paused, f.drafts.getValue(7).status)
        assertIs<ComposeEffect.Published>(form.effects.single())
    }

    @Test
    fun whatTheAppsGateSavesIsTheFormsOwn() = runTest {
        lateinit var f: SellerFixture
        val asked = CompletableDeferred<Unit>()
        f = SellerFixture(this, form = NOTE, gate = PublishGate { id ->
            asked.complete(Unit)
            val held = (f.seller.open(id) as StapelResult.Ok).value
            f.seller.save(id, held.content.copy(description = "Checked."), null)
            StapelResult.Ok(Unit)
        })
        f.listing()
        val form = screen(f)
        send(form, ComposeIntent.Publish)
        assertTrue(asked.isCompleted)
        assertIs<ComposeEffect.Published>(form.effects.single())
        assertEquals("Checked.", f.drafts.getValue(7).descriptionDraft)
    }

    @Test
    fun aLostPublicationRefusedForComingTooOftenStaysOpen() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(ListingStatusEnum.Published) }
        val form = screen(f)
        f.next(SellerOps.PUBLISH, Fate.Late, Fate.Refused)
        send(form, ComposeIntent.Publish)
        send(form, ComposeIntent.Publish)
        assertEquals(2, f.count(SellerOps.PUBLISH))
        // The first request is carried out after all: the next press reads that, and sends nothing.
        f.land()
        send(form, ComposeIntent.Publish)
        assertEquals(2 to 1, f.count(SellerOps.PUBLISH) to f.published.size)
        assertIs<ComposeEffect.Published>(form.effects.single())
    }

    @Test
    fun anAppWithoutFormsPublishesAfterALostSaveAndSaysSo() = runTest {
        val f = SellerFixture(this, source = false).apply { listing(features = """{"type":"string","value":"old"}""") }
        val form = screen(f)
        f.next(SellerOps.PATCH, Fate.Lost)
        send(form, ComposeIntent.SetTitle("v1"))
        pass(1401)
        send(form, ComposeIntent.Publish)
        assertEquals("v1" to 1, f.title() to f.published.size)
        assertIs<ComposeEffect.Published>(form.effects.single())
        send(form, ComposeIntent.Close)
        assertEquals(ComposeEffect.Closed, form.effects.last())
    }

    @Test
    fun theAnswersOfACategoryAreNotSavedAsAnothersWhoseFormIsNotKnown() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(features = """{"type":"string","value":"old"}""") }
        val form = screen(f)
        send(form, ComposeIntent.PickCategory("13", "Chairs"))
        pass(1401)
        assertEquals("13" to emptyMap(), f.drafts.getValue(7).let { it.categoryId to it.featuresDraft })
        // The answer is still in the form, and leaving it says so.
        assertEquals(AttributeValue.Text("old"), form.presenter.state.value.content.answers["note"])
        send(form, ComposeIntent.Close)
        assertEquals(LeaveState.NotSaved, form.presenter.state.value.leaving)
        // A save in the listing's own category leaves alone what it cannot read.
        val g = SellerFixture(this).apply { listing(features = """{"type":"string","value":"old"}""") }
        val other = screen(g)
        send(other, ComposeIntent.SetTitle("v1"))
        pass(1401)
        assertEquals(Maybe.Absent, (g.bodies(SellerOps.PATCH).single() as PatchedListingDraft).featuresDraft)
        assertEquals(setOf("note"), g.drafts.getValue(7).featuresDraft?.keys)
    }

    @Test
    fun aStoredAnswerOfAnotherTypeThanItsFieldIsDroppedAndCounted() = runTest {
        val f = SellerFixture(this, form = """[{"slug":"note","name":"Since","config":{"type":"date"}}]""").apply { listing(features = """{"type":"string","value":"old"}""") }
        val form = screen(f)
        assertEquals(1 to emptyMap(), form.presenter.state.value.let { it.dropped to it.content.answers })
        send(form, ComposeIntent.Publish)
        assertIs<ComposeEffect.Published>(form.effects.single())
        assertEquals(emptyMap(), f.drafts.getValue(7).featuresDraft)
    }

    @Test
    fun aFormThatCouldNotReadItsListingMakesNoOther() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing() }
        f.next(SellerOps.DRAFT, Fate.Lost)
        val form = screen(f)
        send(form, ComposeIntent.Publish)
        assertEquals(setOf(7) to 0, f.drafts.keys.toSet() to f.published.size)
    }

    @Test
    fun aDraftThatCannotBeReadHidesNoOther() = runTest {
        val f = SellerFixture(this, form = NOTE)
        f.next(SellerOps.CREATE, Fate.Lost)
        val form = screen(f, null)
        send(form, ComposeIntent.SetTitle("v1"))
        pass(1401)
        // A newer draft, written elsewhere, that this client cannot read.
        f.draft(200, title = "other")
        f.next(SellerOps.DRAFT, Fate.Garbled)
        send(form, ComposeIntent.SetTitle("v2"))
        pass(1401)
        assertEquals("v2", f.drafts.getValue(100).titleDraft)
        assertEquals(1, f.count(SellerOps.CREATE))
    }

    /** An abandoned save moves the listing's time when it comes: with status and review as before, that is no publication. */
    @Test
    fun aSaveThatCameLateProvesNoPublication() = runTest {
        for (status in listOf(ListingStatusEnum.Published, ListingStatusEnum.Pending, ListingStatusEnum.Rejected, ListingStatusEnum.Blocked)) {
            val f = SellerFixture(this, form = NOTE).apply { listing(status) }
            val review = when (status) {
                ListingStatusEnum.Published -> ModerationStatus.Approved
                ListingStatusEnum.Pending -> ModerationStatus.Pending
                else -> ModerationStatus.Rejected
            }
            f.drafts[7] = f.drafts.getValue(7).copy(moderationStatus = review)
            val form = screen(f)
            f.next(SellerOps.PATCH, Fate.Late)
            send(form, ComposeIntent.SetTitle("v1"))
            pass(1401)
            f.next(SellerOps.PUBLISH, Fate.Missed)
            send(form, ComposeIntent.Publish)
            // The same text again, only later.
            f.land()
            assertEquals(0 to emptyList(), f.published.size to form.effects.toList(), "$status")
            send(form, ComposeIntent.Publish)
            assertEquals(1, f.published.size, "$status")
            assertIs<ComposeEffect.Published>(form.effects.single(), "$status")
        }
    }

    @Test
    fun aSaveThatCameLateOverANewerTextIsSaidBeforePublishing() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(ListingStatusEnum.Published) }
        val form = screen(f)
        f.next(SellerOps.PATCH, Fate.Late)
        send(form, ComposeIntent.SetTitle("v1"))
        pass(1401)
        send(form, ComposeIntent.SetTitle("v2"))
        pass(1401)
        f.land()
        assertEquals("v1", f.title())
        send(form, ComposeIntent.Publish)
        assertEquals(0 to emptyList(), f.published.size to form.effects.toList())
        assertEquals(true to "v2", form.presenter.state.value.let { it.behind to it.content.title })
        send(form, ComposeIntent.KeepMine, ComposeIntent.Publish)
        assertEquals("v2", f.title())
        assertEquals(f.versions[7], f.board[7])
        assertIs<ComposeEffect.Published>(form.effects.single())
    }

    @Test
    fun aSaveThatCameLateRightAfterTheSaveOfPublishingIsSaid() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing() }
        val form = screen(f)
        f.next(SellerOps.PATCH, Fate.Late)
        send(form, ComposeIntent.SetTitle("v1"))
        pass(1401)
        val slow = f.transport.holdNext(SellerOps.PATCH)
        send(form, ComposeIntent.SetTitle("v2"), ComposeIntent.Publish)
        f.land()
        slow.complete(Unit)
        runCurrent()
        assertEquals("v1" to 0, f.title() to f.published.size)
        assertEquals(true to emptyList(), form.presenter.state.value.behind to form.effects.toList())
    }

    @Test
    fun aSaveThatCameLateWhileTheListingWasBeingPublishedIsSaid() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { listing(ListingStatusEnum.Published) }
        val form = screen(f)
        f.next(SellerOps.PATCH, Fate.Late)
        send(form, ComposeIntent.SetTitle("v1"))
        pass(1401)
        send(form, ComposeIntent.SetTitle("v2"))
        pass(1401)
        val slow = f.transport.delayNext(SellerOps.PUBLISH)
        f.next(SellerOps.PUBLISH, Fate.Missed)
        send(form, ComposeIntent.Publish)
        f.land()
        slow.complete(Unit)
        runCurrent()
        assertEquals(true to emptyList(), form.presenter.state.value.behind to form.effects.toList())
        send(form, ComposeIntent.TakeNewer)
        assertEquals(false to "v1", form.presenter.state.value.let { it.behind to it.content.title })
    }

    @Test
    fun anEditFromAnotherDeviceIsSaidBeforePublishing() = runTest {
        for (gate in listOf(null, PublishGate { StapelResult.Ok(Unit) })) {
            val f = SellerFixture(this, form = NOTE, gate = gate).apply { listing(ListingStatusEnum.Published) }
            val form = screen(f)
            f.drafts[7] = f.drafts.getValue(7).copy(titleDraft = "elsewhere")
            send(form, ComposeIntent.Publish)
            assertEquals(Triple(true, 0, emptyList()), Triple(form.presenter.state.value.behind, f.published.size, form.effects.toList()))
        }
    }

    @Test
    fun keepingAFormWithoutItsCategorysFieldsKeepsNoAnswersOfAnother() = runTest {
        val f = SellerFixture(this).apply { listing() }
        val form = screen(f)
        f.forms["13"] = NOTE
        val other = screen(f)
        send(other, ComposeIntent.PickCategory("13", "Other"), ComposeIntent.SetAnswer("note", AttributeValue.Text("b")))
        pass(1401)
        assertEquals("13" to setOf("note"), f.drafts.getValue(7).let { it.categoryId to it.featuresDraft?.keys })
        send(form, ComposeIntent.SetTitle("mine"))
        pass(1401)
        send(form, ComposeIntent.KeepMine)
        pass(1401)
        assertEquals("12" to emptyMap(), f.drafts.getValue(7).let { it.categoryId to it.featuresDraft })
    }

    @Test
    fun keepingAFormKeepsItsAnswersToo() = runTest {
        fun note(text: String) = mapOf("note" to stapel.wire.WireJson.decodeFromString(stapel.listings.api.model.FeatureDto.serializer(), """{"type":"string","value":"$text"}"""))
        // With the category's form read, not read, and on an app that wires none.
        for ((form, source) in listOf(NOTE to true, null to true, null to false)) {
            val f = SellerFixture(this, form = form, source = source).apply { listing() }
            f.drafts[7] = f.drafts.getValue(7).copy(featuresDraft = note("mine"))
            val old = screen(f)
            f.drafts[7] = f.drafts.getValue(7).copy(featuresDraft = note("newer"), titleDraft = "newer")
            screen(f)
            send(old, ComposeIntent.SetTitle("mine"))
            pass(1401)
            assertEquals(true, old.presenter.state.value.behind, "$form $source")
            send(old, ComposeIntent.KeepMine)
            pass(1401)
            assertEquals("mine" to note("mine"), f.drafts.getValue(7).let { it.titleDraft to it.featuresDraft }, "$form $source")
            assertEquals(0 to mapOf<String, AttributeValue>("note" to AttributeValue.Text("mine")), old.presenter.state.value.let { it.dropped to it.content.answers })
            send(old, ComposeIntent.Close)
            assertEquals(listOf<ComposeEffect>(ComposeEffect.Closed), old.effects.toList(), "$form $source")
        }
    }

    @Test
    fun aCreationThatCannotBeReadIsNotRepeatedWhileItsDraftCannotBe() = runTest {
        val f = SellerFixture(this, form = NOTE)
        f.next(SellerOps.CREATE, Fate.Garbled)
        f.next(SellerOps.DRAFT, *Array(50) { Fate.Garbled })
        val form = screen(f, null)
        for (n in 1..5) {
            send(form, ComposeIntent.SetTitle("v$n"))
            pass(1401)
        }
        assertEquals(1, f.drafts.size)
        assertIs<SaveState.Failed>(form.presenter.state.value.save)
        f.fates.clear()
        send(form, ComposeIntent.SetTitle("v6"))
        pass(1401)
        assertEquals(1 to "v6", f.drafts.size to f.drafts.values.single().titleDraft)
    }

    @Test
    fun aListingAModeratorRefusedWaitsAgainWhereOthersGoOutAtOnce() = runTest {
        val f = SellerFixture(this, form = NOTE).apply { autoApprove = true; listing(ListingStatusEnum.Rejected) }
        f.drafts[7] = f.drafts.getValue(7).copy(moderationStatus = ModerationStatus.Rejected)
        val form = screen(f)
        send(form, ComposeIntent.Publish)
        assertEquals(ComposeEffect.Published(7, ListingStatus.Pending), form.effects.single())
    }
}
