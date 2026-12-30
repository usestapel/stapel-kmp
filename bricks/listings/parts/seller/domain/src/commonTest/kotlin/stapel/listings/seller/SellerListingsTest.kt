@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.listings.api.model.FeatureValidationResult
import stapel.listings.api.model.FeatureValidationResultStatus
import stapel.listings.api.model.ListingDraftRequest
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.error.ListingsErrorReason
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.FORM
import stapel.listings.seller.attributes.fields
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.wire.Maybe

class SellerListingsTest {
    private val schema = AttributeSchema.parse(fields(FORM))
    private val content = DraftContent(title = "Desk lamp", description = "Works well.", categoryId = "12", categoryLabel = "Lamps", price = "45", photos = listOf("stored/a"))

    private fun <T> StapelResult<T, *>.ok(): T = assertIs<StapelResult.Ok<T>>(this).value

    @Test
    fun aDraftIsCreatedWithItsTokenAndReadBack() = runTest {
        val f = SellerFixture(this)
        f.own("stored/a")
        val draft = f.seller.create(content.copy(answers = mapOf("kind" to AttributeValue.Choice(listOf("new")))), schema, "t-1").ok()
        assertEquals(100, draft.id)
        assertEquals(ListingStatus.Draft, draft.status)
        val sent = f.bodies(SellerOps.CREATE).single() as ListingDraftRequest
        assertEquals("USD", sent.currency)
        // Counted without a quantity it would be sold out from its first day.
        assertEquals(false to null, sent.countable to sent.stockQuantity)
        assertEquals("""{"stapel_compose":{"token":"t-1","category_label":"Lamps"}}""", sent.draftMeta.toString())
        assertEquals(setOf("kind"), sent.featuresDraft?.keys)
        // What the server keeps comes back as the same form.
        val opened = f.seller.open(100).ok()
        assertEquals(content.copy(price = "45", currency = "USD", answers = mapOf("kind" to AttributeValue.Choice(listOf("new")))), opened.content)
    }

    @Test
    fun centsAreShownOnlyWhenThereAreAnyAndTypedWithAPointOrAComma() = runTest {
        val f = SellerFixture(this)
        for ((id, price) in listOf("45.00", "45.50", "100", null).withIndex()) f.draft(id + 1, price = price)
        assertEquals(listOf("45", "45.50", "100", ""), List(4) { f.seller.open(it + 1).ok().content.price })
        f.own("stored/a")
        for (typed in listOf("1500,50", "1500.50", "1 500,50")) {
            f.seller.create(content.copy(price = typed), null, "t-$typed").ok()
            assertEquals("1500.50", (f.bodies(SellerOps.CREATE).last() as ListingDraftRequest).priceDraft?.text, typed)
        }
    }

    @Test
    fun aCreationThatWasNotAnsweredIsLookedForBeforeItIsRepeated() = runTest {
        val f = SellerFixture(this)
        f.own("stored/a")
        var created = 0
        f.fake.on(SellerOps.CREATE) { call ->
            val body = call.body as ListingDraftRequest
            check(created++ == 0) { "created twice" }
            // The draft is made; the answer is lost.
            f.draft(201, body.categoryId, body.titleDraft, meta = body.draftMeta)
            silence
        }
        f.draft(150, title = "Another draft", meta = JsonObject(mapOf("stapel_compose" to JsonObject(mapOf("token" to JsonPrimitive("other"))))))
        assertIs<StapelResult.Err<*>>(f.seller.create(content, null, "t-1"))
        val adopted = f.seller.create(content.copy(title = "Desk lamp, brass"), null, "t-1").ok()
        assertEquals(201, adopted.id)
        assertEquals("Desk lamp, brass", adopted.content.title)
        assertEquals(1 to 1, f.count(SellerOps.CREATE) to f.count(SellerOps.PATCH))
    }

