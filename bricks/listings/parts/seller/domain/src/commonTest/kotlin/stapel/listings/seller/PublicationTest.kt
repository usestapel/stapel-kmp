package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import stapel.listings.model.ListingStatus

class PublicationTest {
    private val day = Instant.parse("2026-01-02T00:00:00Z")

    private fun standing(status: ListingStatus, moderation: ModerationState, changed: Int = 0) = Standing(status, moderation, day + changed.seconds)

    private val draft = standing(ListingStatus.Draft, ModerationState.NotSubmitted)
    private val attempt = Attempt(1, "k1", draft)

    @Test
    fun everyEventTakesEveryStateWhereTheTableSays() {
        val sent = Publication.Sent(attempt)
        val edited = Publication.Edited(attempt)
        val done = Publication.Published(attempt, ListingStatus.Pending)
        val states = listOf(Publication.Idle, sent, edited, done, Publication.Refused)
        val another = Attempt(2, "k2", draft)
        val out = standing(ListingStatus.Pending, ModerationState.Pending, 1)
        fun row(event: PublicationEvent) = states.map { it.next(event) }
        assertEquals(List(5) { Publication.Sent(another) }, row(PublicationEvent.Send(another)))
        assertEquals(listOf(Publication.Idle, done, edited, done, Publication.Refused), row(PublicationEvent.Taken(attempt, ListingStatus.Pending)))
        assertEquals(listOf(Publication.Idle, Publication.Refused, edited, done, Publication.Refused), row(PublicationEvent.Declined(attempt)))
        assertEquals(listOf(Publication.Idle, Publication.Idle, edited, done, Publication.Refused), row(PublicationEvent.NotSent(attempt, Publication.Idle)))
        assertEquals(states, row(PublicationEvent.Silence(attempt)))
        // What is said of another attempt says nothing of this one.
        for (event in listOf(PublicationEvent.Taken(another, ListingStatus.Pending), PublicationEvent.Declined(another), PublicationEvent.NotSent(another, Publication.Idle), PublicationEvent.Silence(another))) {
            assertEquals(states, row(event), "$event")
        }
        // Refused when sent again: the first request may still have been carried out, so the attempt stays open.
        val again = attempt.copy(number = 3, again = true)
        assertEquals(Publication.Sent(again), Publication.Sent(again).next(PublicationEvent.Declined(again)))
        assertEquals(listOf(Publication.Idle, done, edited, done, Publication.Refused), row(PublicationEvent.Read(out)))
        assertEquals(states, row(PublicationEvent.Read(draft)))
        // A write ends what was asked of the text before it: nothing said later makes that text this one.
        assertEquals(listOf(Publication.Idle, edited, edited, Publication.Idle, Publication.Idle), row(PublicationEvent.Written))
    }

    @Test
    fun aReadProvesAPublicationOnlyWhereNothingElseCouldHaveDoneIt() {
        val pending = ListingStatus.Pending
        val live = ListingStatus.Published
        fun proven(before: Standing, now: Standing) = before.publishedBy(now)
        // From off the board: whatever it went to, a quick verdict included.
        for (now in listOf(pending, live, ListingStatus.Rejected, ListingStatus.Blocked)) assertEquals(true, proven(draft, standing(now, ModerationState.Rejected, 1)), "$now")
        assertEquals(false, proven(draft, standing(ListingStatus.Draft, ModerationState.NotSubmitted, 1)))
        // On the board: asked about again, or changed with nobody else at work on it.
        val approved = standing(live, ModerationState.Approved)
        assertEquals(true, proven(approved, standing(live, ModerationState.Pending, 1)))
        assertEquals(true, proven(approved, standing(live, ModerationState.Approved, 1)))
        assertEquals(false, proven(approved, approved))
        assertEquals(false, proven(approved, standing(ListingStatus.Blocked, ModerationState.Rejected, 1)))
        // A verdict that was awaited is no publication.
        val awaiting = standing(live, ModerationState.Pending)
        assertEquals(true, proven(awaiting, standing(live, ModerationState.Pending, 1)))
        for (word in listOf(ModerationState.Approved, ModerationState.NeedsReview)) assertEquals(false, proven(awaiting, standing(live, word, 1)))
        assertEquals(false, proven(standing(pending, ModerationState.Pending), standing(live, ModerationState.Approved, 1)))
        // An appeal granted looks like a publication approved at once: not proven.
        assertEquals(false, proven(standing(ListingStatus.Blocked, ModerationState.Rejected), standing(live, ModerationState.Approved, 1)))
        assertEquals(true, proven(standing(ListingStatus.Blocked, ModerationState.Rejected), standing(pending, ModerationState.Pending, 1)))
        // A server that gives no time of change proves nothing by it.
        assertEquals(false, proven(approved.copy(changed = null), approved))
    }
}
