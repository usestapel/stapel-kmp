@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings

import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.api.model.FavoriteToggleResponse
import stapel.listings.api.model.ListingEngagement
import stapel.listings.api.model.ListingEngagementBatch
import stapel.listings.error.ListingsErrorReason
import stapel.listings.favourite.FavouriteOutcome
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class FavouritesTest {
    @Test
    fun aChangeShowsBeforeTheServerAnswers() = runTest {
        val f = Fixture(this)
        val gate = f.transport.holdNext(Ops.SAVE)
        val outcome = async { f.listings.favourites.toggle(7, shown = false) }
        runCurrent()
        assertEquals(true, f.listings.favourites.marks.value[7])
        assertEquals(false, outcome.isCompleted)
        gate.complete(Unit)
        assertEquals(FavouriteOutcome.Settled(true), outcome.await())
        assertEquals(true, f.listings.favourites.marks.value[7])
    }

    @Test
    fun aRefusedChangeIsUndone() = runTest {
        val f = Fixture(this)
        f.listings.favourites.set(7, true)
        f.fake.on(Ops.UNSAVE) { refusal("error.500.internal", 500) }
        val gate = f.transport.holdNext(Ops.UNSAVE)
        val outcome = async { f.listings.favourites.set(7, false) }
        runCurrent()
        assertEquals(false, f.listings.favourites.marks.value[7])
        gate.complete(Unit)
        assertIs<FavouriteOutcome.Failed>(outcome.await())
        assertEquals(true, f.listings.favourites.marks.value[7])
    }

    @Test
    fun aRefusedFirstChangeLeavesTheRowsOwnWord() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SAVE) { offline }
        val outcome = assertIs<FavouriteOutcome.Failed>(f.listings.favourites.toggle(7, shown = false))
        assertEquals(ListingsErrorReason.Network, outcome.error.reason)
        assertNull(f.listings.favourites.marks.value[7])
    }

    @Test
    fun theLastOfManyQuickTapsWinsAndWritesNeverOverlap() = runTest {
        val f = Fixture(this)
        val first = f.transport.holdNext(Ops.SAVE)
        val taps = List(5) { async { f.listings.favourites.toggle(7, shown = false) }.also { runCurrent() } }
        assertEquals(listOf(Ops.SAVE), f.sent(), "one write at a time")
        assertEquals(true, f.listings.favourites.marks.value[7], "five taps are an odd number of changes")
        launch { f.listings.favourites.toggle(7, shown = false) }
        runCurrent()
        assertEquals(false, f.listings.favourites.marks.value[7])
        first.complete(Unit)
        runCurrent()
        assertEquals(listOf(Ops.SAVE, Ops.UNSAVE), f.sent())
        assertEquals(false, f.listings.favourites.marks.value[7])
        assertEquals(emptySet(), f.saved)
        assertEquals(setOf<FavouriteOutcome>(FavouriteOutcome.Settled(false)), taps.map { it.await() }.toSet())
    }

    @Test
    fun aFailureOfAnOvertakenTapIsNotReported() = runTest {
        val f = Fixture(this)
        f.listings.favourites.set(7, true)
        f.fake.on(Ops.UNSAVE) { refusal("error.500.internal", 500) }
        val gate = f.transport.holdNext(Ops.UNSAVE)
        val off = async { f.listings.favourites.set(7, false) }
        runCurrent()
        val on = async { f.listings.favourites.set(7, true) }
        runCurrent()
        gate.complete(Unit)
        assertEquals(FavouriteOutcome.Settled(true), on.await())
        assertEquals(FavouriteOutcome.Settled(true), off.await())
        assertEquals(1, f.count(Ops.SAVE), "the server never lost it, so nothing is sent again")
    }

    @Test
    fun aWriteThatGotNoAnswerIsNotTrustedToHaveFailed() = runTest {
        val f = Fixture(this)
        f.listings.favourites.set(7, false)
        f.fake.on(Ops.SAVE) { f.saved += 7; offline }
        f.listings.favourites.set(7, true)
        assertEquals(false, f.listings.favourites.marks.value[7])
        f.listings.favourites.set(7, false)
        assertEquals(emptySet(), f.saved, "the server had saved it after all")
    }

    @Test
    fun savedAlreadyIsWhatWasAskedFor() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SAVE) { refusal("error.409.already_favorited", 409) }
        assertEquals(FavouriteOutcome.Settled(true), f.listings.favourites.set(7, true))
        assertEquals(true, f.listings.favourites.marks.value[7])
    }

    @Test
    fun theServersWordStandsOverTheWish() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SAVE) { FakeAnswer.Value(FavoriteToggleResponse(false, 7)) }
        assertEquals(FavouriteOutcome.Settled(false), f.listings.favourites.set(7, true))
        assertEquals(false, f.listings.favourites.marks.value[7])
    }

    @Test
    fun nobodySignedInIsAskedToSignInAndNothingIsSent() = runTest {
        val f = Fixture(this, SessionState.Unauthenticated(null))
        assertEquals(FavouriteOutcome.SignInRequired, f.listings.favourites.toggle(7, shown = false))
        assertEquals(emptyMap(), f.listings.favourites.marks.value)
        assertEquals(emptyList(), f.sent())
    }

    @Test
    fun aSessionStillBeingReadIsWaitedForAndAGuestMaySave() = runTest {
        val f = Fixture(this, SessionState.Initializing)
        val outcome = async { f.listings.favourites.set(7, true) }
        runCurrent()
        assertEquals(false, outcome.isCompleted)
        f.sessions.value = SessionState.Anonymous(1, "guest")
        assertEquals(FavouriteOutcome.Settled(true), outcome.await())
    }

    @Test
    fun aRefusedSessionAsksToSignInAndUndoesTheChange() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.SAVE) { refusal("error.401.unauthorized", 401) }
        assertEquals(FavouriteOutcome.SignInRequired, f.listings.favourites.set(7, true))
        assertNull(f.listings.favourites.marks.value[7])
    }

    @Test
    fun theNextReaderSeesNothingOfThePreviousOne() = runTest {
        val f = Fixture(this)
        f.listings.favourites.set(7, true)
        val gate = f.transport.holdNext(Ops.SAVE)
        launch { f.listings.favourites.set(8, true) }
        runCurrent()
        f.enter(Fixture.member(2))
        runCurrent()
        assertEquals(emptyMap(), f.listings.favourites.marks.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(emptyMap(), f.listings.favourites.marks.value, "a late answer to the previous reader is not the next one's")
    }

    private fun engagement(vararg saved: Pair<Int, Boolean?>) =
        FakeAnswer.Value(ListingEngagementBatch(saved.associate { (id, s) -> "$id" to ListingEngagement(0, false, s) }))

    @Test
    fun recallAsksOnlyAboutWhatIsNotKnownAndInBatches() = runTest {
        val f = Fixture(this)
        f.listings.favourites.set(1, true)
        f.fake.on(Ops.ENGAGEMENT) { engagement(2 to true, 3 to false, 4 to null) }
        f.listings.favourites.recall((1..150).toList())
        val asked = f.fake.calls.filter { it.first == Ops.ENGAGEMENT }.map { it.second.query.filter { q -> q.first == "ids" }.joinToString(",") { q -> q.second.orEmpty() }.split(",") }
        assertEquals(listOf(100, 49), asked.map { it.size })
        assertEquals("2", asked.first().first())
        assertEquals(mapOf(1 to true, 2 to true, 3 to false), f.listings.favourites.marks.value)
    }

    @Test
    fun recallIsSilentWithoutASession() = runTest {
        val f = Fixture(this, SessionState.Unauthenticated(null))
        f.listings.favourites.recall(listOf(1))
        assertEquals(emptyList(), f.sent())
    }

    @Test
    fun aReadThatStartedBeforeAWriteDoesNotOverruleIt() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.ENGAGEMENT) { engagement(7 to false) }
        val gate = f.transport.holdNext(Ops.ENGAGEMENT)
        launch { f.listings.favourites.recall(listOf(7)) }
        runCurrent()
        f.listings.favourites.set(7, true)
        gate.complete(Unit)
        runCurrent()
        assertEquals(true, f.listings.favourites.marks.value[7])
    }

    @Test
    fun aReadOfThePreviousReaderIsNotBelieved() = runTest {
        val f = Fixture(this)
        f.fake.on(Ops.ENGAGEMENT) { engagement(7 to true) }
        val gate = f.transport.holdNext(Ops.ENGAGEMENT)
        launch { f.listings.favourites.recall(listOf(7)) }
        runCurrent()
        f.enter(Fixture.member(2))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(emptyMap(), f.listings.favourites.marks.value)
    }
}