    @Test
    fun aCreationThatNeverArrivedIsMadeAgainAndAFailedLookupCreatesNothing() = runTest {
        val f = SellerFixture(this)
        f.own("stored/a")
        val made = f.fake
        var answers = 0
        made.on(SellerOps.CREATE) { call ->
            if (answers++ == 0) silence else FakeAnswer.Value(f.draft(300, (call.body as ListingDraftRequest).categoryId))
        }
        assertIs<StapelResult.Err<*>>(f.seller.create(content, null, "t-1"))
        // Nothing says whether a draft exists while the list cannot be read: nothing is created on a guess.
        made.on(SellerOps.MINE) { silence }
        assertIs<StapelResult.Err<*>>(f.seller.create(content, null, "t-1"))
        assertEquals(1, f.count(SellerOps.CREATE))
        made.on(SellerOps.MINE) { FakeAnswer.Value(stapel.listings.api.model.PaginatedMyListingCardList(emptyList(), null, null, false, false, 0)) }
        assertEquals(300, f.seller.create(content, null, "t-1").ok().id)
        assertEquals(2, f.count(SellerOps.CREATE))
    }

    @Test
    fun aRefusedCreationIsAnAnswerAndIsNotLookedFor() = runTest {
        val f = SellerFixture(this)
        f.own("stored/a")
        f.fake.on(SellerOps.CREATE) { refusal("error.403.listing_anonymous_not_allowed", 403) }
        assertIs<StapelResult.Err<*>>(f.seller.create(content, null, "t-1"))
        assertIs<StapelResult.Err<*>>(f.seller.create(content, null, "t-1"))
        assertEquals(2 to 0, f.count(SellerOps.CREATE) to f.count(SellerOps.MINE))
    }

    @Test
    fun aSaveWritesWholeFieldsAndLeavesOutWhatItCannotVouchFor() = runTest {
        val f = SellerFixture(this)
        f.own("stored/a")
        f.draft(7, category = "12", title = "Old")
        val long = "x".repeat(256)
        f.seller.save(7, content.copy(title = long, price = "4,5x", noPrice = false), schema = null).ok()
        val first = f.bodies(SellerOps.PATCH).single() as PatchedListingDraft
        // The answers are replaced whole, so they are never sent before the form is known; a title the server
        // would refuse and a price that is not a number are left as they are there, and the form says so.
        assertEquals(Maybe.Absent, first.featuresDraft)
        assertEquals(Maybe.Absent, first.titleDraft)
        assertEquals(Maybe.Absent, first.priceDraft)
        assertEquals(Maybe.Present(listOf("stored/a")), first.imagesDraft)
        assertEquals(Maybe.Present("Works well."), first.descriptionDraft)

        f.seller.save(7, content.copy(noPrice = true, price = "", answers = mapOf("kind" to AttributeValue.Choice(listOf("new")), "age" to AttributeValue.Number(3.0))), schema).ok()
        val second = f.bodies(SellerOps.PATCH).last() as PatchedListingDraft
        assertEquals(Maybe.Present(null), second.priceDraft)
        // A hidden answer is not sent.
        assertEquals(setOf("kind"), assertIs<Maybe.Present<Map<String, *>?>>(second.featuresDraft).value?.keys)
        assertTrue(f.seller.open(7).ok().content.noPrice)
    }

    @Test
    fun aListingIsGivenOnlyPicturesStoredHereOrItsOwn() = runTest {
        val f = SellerFixture(this)
        f.own("stored/mine")
        f.draft(7, category = "12", title = "Lamp", images = listOf("stored/a", "stored/b"))
        f.draft(8, category = "12", title = "Chair", images = listOf("stored/chair"))
        fun sent(operation: String) = when (val body = f.bodies(operation).last()) {
            is PatchedListingDraft -> (body.imagesDraft as Maybe.Present).value
            is ListingDraftRequest -> body.imagesDraft
            else -> null
        }
        // Its own pictures in a new order, one stored here, one of another listing and one from nowhere.
        val asked = listOf("stored/b", "stored/chair", "stored/mine", "https://elsewhere.example/x.jpg", "stored/a")
        f.seller.save(7, content.copy(photos = asked), null).ok()
        assertEquals(listOf("stored/b", "stored/mine", "stored/a"), sent(SellerOps.PATCH))
        // A picture taken out is no longer the listing's.
        f.seller.save(7, content.copy(photos = listOf("stored/a")), null).ok()
        f.seller.save(7, content.copy(photos = listOf("stored/a", "stored/b")), null).ok()
        assertEquals(listOf("stored/a"), sent(SellerOps.PATCH))
        // A new listing holds nothing yet.
        f.seller.create(content.copy(photos = listOf("stored/chair", "stored/mine")), null, "t-9").ok()
        assertEquals(listOf("stored/mine"), sent(SellerOps.CREATE))
        // What one account stored is not another's to attach.
        f.sessions.value = SessionState.Authenticated(2, "u2")
        f.seller.save(8, content.copy(photos = listOf("stored/chair", "stored/mine")), null).ok()
        assertEquals(listOf("stored/chair"), sent(SellerOps.PATCH))
        // A listing this client has not read is read before it is written, so that nothing of it is dropped.
        f.draft(9, images = listOf("stored/nine"))
        f.seller.save(9, content.copy(photos = listOf("stored/nine", "stored/a")), null).ok()
        assertEquals(listOf("stored/nine"), sent(SellerOps.PATCH))
        f.draftHeard = { silence }
        f.draft(10, images = listOf("stored/ten"))
        assertIs<StapelResult.Err<*>>(f.seller.save(10, content.copy(photos = emptyList()), null))
        assertEquals(listOf("stored/ten"), f.drafts.getValue(10).imagesDraft)
    }

