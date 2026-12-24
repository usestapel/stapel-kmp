@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.api.model.ListingEngagement
import stapel.listings.api.model.ListingEngagementBatch
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.error.ListingsErrorReason
import stapel.listings.internal.listingSpec
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.presentation.FavouriteEffect
import stapel.listings.presentation.FavouritesIntent
import stapel.listings.presentation.FavouritesPresenter
import stapel.listings.presentation.HeartsIntent
import stapel.listings.presentation.HeartsPresenter
import stapel.listings.presentation.ListingIntent
import stapel.listings.presentation.ListingPresenter
import stapel.mvi.paging.AppendStatus
import stapel.result.state.Resource
import stapel.session.SessionState
import stapel.testing.FakeAnswer

class PresenterTest {
    private suspend fun Fixture.signedIn(): Fixture = also { it.enter(Fixture.member(1)) }

    @Test
    fun aListingIsReadAndAskedForOnce() = runTest {
        val f = Fixture(this).signedIn()
        val p = ListingPresenter(f.listings, f.context, "7")
        assertTrue(p.state.value.loading)
        runCurrent()
        val listing = assertNotNull(p.state.value.listing)
        assertEquals("Desk lamp", listing.title)
        assertEquals(ListingPrice("45.00", "EUR"), listing.price)
        assertEquals(listOf("listing/a", "listing/b"), listing.photos)
        assertEquals("seller-1" to "12", listing.sellerId to listing.categoryId)
        assertEquals(false, p.state.value.loading)
        assertEquals(listOf(Ops.DETAIL), f.sent())
    }

    @Test
    fun aHeldListingIsShownAtOnceAndReadAgain() = runTest {
        val f = Fixture(this).signedIn()
        f.cache.write(listingSpec(7), detail(title = "Held"))
        advanceTimeBy(5.minutes)
        val gate = f.transport.holdNext(Ops.DETAIL)
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals("Held" to true, p.state.value.listing?.title to p.state.value.refreshing)
        gate.complete(Unit)
        runCurrent()
        assertEquals("Desk lamp" to false, p.state.value.listing?.title to p.state.value.refreshing)
    }

    @Test
    fun aHeldListingTheServerNoLongerGivesIsDropped() = runTest {
        val f = Fixture(this).signedIn()
        f.cache.write(listingSpec(7), detail())
        advanceTimeBy(5.minutes)
        f.fake.on(Ops.DETAIL) { notFound }
        f.fake.on(Ops.STATUS) { FakeAnswer.Value(gone(deleted = false)) }
        val gate = f.transport.holdNext(Ops.STATUS)
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertNull(p.state.value.listing, "it is off the screen while the reason is asked for")
        gate.complete(Unit)
        runCurrent()
        assertNull(p.state.value.listing)
        assertEquals(ListingAbsence.Withdrawn, p.state.value.absence)
        assertNull(p.state.value.error, "a listing that left the board is not a failure")
        assertNull(f.cache.peek(listingSpec(7)))
        assertEquals(1 to 1, f.count(Ops.DETAIL) to f.count(Ops.STATUS), "one answer is enough")
    }

