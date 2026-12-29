@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.Fixture
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.error.ListingsErrorReason
import stapel.listings.model.ListingStatus
import stapel.listings.presentation.MyListingsIntent
import stapel.listings.presentation.MyListingsPresenter
import stapel.listings.refusal
import stapel.result.state.Resource
import stapel.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MyListingsPresenterTest {
    private fun TestScope.mine(f: SellerFixture): MyListingsPresenter = MyListingsPresenter(f.listings, f.context).also { runCurrent() }

    private fun TestScope.send(p: MyListingsPresenter, vararg intents: MyListingsIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    private fun SellerFixture.stock() {
        draft(1, title = "Draft")
        draft(2, title = "Live", status = ListingStatusEnum.Published)
        draft(3, title = "Paused", status = ListingStatusEnum.Paused)
    }

    private val MyListingsPresenter.ids: List<Int> get() = state.value.rows.items.map { it.id }

    @Test
    fun tabsShowTheirListingsAndTheirNumbers() = runTest {
        val f = SellerFixture(this).also { it.stock() }
        val p = mine(f)
        assertEquals(listOf(2), p.ids)
        assertEquals(MyCounters(active = 1, drafts = 1, archived = 1, removed = 0), p.state.value.counters)
        assertEquals(false, p.state.value.removedShown)
        send(p, MyListingsIntent.Select(MyListingsTab.Drafts))
        assertEquals(MyListingsTab.Drafts to listOf(1), p.state.value.tab to p.ids)
        send(p, MyListingsIntent.Select(MyListingsTab.Archived))
        assertEquals(listOf(3), p.ids)
        // A number the server has not caught up on is never below what is on screen.
        f.fake.on(SellerOps.COUNTERS) { stapel.testing.FakeAnswer.Value(stapel.listings.api.model.MyCountersResponse(0, 0, 0, 0)) }
        send(p, MyListingsIntent.Refresh)
        assertEquals(1 to 0, p.state.value.count(MyListingsTab.Archived) to p.state.value.count(MyListingsTab.Active))
    }

    @Test
    fun aMoveIsShownOnlyAfterTheServerSaidSo() = runTest {
        val f = SellerFixture(this).also { it.stock() }
        val p = mine(f)
        val gate = f.transport.holdNext(SellerOps.MOVE)
        send(p, MyListingsIntent.Move(2, ListingStatus.Paused), MyListingsIntent.Move(2, ListingStatus.Paused))
        // Still on the board, busy; the second press did nothing.
        assertEquals(listOf(2) to setOf(2), p.ids to p.state.value.busy)
        assertEquals(1, f.count(SellerOps.MOVE))
        gate.complete(Unit)
        runCurrent()
        assertEquals(emptyList<Int>() to emptySet<Int>(), p.ids to p.state.value.busy)
        assertEquals(MyCounters(active = 0, drafts = 1, archived = 2, removed = 0), p.state.value.counters)
    }

    @Test
    fun aRefusedMoveSaysWhyAndChangesNothing() = runTest {
        val f = SellerFixture(this).also { it.stock() }
        val p = mine(f)
        f.fake.on(SellerOps.MOVE) { refusal("error.403.listing_not_owner", 403) }
        send(p, MyListingsIntent.Move(2, ListingStatus.Sold))
        assertEquals(listOf(2), p.ids)
        assertEquals(403, p.state.value.errors[2]?.status)
        send(p, MyListingsIntent.DismissError(2))
        assertTrue(p.state.value.errors.isEmpty())
    }

    @Test
    fun aDeletionWaitsForTheSellersWord() = runTest {
        val f = SellerFixture(this).also { it.stock() }
        val p = mine(f)
        // A listing on the board cannot be deleted, so the question is not even asked.
        send(p, MyListingsIntent.AskDelete(p.state.value.rows.items.single()))
        assertNull(p.state.value.deleting)
        send(p, MyListingsIntent.Select(MyListingsTab.Drafts))
        val draft = p.state.value.rows.items.single()
        send(p, MyListingsIntent.AskDelete(draft), MyListingsIntent.CancelDelete)
        assertEquals(0, f.count(SellerOps.DELETE))
        send(p, MyListingsIntent.AskDelete(draft), MyListingsIntent.ConfirmDelete)
        assertEquals(1, f.count(SellerOps.DELETE))
        assertEquals(emptyList(), p.ids)
        assertEquals(0, p.state.value.counters?.drafts)
        assertNull(p.state.value.deleting)
    }

    @Test
    fun onlyAMemberHasListingsAndEachAccountSeesItsOwn() = runTest {
        val f = SellerFixture(this, session = SessionState.Anonymous(1, "guest")).also { it.stock() }
        val p = mine(f)
        assertTrue(p.state.value.signInRequired)
        assertEquals(0, f.fake.calls.size)
        f.sessions.value = Fixture.member(2)
        runCurrent()
        assertEquals(false to listOf(2), p.state.value.signInRequired to p.ids)
        assertEquals("u2", f.transport.madeFor.last { it.first == SellerOps.MINE }.second)
        f.sessions.value = SessionState.Unauthenticated(null)
        runCurrent()
        assertEquals(true to emptyList(), p.state.value.signInRequired to p.ids)
        assertNull(p.state.value.counters)
    }

    @Test
    fun aListThatCannotBeReadSaysSo() = runTest {
        val f = SellerFixture(this).also { it.stock() }
        f.fake.on(SellerOps.MINE) { silence }
        f.fake.on(SellerOps.COUNTERS) { silence }
        val p = mine(f)
        val failed = assertIs<Resource.Failed>(p.state.value.rows.content)
        assertEquals(ListingsErrorReason.Network, (failed.error as stapel.listings.error.ListingsError).reason)
        assertTrue(p.state.value.countersFailed)
        assertNull(p.state.value.count(MyListingsTab.Active))
    }
}