    @Test
    fun publishingAsksTheGateAndReportsTheStatus() = runTest {
        var allowed = false
        val f = SellerFixture(this, gate = { if (allowed) StapelResult.Ok(Unit) else StapelResult.Err(TransportFailure.Offline("contacts")) })
        f.draft(7, category = "12", title = "Lamp", images = listOf("stored/a"))
        assertIs<PublishResult.Failed>(f.seller.publish(7))
        assertEquals(0, f.count(SellerOps.PUBLISH))
        allowed = true
        assertEquals(PublishResult.Done(7, ListingStatus.Pending), f.seller.publish(7))
    }

    @Test
    fun aRefusedPublicationNamesWhatTheServerRefuses() = runTest {
        val f = SellerFixture(this)
        f.draft(7, category = "12", title = "Lamp", images = listOf("stored/a"))
        f.fake.on(SellerOps.PUBLISH) { refusal("stapel.http.400", 400) }
        f.verdict = listOf(
            FeatureValidationResult(slug = "kind", status = FeatureValidationResultStatus.ValidationFailed, error = stapel.listings.api.model.Error.of("mandatory_missing")),
            FeatureValidationResult(slug = "age", status = FeatureValidationResultStatus.ValidationFailed, error = stapel.listings.api.model.Error.of("above_maximum"), refValue = JsonPrimitive(30)),
            FeatureValidationResult(slug = "note", status = FeatureValidationResultStatus.Ok),
            FeatureValidationResult(slug = "location", status = FeatureValidationResultStatus.ValidationFailed, localizableError = "error.400.listing_location_required"),
            FeatureValidationResult(slug = "price", status = FeatureValidationResultStatus.ValidationFailed, localizableError = "error.400.listing_zero_price_not_allowed"),
            FeatureValidationResult(slug = "category_id", status = FeatureValidationResultStatus.ValidationFailed),
            FeatureValidationResult(slug = "description", status = FeatureValidationResultStatus.ValidationFailed, error = stapel.listings.api.model.Error.of("description_too_short"), refValue = JsonPrimitive(20)),
            FeatureValidationResult(slug = "_root", status = FeatureValidationResultStatus.ValidationFailed, error = stapel.listings.api.model.Error.of("invalid_rules")),
        )
        assertEquals(
            listOf(
                DraftIssue(ComposeField.Attribute, AttributeProblem.Missing, "kind"),
                DraftIssue(ComposeField.Attribute, AttributeProblem.Above, "age", 30.0),
                DraftIssue(ComposeField.Place, AttributeProblem.Missing),
                DraftIssue(ComposeField.Price, AttributeProblem.Refused),
                DraftIssue(ComposeField.Category, AttributeProblem.Missing),
                DraftIssue(ComposeField.Description, AttributeProblem.Below, bound = 20.0),
            ),
            assertIs<PublishResult.Refused>(f.seller.publish(7)).issues,
        )
        // The verdict does not look at the photos: a refusal that names nothing, of a draft without one, is about them.
        f.verdict = emptyList()
        f.draft(8, category = "12", title = "Lamp")
        f.fake.on(SellerOps.PUBLISH) { refusal("error.400.publish_validation_failed", 400) }
        assertEquals(listOf(DraftIssue(ComposeField.Photos, AttributeProblem.Missing)), assertIs<PublishResult.Refused>(f.seller.publish(8)).issues)
        assertEquals(emptyList(), assertIs<PublishResult.Refused>(f.seller.publish(7)).issues)
    }

