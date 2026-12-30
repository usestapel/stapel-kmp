package stapel.listings.seller

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Instant
import stapel.listings.model.ListingStatus

/**
 * How a listing stood when the server was read.
 *
 * @property status its status.
 * @property moderation where it stood with the moderators.
 * @property changed when it last changed; every write moves it, a verdict and a publication too. Null when that time can
 *   prove nothing: a write of this app got no answer and may still come.
 */
internal data class Standing(val status: ListingStatus, val moderation: ModerationState, val changed: Instant?)

/**
 * One attempt to publish one listing as it was last saved. It stands for that text and no other: once the listing is
 * written again, a new press is a new attempt.
 *
 * @property number tells this sending from every other one of this app.
 * @property key names the attempt, for the server to tell a repeat by; null when the app gave no id generator. The
 *   same attempt sent again keeps it.
 * @property before how the listing stood right before the attempt was sent.
 * @property again it was sent before without an answer: that request may still be carried out.
 */
internal data class Attempt(val number: Int, val key: String?, val before: Standing, val again: Boolean = false)

/** What is known of publishing one listing. [next] is the only place that says a listing was published. */
internal sealed interface Publication {
    /** No attempt is open: nothing was asked, or what was asked is over. */
    data object Idle : Publication

    /** [attempt] was sent, and nothing has said what became of it: on its way, or its answer was lost. */
    data class Sent(val attempt: Attempt) : Publication

    /** The same, and the listing was written since: whatever became of the attempt, the text it stood for is not this one. */
    data class Edited(val attempt: Attempt) : Publication

    /** The server took [attempt], with the text last saved: it waits for a verdict, is on the board, or has its verdict already. */
    data class Published(val attempt: Attempt, val status: ListingStatus) : Publication

    /** The server refused it: no publication. */
    data object Refused : Publication
}

/** What happens to a [Publication]. An answer names the attempt it is to and says nothing of any other. */
internal sealed interface PublicationEvent {
    /** [attempt] is being sent. */
    data class Send(val attempt: Attempt) : PublicationEvent

    /** The server answered that it took [attempt]; the listing stands at [status]. */
    data class Taken(val attempt: Attempt, val status: ListingStatus) : PublicationEvent

    /** The server answered that it did not take [attempt]. */
    data class Declined(val attempt: Attempt) : PublicationEvent

    /** [attempt] never left: the session it was made in is gone. Things stand as they did before it, at [was]. */
    data class NotSent(val attempt: Attempt, val was: Publication) : PublicationEvent

    /** No answer to [attempt], or one that cannot be read. */
    data class Silence(val attempt: Attempt) : PublicationEvent

    /** The listing was read. */
    data class Read(val now: Standing) : PublicationEvent

    /** The listing was written, or may have been: saved, or moved by its seller. */
    data object Written : PublicationEvent
}

/** The transitions; the table is in `MODULE.md`. */
internal fun Publication.next(event: PublicationEvent): Publication = when (event) {
    is PublicationEvent.Send -> Publication.Sent(event.attempt)
    is PublicationEvent.Taken -> if (waitsFor(event.attempt)) Publication.Published(event.attempt, event.status) else this
    // Refused now says nothing of the request before it: the listing is still read before anything is sent.
    is PublicationEvent.Declined -> if (waitsFor(event.attempt) && !event.attempt.again) Publication.Refused else this
    is PublicationEvent.NotSent -> if (waitsFor(event.attempt)) event.was else this
    is PublicationEvent.Silence -> this
    is PublicationEvent.Read -> if (this is Publication.Sent && attempt.before.publishedBy(event.now)) Publication.Published(attempt, event.now.status) else this
    PublicationEvent.Written -> when (this) {
        is Publication.Sent -> Publication.Edited(attempt)
        is Publication.Edited -> this
        else -> Publication.Idle
    }
}

private fun Publication.waitsFor(attempt: Attempt): Boolean = this is Publication.Sent && this.attempt == attempt

private val OFF_THE_BOARD = setOf(ListingStatus.Draft, ListingStatus.Expired, ListingStatus.Archived)
private val PAST_PUBLICATION = setOf(ListingStatus.Published, ListingStatus.Rejected, ListingStatus.Blocked, ListingStatus.Paused, ListingStatus.Sold)

/**
 * Whether a listing that stood like this and stands like [now] was published in between, given that this client
 * wrote nothing else to it. True only when that is proven; anything a moderator could have done alone is no proof.
 */
internal fun Standing.publishedBy(now: Standing): Boolean {
    // Only a publication puts a listing in the queue or asks the moderators again.
    if (now.status == ListingStatus.Pending && status != ListingStatus.Pending) return true
    if (now.moderation == ModerationState.Pending && moderation != ModerationState.Pending) return true
    // A verdict that came at once: a listing that was off the board gets one only by being published first.
    if (status in OFF_THE_BOARD) return now.status in PAST_PUBLICATION
    // The rest leaves only the time of the last change to tell by. A verdict moves that too, and so does a moderator
    // at work on the listing: then it proves nothing.
    if (now.status != status || now.moderation != moderation || moderation == ModerationState.NeedsReview) return false
    return changed != null && now.changed != null && now.changed != changed
}

/** The publications of the listings one app writes, by listing. In memory only. */
internal class Publications {
    private val states = HashMap<Int, Publication>()

    operator fun get(id: Int): Publication = states[id] ?: Publication.Idle

    fun on(id: Int, event: PublicationEvent): Publication = get(id).next(event).also { states[id] = it }
}

/**
 * What one form knows of the listing it holds: how many times this app had written the listing when the form last
 * read or wrote it. A form that is behind neither writes nor publishes.
 */
internal class ListingCopy {
    var revision: Int = 0

    /** The pictures the listing held as this form read it: the form may keep them where another one took them out. */
    var pictures: Set<String> = emptySet()
}

/** In the context of an app's [PublishGate]: what the gate saves into the listing [id] is known to the form of [copy]. */
internal class GatedListing(val id: Int, val copy: ListingCopy) : AbstractCoroutineContextElement(GatedListing) {
    companion object Key : CoroutineContext.Key<GatedListing>
}