    @Test
    fun aListingGoneForOneReaderIsReadForTheNext() = runTest {
        val f = Fixture(this).signedIn()
        f.cache.write(listingSpec(7), detail())
        advanceTimeBy(5.minutes)
        f.fake.on(Ops.DETAIL) { notFound }
        f.fake.on(Ops.STATUS) { FakeAnswer.Value(gone(deleted = false)) }
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals(ListingAbsence.Withdrawn, p.state.value.absence)
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail(title = "Its owner's")) }
        f.enter(Fixture.member(2))
        runCurrent()
        assertEquals("Its owner's" to null, p.state.value.listing?.title to p.state.value.absence)
    }

    @Test
    fun aFailedRefreshKeepsTheHeldListingAndSaysSo() = runTest {
        val f = Fixture(this).signedIn()
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        f.fake.on(Ops.DETAIL) { offline }
        p.dispatch(ListingIntent.Refresh)
        runCurrent()
        assertNotNull(p.state.value.listing)
        assertEquals(ListingsErrorReason.Network, p.state.value.error?.reason)
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail(title = "Back")) }
        p.dispatch(ListingIntent.Refresh)
        runCurrent()
        assertEquals("Back" to null, p.state.value.listing?.title to p.state.value.error)
    }

    @Test
    fun aListingThatCannotBeReadIsReadAgainOnRetry() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.DETAIL) { offline }
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals(ListingsErrorReason.Network, p.state.value.error?.reason)
        assertNull(p.state.value.absence, "offline says nothing about the listing")
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail()) }
        p.dispatch(ListingIntent.Refresh)
        runCurrent()
        assertNotNull(p.state.value.listing)
        assertNull(p.state.value.error)
    }

    @Test
    fun theReasonOfAnAbsenceIsAskedForOnce() = runTest {
        for ((answer, absence) in listOf(FakeAnswer.Value(gone(true)) to ListingAbsence.Removed, notFound to ListingAbsence.Unknown, offline to ListingAbsence.Unknown)) {
            val f = Fixture(this).signedIn()
            f.fake.on(Ops.DETAIL) { notFound }
            f.fake.on(Ops.STATUS) { answer }
            val p = ListingPresenter(f.listings, f.context, "7")
            runCurrent()
            assertEquals(absence to false, p.state.value.absence to p.state.value.loading)
            assertEquals(1, f.count(Ops.STATUS))
        }
    }

    @Test
    fun anAddressThatIsNoIdHasNoListingAndNothingIsAsked() = runTest {
        val f = Fixture(this).signedIn()
        val p = ListingPresenter(f.listings, f.context, "seven")
        p.dispatch(ListingIntent.Refresh)
        p.dispatch(ListingIntent.ToggleFavourite)
        runCurrent()
        assertEquals(ListingAbsence.Unknown to false, p.state.value.absence to p.state.value.loading)
        assertEquals(emptyList(), f.sent())
    }

    @Test
    fun theStatusTellsWhetherAListingIsOnTheBoard() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail(status = ListingStatusEnum.Archived)) }
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals(ListingStatus.Archived, p.state.value.listing?.status)
        assertEquals(listOf(ListingStatus.Published, ListingStatus.Other), ListingStatus.entries.filter { it.onBoard })
    }

    @Test
    fun signedOutTheListingIsReadAndNothingIsKept() = runTest {
        val f = Fixture(this, SessionState.Unauthenticated(null))
        f.cache.setAccount(null)
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail(favourite = null)) }
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals("Desk lamp", p.state.value.listing?.title)
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail(title = "Newer", favourite = null)) }
        p.dispatch(ListingIntent.Refresh)
        runCurrent()
        assertEquals("Newer", p.state.value.listing?.title, "a refresh works without an account too")
        f.fake.on(Ops.DETAIL) { offline }
        p.dispatch(ListingIntent.Refresh)
        runCurrent()
        assertEquals("Newer", p.state.value.listing?.title, "a failed refresh keeps the listing")
        assertEquals(ListingsErrorReason.Network to false, p.state.value.error?.reason to p.state.value.refreshing)
        val effect = async { p.effects.first() }
        p.dispatch(ListingIntent.ToggleFavourite)
        assertEquals(FavouriteEffect.SignInRequired, effect.await())
        assertEquals(false, p.state.value.favourite)
    }

    @Test
    fun theNextAccountIsNeverShownThePreviousOnesRow() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.DETAIL) { FakeAnswer.Value(detail(title = "Mine, a draft", status = ListingStatusEnum.Draft)) }
        val open = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals("Mine, a draft", open.state.value.listing?.title)
        f.fake.on(Ops.DETAIL) { offline }
        val gate = f.transport.holdNext(Ops.DETAIL)
        f.enter(Fixture.member(2))
        runCurrent()
        assertEquals(null to true, open.state.value.listing?.title to open.state.value.loading, "the open page drops it before anything is answered")
        gate.complete(Unit)
        val p = ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        for (page in listOf(open, p)) {
            assertNull(page.state.value.listing)
            assertNotNull(page.state.value.error)
        }
    }

    @Test
    fun thePageAndTheHeartsOfAListAgree() = runTest {
        val f = Fixture(this).signedIn()
        val page = ListingPresenter(f.listings, f.context, "7")
        val hearts = HeartsPresenter(f.listings, f.context)
        val card = ListingCard(7)
        runCurrent()
        assertEquals(false, hearts.state.value.saved(card))
        val gate = f.transport.holdNext(Ops.SAVE)
        page.dispatch(ListingIntent.ToggleFavourite)
        runCurrent()
        assertEquals(true to true, page.state.value.favourite to hearts.state.value.saved(card), "both, before the server answers")
        gate.complete(Unit)
        runCurrent()
        assertEquals(true to true, page.state.value.favourite to hearts.state.value.saved(card))
        assertTrue(hearts.state.value.saved(ListingCard(7, favourite = false)), "a row read before the change does not overrule it")
        hearts.dispatch(HeartsIntent.Toggle(card))
        runCurrent()
        assertEquals(false to false, page.state.value.favourite to hearts.state.value.saved(card))
        assertEquals(false, f.cache.peek(listingSpec(7))?.data?.isFavorited, "the held row follows")
    }

    @Test
    fun whatThePageReadsFillsTheHeartOfAList() = runTest {
        val f = Fixture(this).signedIn()
        f.saved += 7
        val hearts = HeartsPresenter(f.listings, f.context)
        ListingPresenter(f.listings, f.context, "7")
        runCurrent()
        assertEquals(true, hearts.state.value.saved(ListingCard(7)), "saved on another device")
    }

    @Test
    fun aRefusedHeartSaysWhyUntilDismissedOrTriedAgain() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.SAVE) { offline }
        val page = ListingPresenter(f.listings, f.context, "7")
        val hearts = HeartsPresenter(f.listings, f.context)
        runCurrent()
        page.dispatch(ListingIntent.ToggleFavourite)
        runCurrent()
        assertEquals(ListingsErrorReason.Network to false, page.state.value.favouriteError?.reason to page.state.value.favourite)
        page.dispatch(ListingIntent.DismissFavouriteError)
        hearts.dispatch(HeartsIntent.Toggle(ListingCard(8)))
        runCurrent()
        assertNull(page.state.value.favouriteError)
        assertNotNull(hearts.state.value.favouriteError)
        hearts.dispatch(HeartsIntent.DismissFavouriteError)
        runCurrent()
        assertNull(hearts.state.value.favouriteError)
    }

    @Test
    fun heartsAreRecalledForCardsThatDoNotSay() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.ENGAGEMENT) { FakeAnswer.Value(ListingEngagementBatch(mapOf("8" to ListingEngagement(0, false, true)))) }
        val hearts = HeartsPresenter(f.listings, f.context)
        hearts.dispatch(HeartsIntent.Recall(listOf(ListingCard(7, favourite = true), ListingCard(8))))
        runCurrent()
        assertEquals("8", f.fake.calls.single().second.query.single { it.first == "ids" }.second)
        assertTrue(hearts.state.value.saved(ListingCard(7, favourite = true)) && hearts.state.value.saved(ListingCard(8)))
    }

    private fun engaged(saved: Boolean) = FakeAnswer.Value(ListingEngagementBatch(mapOf("7" to ListingEngagement(0, false, saved), "8" to ListingEngagement(0, false, saved))))

    @Test
    fun theHeartsOfAListOnScreenAreAskedAboutAgainForTheNextReader() = runTest {
        val f = Fixture(this, SessionState.Unauthenticated(null))
        f.fake.on(Ops.ENGAGEMENT) { engaged(true) }
        val hearts = HeartsPresenter(f.listings, f.context)
        val card = ListingCard(8)
        hearts.dispatch(HeartsIntent.Recall(listOf(card)))
        runCurrent()
        assertEquals(0, f.count(Ops.ENGAGEMENT))
        f.enter(Fixture.member(1))
        runCurrent()
        assertEquals(1 to true, f.count(Ops.ENGAGEMENT) to hearts.state.value.saved(card))
        f.fake.on(Ops.ENGAGEMENT) { engaged(false) }
        f.enter(Fixture.member(2))
        runCurrent()
        assertEquals(2 to false, f.count(Ops.ENGAGEMENT) to hearts.state.value.saved(card))
    }

    @Test
    fun aHeartOfThePreviousReadersRowIsNotDrawnForTheNext() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.ENGAGEMENT) { engaged(true) }
        val hearts = HeartsPresenter(f.listings, f.context)
        val card = ListingCard(7, favourite = true)
        hearts.dispatch(HeartsIntent.Recall(listOf(card)))
        runCurrent()
        assertEquals(0 to true, f.count(Ops.ENGAGEMENT) to hearts.state.value.saved(card))
        f.enter(SessionState.Unauthenticated(null))
        runCurrent()
        assertEquals(false, hearts.state.value.saved(card), "nobody saved it")
        val gate = f.transport.holdNext(Ops.ENGAGEMENT)
        f.enter(Fixture.member(2))
        runCurrent()
        assertEquals(false, hearts.state.value.saved(card), "not known yet")
        assertEquals(false, HeartsPresenter(f.listings, f.context).state.value.saved(card), "nor by a list opened later")
        gate.complete(Unit)
        runCurrent()
        assertEquals(1 to true, f.count(Ops.ENGAGEMENT) to hearts.state.value.saved(card), "the server was asked although the row says something")
    }

    @Test
    fun heartsAskOnceWhenTheSessionIsReadAfterThem() = runTest {
        val f = Fixture(this, SessionState.Initializing)
        f.fake.on(Ops.ENGAGEMENT) { engaged(true) }
        val gate = f.transport.holdNext(Ops.ENGAGEMENT)
        HeartsPresenter(f.listings, f.context).dispatch(HeartsIntent.Recall(listOf(ListingCard(8))))
        runCurrent()
        f.enter(Fixture.member(1))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, f.count(Ops.ENGAGEMENT))
    }

    private fun FavouritesPresenter.ids() = state.value.rows.items.map { it.id }

    @Test
    fun savedListingsComePageByPage() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.SAVED) { call -> FakeAnswer.Value(if (call.query.any { it.first == "anchor" && it.second == "a2" }) page(3) else page(1, 2, next = "a2")) }
        val p = FavouritesPresenter(f.listings, f.context)
        runCurrent()
        assertEquals(listOf(1, 2), p.ids())
        assertNull(p.state.value.rows.total, "the size of a page is not the number of listings")
        p.dispatch(FavouritesIntent.LoadMore)
        runCurrent()
        assertEquals(listOf(1, 2, 3), p.ids())
        assertEquals(AppendStatus.EndReached, p.state.value.rows.append)
        assertEquals(false, p.state.value.empty)
    }

    @Test
    fun aRemovedListingLeavesAtOnceAndComesBackWhenRefused() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.SAVED) { FakeAnswer.Value(page(1, 2)) }
        val p = FavouritesPresenter(f.listings, f.context)
        runCurrent()
        f.fake.on(Ops.UNSAVE) { offline }
        val gate = f.transport.holdNext(Ops.UNSAVE)
        p.dispatch(FavouritesIntent.Remove(1))
        runCurrent()
        assertEquals(listOf(2), p.ids())
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 2), p.ids())
        assertNotNull(p.state.value.favouriteError)
        p.dispatch(FavouritesIntent.DismissFavouriteError)
        runCurrent()
        assertNull(p.state.value.favouriteError)
    }

    @Test
    fun aPageEmptiedByHandGivesWayToTheNextOne() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.SAVED) { call -> FakeAnswer.Value(if (call.query.any { it.first == "anchor" && it.second == "a2" }) page(2) else page(1, next = "a2")) }
        val p = FavouritesPresenter(f.listings, f.context)
        runCurrent()
        assertEquals(listOf(1) to 1, p.ids() to f.count(Ops.SAVED), "one page until it is asked for more")
        val gate = f.transport.holdNext(Ops.SAVED)
        p.dispatch(FavouritesIntent.Remove(1))
        runCurrent()
        assertEquals(emptyList<Int>() to false, p.ids() to p.state.value.empty, "nothing on the pages read so far is not nothing saved")
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(2) to false, p.ids() to p.state.value.empty)
        p.dispatch(FavouritesIntent.Remove(2))
        runCurrent()
        assertEquals(true, p.state.value.empty)
    }

    @Test
    fun aListingSavedElsewhereAppears() = runTest {
        val f = Fixture(this).signedIn()
        f.fake.on(Ops.SAVED) { FakeAnswer.Value(page(*f.saved.toIntArray())) }
        val p = FavouritesPresenter(f.listings, f.context)
        runCurrent()
        assertEquals(true, p.state.value.empty)
        f.listings.favourites.set(9, true)
        runCurrent()
        assertEquals(listOf(9), p.ids())
        assertEquals(2, f.count(Ops.SAVED))
        f.listings.favourites.set(9, false)
        f.listings.favourites.set(9, true)
        runCurrent()
        assertEquals(listOf(9) to 2, p.ids() to f.count(Ops.SAVED), "a listing on the pages is not read again")
    }

    @Test
    fun signedOutThereIsNothingToReadAndTheListFollowsTheReader() = runTest {
        val f = Fixture(this, SessionState.Unauthenticated(null))
        f.fake.on(Ops.SAVED) { FakeAnswer.Value(page(1)) }
        val p = FavouritesPresenter(f.listings, f.context)
        runCurrent()
        assertEquals(true, p.state.value.signInRequired)
        assertEquals(emptyList(), f.sent())
        f.enter(Fixture.member(1))
        runCurrent()
        assertEquals(false to listOf(1), p.state.value.signInRequired to p.ids())
        f.fake.on(Ops.SAVED) { offline }
        f.enter(Fixture.member(2))
        runCurrent()
        assertTrue(p.state.value.rows.content is Resource.Failed, "the previous reader's rows are gone")
        f.fake.on(Ops.SAVED) { FakeAnswer.Value(page(5)) }
        p.dispatch(FavouritesIntent.Retry)
        runCurrent()
        assertEquals(listOf(5), p.ids())
    }
}