    @Test
    fun aPublicationThatWasNotAnsweredIsReadBack() = runTest {
        val f = SellerFixture(this)
        f.draft(7, category = "12", title = "Lamp")
        // The server published; the answer was lost, then could not be read.
        f.publishHeard += silence
        assertEquals(PublishResult.Done(7, ListingStatus.Pending), f.seller.publish(7))
        f.draft(9, category = "12", title = "Lamp")
        f.publishHeard += garbled(SellerOps.PUBLISH)
        assertEquals(PublishResult.Done(9, ListingStatus.Pending), f.seller.publish(9))
        assertEquals(listOf(7, 9), f.submissions)
        // One the server never saw is not published, and may be asked for again.
        f.draft(8)
        f.fake.on(SellerOps.PUBLISH) { silence }
        assertIs<PublishResult.Failed>(f.seller.publish(8))
        f.restorePublish()
        assertEquals(PublishResult.Done(8, ListingStatus.Pending), f.seller.publish(8))
        assertEquals(listOf(7, 9, 8), f.submissions)
    }

    @Test
    fun aPublicationWithoutAnAnswerIsSettledBeforeItIsAskedForAgain() = runTest {
        val f = SellerFixture(this)
        f.draft(7, category = "12", title = "Lamp")
        // The answer is lost, and so is the look at the listing after it.
        f.publishHeard += silence
        f.draftHeard = { read -> silence.takeIf { read == 2 } }
        assertIs<PublishResult.Failed>(f.seller.publish(7))
        assertEquals(1, f.count(SellerOps.PUBLISH))
        // While the listing cannot be read nothing is asked again on a guess.
        f.draftHeard = { silence }
        assertIs<PublishResult.Failed>(f.seller.publish(7))
        assertEquals(1, f.count(SellerOps.PUBLISH))
        // Once it can, the first publication is found: one listing on its way, once.
        f.draftHeard = { null }
        assertEquals(PublishResult.Done(7, ListingStatus.Pending), f.seller.publish(7))
        assertEquals(1 to listOf(7), f.count(SellerOps.PUBLISH) to f.submissions)
    }

    @Test
    fun aPublicationWhoseCallerIsGoneBeforeTheAnswerStaysOpen() = runTest {
        val f = SellerFixture(this)
        f.draft(7, category = "12", title = "Lamp")
        // The server publishes; whoever asked is cancelled before the answer arrives.
        f.transport.holdNextLoosely(SellerOps.PUBLISH)
        val asked = launch { f.seller.publish(7) }
        runCurrent()
        assertEquals(listOf(7), f.submissions)
        asked.cancel()
        runCurrent()
        assertEquals(PublishResult.Done(7, ListingStatus.Pending), f.seller.publish(7))
        assertEquals(1 to listOf(7), f.count(SellerOps.PUBLISH) to f.submissions)
    }

    @Test
    fun aListingOnTheBoardShowsALostPublicationByHavingChanged() = runTest {
        val f = SellerFixture(this)
        f.draft(7, category = "12", title = "Lamp", status = ListingStatusEnum.Published)
        f.publishHeard += silence
        assertEquals(PublishResult.Done(7, ListingStatus.Published), f.seller.publish(7))
        assertEquals(listOf(7), f.submissions)
        // It did not change: the server never saw the publication, and the next one is carried out.
        f.fake.on(SellerOps.PUBLISH) { silence }
        assertIs<PublishResult.Failed>(f.seller.publish(7))
        f.restorePublish()
        assertEquals(PublishResult.Done(7, ListingStatus.Published), f.seller.publish(7))
        assertEquals(listOf(7, 7), f.submissions)
    }

