package stapel.listings.seller

import kotlin.time.Instant
import stapel.listings.model.ListingStatus

/**
 * How a listing stood when the server was read.
 *
 * @property status its status.
 * @property moderation where it stood with the moderators.
 * @property changed when it last changed; every write moves it, a verdict and a publication too.
 */
internal data class Standing(val status: ListingStatus, val moderation: ModerationState, val changed: Instant?)

/**
 * One attempt to publish one listing as it was last saved. It stands for that text and no other: once the listing is
 * written again, a new press is a new attempt.
 *
 * @property key names the attempt, for the server to tell a repeat by; null when the app gave no id generator. The
 *   same attempt sent again keeps it.
 * @property before how the listing stood right before the attempt was sent.
 */
internal data class Attempt(val key: String?, val before: Standing)

/** What is known of publishing one listing. [next] is the only place that says a listing was published. */
internal sealed interface Publication {
    /** No attempt is open: nothing was asked, or what was asked is over. */
    data object Idle : Publication

    /** [attempt] was sent, and nothing has said what became of it: on its way, or its answer was lost. */
    data class Sent(val attempt: Attempt) : Publication

    /** The same, and the listing was written since: whatever became of the attempt, the text it stood for is not this one. */
    data class Edited(val attempt: Attempt) : Publication

    /** The server took it, with the text last saved: it waits for a verdict, is on the board, or has its verdict already. */
    data class Published(val status: ListingStatus) : Publication

    /** The server refused it: no publication. */
    data object Refused : Publication
}

/** What happens to a [Publication]. */
internal sealed interface PublicationEvent {
    /** [attempt] is being sent. */
    data class Send(val attempt: Attempt) : PublicationEvent

    /** The server answered that it took the attempt; the listing stands at [status]. */
    data class Taken(val status: ListingStatus) : PublicationEvent

    /** The server answered that it did not. */
    data object Declined : PublicationEvent

    /** The attempt never left: the session it was made in is gone. Things stand as they did before it, at [was]. */
    data class NotSent(val was: Publication) : PublicationEvent

    /** No answer, or one that cannot be read. */
    data object Silence : PublicationEvent

    /** The listing was read. */
    data class Read(val now: Standing) : PublicationEvent

    /** The listing was written, or may have been: saved, or moved by its seller. */
    data object Written : PublicationEvent
}

/** The transitions; the table is in `MODULE.md`. */
internal fun Publication.next(event: PublicationEvent): Publication = when (event) {
    is PublicationEvent.Send -> Publication.Sent(event.attempt)
    is PublicationEvent.Taken -> if (this is Publication.Sent) Publication.Published(event.status) else this
    PublicationEvent.Declined -> if (this is Publication.Sent) Publication.Refused else this
    is PublicationEvent.NotSent -> event.was
    PublicationEvent.Silence -> this
    is PublicationEvent.Read -> if (this is Publication.Sent && attempt.before.publishedBy(event.now)) Publication.Published(event.now.status) else this
    PublicationEvent.Written -> when (this) {
        is Publication.Sent -> Publication.Edited(attempt)
        is Publication.Edited -> this
        else -> Publication.Idle
    }
}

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