    @Test
    fun aMoveAskedTwiceIsDoneOnce() = runTest {
        val f = SellerFixture(this)
        f.draft(7, status = ListingStatusEnum.Published)
        assertEquals(ListingStatus.Paused, f.seller.move(7, ListingStatus.Paused).ok())
        // The server refuses the repeat as a conflict; the listing is where it was asked to be.
        assertEquals(ListingStatus.Paused, f.seller.move(7, ListingStatus.Paused).ok())
        assertEquals(2, f.count(SellerOps.MOVE))
        // Back to the board may end in the queue: both are "there".
        f.fake.on(SellerOps.MOVE) { f.drafts[7] = f.drafts.getValue(7).copy(status = ListingStatusEnum.Pending); silence }
        assertEquals(ListingStatus.Pending, f.seller.move(7, ListingStatus.Published).ok())
        // A conflict of a listing that is somewhere else stays a refusal.
        f.fake.on(SellerOps.MOVE) { refusal("error.409.invalid_listing_transition", 409) }
        assertIs<StapelResult.Err<*>>(f.seller.move(7, ListingStatus.Sold))
        assertIs<StapelResult.Err<*>>(f.seller.move(7, ListingStatus.Other))
    }

    @Test
    fun aDeletionAskedTwiceIsDoneOnceAndALiveListingIsRefused() = runTest {
        val f = SellerFixture(this)
        f.draft(7)
        f.seller.delete(7).ok()
        f.seller.delete(7).ok()
        assertEquals(2, f.count(SellerOps.DELETE))
        f.fake.on(SellerOps.DELETE) { refusal("error.409.listing_cannot_delete_active", 409) }
        assertIs<StapelResult.Err<*>>(f.seller.delete(8))
    }

    @Test
    fun ownListingsAreReadByTabWithTheirMovesAndCounted() = runTest {
        val f = SellerFixture(this)
        f.draft(1, title = "Draft")
        f.draft(2, title = "Live", price = "10.00", images = listOf("stored/x"), status = ListingStatusEnum.Published)
        f.draft(3, title = "Paused", status = ListingStatusEnum.Paused)
        f.draft(4, status = ListingStatusEnum.Blocked)
        val active = f.seller.mine(MyListingsTab.Active).ok()
        val live = active.items.single()
        assertEquals("Live", live.title)
        assertEquals(ListingPrice("10.00", "USD"), live.price)
        assertEquals("stored/x", live.photo)
        assertEquals(listOf(ListingStatus.Paused, ListingStatus.Sold, ListingStatus.Archived), live.moves)
        assertNull(active.nextCursor)
        assertEquals(listOf(3), f.seller.mine(MyListingsTab.Archived).ok().items.map { it.id })
        assertEquals(listOf(1), f.seller.mine(MyListingsTab.Drafts).ok().items.map { it.id })
        assertEquals(MyCounters(active = 1, drafts = 1, archived = 1, removed = 1), f.seller.counters().ok())
    }

    @Test
    fun theOfferIsWhatTheAppSwitchedOnAndTheDeploymentAllows() = runTest {
        val open = SellerFixture(this, config = SellerConfig(place = FieldRule.Optional, contacts = FieldRule.Required))
        assertEquals(SellerOffer(drafts = true, maxPhotos = 10, photoRequired = true, photoEdit = true, assistance = false, price = FieldRule.Required, place = FieldRule.Optional, contacts = FieldRule.Required), open.seller.offer().ok())
        val narrowed = SellerFixture(
            this,
            config = SellerConfig(place = FieldRule.Optional, contacts = FieldRule.Required, assistance = true),
            capabilities = { StapelResult.Ok(SellerCapabilities(drafts = false, maxPhotos = 4, photoRequired = false, assistance = true, placeRequired = true, contacts = false)) },
        )
        // An assistant is offered only when the app wired one, whatever the switches say.
        assertEquals(SellerOffer(drafts = false, maxPhotos = 4, photoRequired = false, photoEdit = true, assistance = false, price = FieldRule.Required, place = FieldRule.Required, contacts = FieldRule.Off), narrowed.seller.offer().ok())
        val bare = SellerFixture(this, uploads = false)
        assertEquals(0 to false, bare.seller.offer().ok().let { it.maxPhotos to it.photoRequired })
        val silent = SellerFixture(this, capabilities = { StapelResult.Err(TransportFailure.Offline("capabilities")) })
        assertEquals(ListingsErrorReason.Network, assertIs<StapelResult.Err<stapel.listings.error.ListingsError>>(silent.seller.offer()).error.reason)
    }
}
