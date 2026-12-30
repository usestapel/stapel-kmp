package stapel.listings.seller

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import stapel.listings.StapelListings
import stapel.listings.api.ListingsApi
import stapel.listings.api.model.FeatureDto
import stapel.listings.api.model.FeatureValidationResult
import stapel.listings.api.model.FeatureValidationResultStatus
import stapel.listings.api.model.ListListingsMyListingsDirection
import stapel.listings.api.model.ListListingsMyListingsStatusItem
import stapel.listings.api.model.ListingDraft
import stapel.listings.api.model.ListingDraftRequest
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ListingTransitionRequest
import stapel.listings.api.model.ModerationStatus
import stapel.listings.api.model.MyListingCard
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.api.model.PublishResponse
import stapel.listings.error.ListingsError
import stapel.listings.error.ListingsErrorReason
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.bare
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.result.map
import stapel.result.mapError
import stapel.session.SessionState
import stapel.wire.CallAccount
import stapel.wire.Decimal
import stapel.wire.Maybe
import stapel.wire.Page
import stapel.wire.PageCursor
import stapel.wire.WireJson

/**
 * The seller's side of the listings: a listing being written, publishing, and the seller's own listings with what
 * may be done to each. Everything here needs a session; nothing is kept on the device.
 *
 * A lost answer is not repeated blindly (what is guaranteed and what is not, without a key in the contract, is in
 * `MODULE.md`): a new draft carries a token and is looked for before it is created a second time; a save writes
 * whole fields; a publication that got no answer stays open and the listing is read before it is sent again;
 * a move and a deletion that the server refuses as already done are read back and count as done.
 *
 * A listing is given only pictures this client stored as the same account or that the listing already holds.
 *
 * One per app, next to the [StapelListings] it is built on (`listingsSellerModule()` is one way to make it).
 *
 * @param listings the listings library: its client, and its listings, which are read again after a change made here.
 * @param sessions who the seller is.
 * @param clock stamps what was read.
 * @param scope the app's scope: a save or a publication under way outlives the form it was asked for in.
 * @param setup what the seller's side is wired with; by default nothing optional is.
 */
public class SellerListings(
    private val listings: StapelListings,
    internal val sessions: StateFlow<SessionState>,
    internal val clock: Clock,
    internal val scope: CoroutineScope,
    private val setup: SellerSetup = SellerSetup(),
) {
    private val api: ListingsApi = listings.api

    /** Tokens of drafts whose creation may have reached the server without an answer. */
    private val unanswered = HashSet<String>()

    /** Those of [unanswered] whose creation was answered in a way this client cannot read: so may be the draft. */
    private val unreadable = HashSet<String>()

    /** The drafts such a creation turned out to have made, by token: every later write of that form goes there. */
    private val found = HashMap<String, Int>()
    private val tokens = HashMap<Int, String>()

    /** What is known of publishing each listing: the one place that says "published". */
    private val publications = Publications()

    /** One thing at a time is done to a listing, whoever asks: two forms, a form that was left, the list of listings. */
    private val turns = HashMap<Int, Mutex>()

    /** How many times this app wrote the text of each listing, a write without an answer included. */
    private val revisions = HashMap<Int, Int>()

    /** The listing as the last save of it was answered; nothing was done to it since. */
    private val fresh = HashMap<Int, SellerDraft>()

    /** Listings a write of which got no answer from the server: it may carry it out at any time from then on. */
    private val adrift = HashSet<Int>()

    /** What each listing says, as the server answered last; not known after a write without an answer. */
    private val told = HashMap<Int, DraftContent>()
    private var attempts = 0

    /** The pictures this client stored, by the account each was stored as. */
    private val uploaded = HashMap<String, MutableSet<String>>()

    /** The pictures each listing holds, as the server last answered for it. */
    private val held = HashMap<Int, Set<String>>()

    /** The app's switches. */
    public val config: SellerConfig get() = setup.config

    internal val assistant: ListingAssistant? get() = setup.assistant

    internal val terms: ListingTermsSource? get() = setup.terms

    /** What a seller is offered here, once the deployment has said what it allows. */
    public suspend fun offer(): StapelResult<SellerOffer, ListingsError> = setup.capabilities.read()
        .map { offerOf(setup.config, it, uploads = setup.uploader != null && setup.account != null, assistant = setup.assistant != null) }
        .mapError { ListingsError.of(it) }

    /** The form of the category [categoryId]; null when the app has wired no source of forms. */
    public suspend fun schema(categoryId: String): StapelResult<AttributeSchema?, ListingsError> {
        val source = setup.fields ?: return StapelResult.Ok(null)
        return source.fields(categoryId).map { AttributeSchema.parse(it, terms = setup.terms != null) }.mapError { ListingsError.of(it) }
    }

    /** A token for a draft about to be created; null when the app gave no id generator. */
    public fun newToken(): String? = setup.ids?.uuid()

    /** The photos of one form, living in [scope]; null when the app has wired no uploader. */
    public fun photos(scope: CoroutineScope): ListingPhotos? {
        val uploader = setup.uploader ?: return null
        val account = setup.account ?: return null
        return ListingPhotos(uploader, account, setup.config.photoPurpose, scope, stored = ::uploaded)
    }

    /** The listing [id] as its seller edits it, once what is being done to it here is done. */
    public suspend fun open(id: Int): StapelResult<SellerDraft, ListingsError> = open(id, null)

    /** The same for a form: [copy] is then as new as the answer. */
    internal suspend fun open(id: Int, copy: ListingCopy?): StapelResult<SellerDraft, ListingsError> = inTurn(id) {
        read(id).also {
            if (it is StapelResult.Ok && copy != null) {
                copy.revision = revision(id)
                copy.pictures = it.value.content.photos.toSet()
            }
        }
    }

    /** How many times this app wrote the listing [id]. */
    internal fun revision(id: Int): Int = revisions[id] ?: 0

    /** The draft made with [token], when this app knows of one. */
    internal fun madeWith(token: String?): Int? = found[token]

    /** What the listing [id] says, as the server answered last; null when that is not known. */
    internal fun told(id: Int): DraftContent? = told[id]

    private fun ListingCopy?.behind(id: Int): Boolean = this != null && revision != revision(id)

    private suspend fun <T> inTurn(id: Int, block: suspend () -> T): T = turns.getOrPut(id) { Mutex() }.withLock { block() }

    private suspend fun read(id: Int): StapelResult<SellerDraft, ListingsError> =
        api.getListingsDraft(id).map { answer ->
            val before = told[id]
            // Somebody else wrote it, or a write this app had given up on came through after a newer one: every form is behind.
            taken(answer).also { if (before != null && before.plain() != it.content.plain()) overtaken(id) }
        }.mapError { ListingsError.of(it) }

    private fun overtaken(id: Int) {
        publications.on(id, PublicationEvent.Written)
        fresh -= id
        revisions[id] = revision(id) + 1
    }

    /** Notes that this client stored the picture [ref] as [account]. */
    internal fun uploaded(account: CallAccount, ref: String) {
        uploaded.getOrPut(account.name) { HashSet() } += ref
    }

    /** The listing as the server answered it just now, noted. */
    private fun taken(answer: ListingDraft): SellerDraft {
        val draft = answer.toDraft()
        held[draft.id] = draft.content.photos.toSet()
        told[draft.id] = draft.content
        // Whoever writes a draft next, the form that made it finds it by its token.
        compose(answer.draftMeta)?.text(TOKEN)?.let { token ->
            found[token] = draft.id
            tokens[draft.id] = token
        }
        return draft
    }

    /**
     * The pictures of [photos] a listing may be given, in their order: the ones this client stored as the account
     * the call is made as, and the ones the listing holds already ([has]). Anything else is left out.
     */
    private suspend fun attachable(photos: List<String>, has: Set<String>): List<String> {
        val account = currentCoroutineContext()[CallAccount] ?: setup.account?.current()
        val own = account?.let { uploaded[it.name] }.orEmpty()
        return photos.filter { it in has || it in own }
    }

    /**
     * Creates a draft holding [content]. Asked again with the same [token] after no answer came, the draft the
     * first call may have made is looked for among the newest ones and written to instead.
     *
     * @param schema the form of the picked category; without it the answers are not sent.
     */
    public suspend fun create(content: DraftContent, schema: AttributeSchema?, token: String?): StapelResult<SellerDraft, ListingsError> =
        checkNotNull(create(content, schema, token, null)) { "no form, nothing to be behind" }

    /** The same for a form; null when the draft turns out to be there and another form wrote it since. [answers] as in [save]. */
    internal suspend fun create(
        content: DraftContent,
        schema: AttributeSchema?,
        token: String?,
        copy: ListingCopy?,
        answers: Map<String, JsonObject>? = null,
    ): StapelResult<SellerDraft, ListingsError>? {
        if (token != null) {
            found[token]?.let { id ->
                val answer = save(id, content, schema, token, copy, answers)
                // A draft that is gone meanwhile holds nothing to come back to.
                if ((answer as? StapelResult.Err)?.error?.reason == ListingsErrorReason.NotFound) found -= token
                return answer
            }
            if (token in unanswered) {
                when (val lost = find(token)) {
                    is StapelResult.Err -> return lost
                    is StapelResult.Ok -> lost.value?.let { id ->
                        // Remembered whatever becomes of the save: a form that asks again must come back to this draft.
                        found[token] = id
                        return save(id, content, schema, token, copy, answers)
                    }
                }
            }
        }
        token?.let { unanswered += it }
        val features = schema?.features(content)
        val answer = api.createListings(
            ListingDraftRequest(
                categoryId = content.categoryId,
                currency = content.currency ?: setup.config.currency,
                titleDraft = content.title.trim().takeIf { it.fits() },
                descriptionDraft = content.description,
                priceDraft = content.decimalPrice(),
                imagesDraft = attachable(content.photos, emptySet()),
                // The form asks for no quantity, and the server takes a counted listing without one for sold out.
                countable = false,
                locationIdDraft = content.place?.id,
                locationLabelDraft = content.place?.label?.takeIf { it.fits() },
                latDraft = content.place?.latitude?.let(::decimal),
                lonDraft = content.place?.longitude?.let(::decimal),
                featuresDraft = features,
                draftMeta = meta(content, token),
            ),
        )
        // The draft of a form is one: a form that asks again, not having heard, comes back to it.
        if (answer is StapelResult.Ok && token != null) found[token] = answer.value.id
        if (token != null && (answer as? StapelResult.Err)?.error.unreadable) unreadable += token
        // An answer, a refusal included, says whether there is a draft; silence, and an answer that cannot be read, leave it open.
        if (answer is StapelResult.Ok || !ListingsError.of((answer as StapelResult.Err).error).unanswered) token?.let { unanswered -= it }
        return answer.map { taken(it).also { draft -> fresh[draft.id] = draft } }.mapError { ListingsError.of(it) }
    }

    /**
     * Writes [content] into the listing [id]: every field whole, so a repeat changes nothing. The currency is the
     * listing's own and is never written here: the app's is given to a listing only when it is created.
     */
    public suspend fun save(id: Int, content: DraftContent, schema: AttributeSchema?, token: String? = null): StapelResult<SellerDraft, ListingsError> =
        checkNotNull(save(id, content, schema, token, null)) { "no form, nothing to be behind" }

    /**
     * The same for a form; null, and nothing is written, when another form wrote the listing since [copy] was read.
     * [answers] are what the listing is to hold when the form of its category is not known: none, where the ones it has were
     * given in another category, or those of the form that called, in the draft's form; null leaves them as they are.
     */
    internal suspend fun save(
        id: Int,
        content: DraftContent,
        schema: AttributeSchema?,
        token: String?,
        copy: ListingCopy?,
        answers: Map<String, JsonObject>? = null,
    ): StapelResult<SellerDraft, ListingsError>? = inTurn(id) {
        if (copy.behind(id)) null else write(id, content, schema, token, copy ?: currentCoroutineContext()[GatedListing]?.takeIf { it.id == id }?.copy, answers)
    }

    private suspend fun write(id: Int, content: DraftContent, schema: AttributeSchema?, token: String?, copy: ListingCopy?, answers: Map<String, JsonObject>?): StapelResult<SellerDraft, ListingsError> {
        val place = content.place
        // What the listing holds is asked of the server when this client has not read the listing yet.
        val has = held[id] ?: when (val read = read(id)) {
            is StapelResult.Ok -> read.value.content.photos.toSet()
            is StapelResult.Err -> return read
        }
        val features: Maybe<Map<String, FeatureDto>?> = when {
            schema != null -> Maybe.Present(schema.features(content))
            answers != null -> Maybe.Present(answers.features())
            else -> Maybe.Absent
        }
        val title = content.title.trim()
        return writing(id, copy, text = true) {
            api.patchListings(
                id,
                PatchedListingDraft(
                    categoryId = Maybe.Present(content.categoryId),
                    titleDraft = if (title.fits()) Maybe.Present(title) else Maybe.Absent,
                    descriptionDraft = Maybe.Present(content.description),
                    priceDraft = if (content.priceSendable()) Maybe.Present(content.decimalPrice()) else Maybe.Absent,
                    imagesDraft = Maybe.Present(attachable(content.photos, has + copy?.pictures.orEmpty())),
                    locationIdDraft = Maybe.Present(place?.id.orEmpty()),
                    locationLabelDraft = if (place?.label.orEmpty().fits()) Maybe.Present(place?.label.orEmpty()) else Maybe.Absent,
                    latDraft = Maybe.Present(place?.latitude?.let(::decimal)),
                    lonDraft = Maybe.Present(place?.longitude?.let(::decimal)),
                    featuresDraft = features,
                    draftMeta = Maybe.Present(meta(content, token ?: tokens[id])),
                ),
            )
        }.map { taken(it).also { draft -> fresh[id] = draft } }.mapError { ListingsError.of(it) }
    }

    /**
     * Runs [write] on the listing [id]: of its [text], which then is what [copy] holds and every other form is behind,
     * or of its place on the board. Whatever may have reached the server ends what was asked of the text before
     * it, a write whose answer was lost or whose caller is gone included; only a refusal leaves things as they were.
     */
    private suspend fun <T, E : StapelError> writing(id: Int, copy: ListingCopy? = null, text: Boolean = false, write: suspend () -> StapelResult<T, E>): StapelResult<T, E> {
        var refused = false
        var answered = false
        var coming = true
        fresh -= id
        try {
            return write().also {
                answered = it is StapelResult.Ok
                refused = it is StapelResult.Err && !ListingsError.of(it.error).unanswered
                coming = it is StapelResult.Err && ListingsError.of(it.error).unheard
            }
        } finally {
            if (coming) adrift += id
            if (!refused) {
                if (!answered) told -= id
                publications.on(id, PublicationEvent.Written)
                if (text) {
                    val current = !copy.behind(id)
                    revisions[id] = revision(id) + 1
                    if (current) copy?.revision = revision(id)
                }
            }
        }
    }

    /**
     * Publishes the listing [id] as it was last saved, after the app's [PublishGate]: one [Attempt], from the press
     * to the server's word. When an earlier attempt for this very text got no answer the listing is read first: what
     * proves to have happened is the publication, while the listing cannot be read nothing is asked again, and
     * otherwise the same attempt is sent again under its key. [Publication.next] alone decides which it is.
     *
     * A press while another form publishes the listing waits for that attempt, and shares its success when nothing was
     * written since. A form that is behind the listing publishes nothing.
     *
     * @param saved the listing as a save answered it just now; null, or one something was done to since, is read.
     * @param copy the form's copy; null when no form asks.
     */
    internal suspend fun publish(id: Int, saved: SellerDraft? = null, copy: ListingCopy? = null): PublishResult {
        val press = Press(attempts, publications[id] is Publication.Sent, copy)
        val gate = setup.gate ?: return inTurn(id) { look(id, press) ?: attempt(id, press, saved) }
        // The app's gate may take its time and may use this library: the listing is not held meanwhile.
        inTurn(id) {
            look(id, press) ?: overtakenBefore(id, press, saved).also {
                // The gate may write the listing by a client of its own. While a write of this app may still come, the text is compared all the same.
                if (it == null && id !in adrift) told -= id
            }
        }?.let { return it }
        press.gated = true
        (withContext(copy?.let { GatedListing(id, it) } ?: EmptyCoroutineContext) { gate.beforePublish(id) } as? StapelResult.Err)?.let { return PublishResult.Failed(ListingsError.of(it.error)) }
        // Whatever the gate wrote to the listing is not the publication's doing: how it stands is read after it.
        return inTurn(id) { look(id, press) ?: attempt(id, press, null) }
    }

    /**
     * A press on "publish".
     *
     * @property sent how many attempts this app had made by then.
     * @property open whether one for this listing was open.
     * @property copy the form's copy.
     * @property standing how the listing stood when it was read for this press.
     * @property gated the app's gate has run: what changed since may be its doing, so a read proves no publication.
     */
    private class Press(val sent: Int, val open: Boolean, val copy: ListingCopy?, var standing: Standing? = null, var gated: Boolean = false)

    /** What a press comes to without sending anything; null when an attempt is to be sent. */
    private suspend fun look(id: Int, press: Press): PublishResult? {
        press.standing = null
        if (press.copy.behind(id)) return PublishResult.Behind
        when (val state = publications[id]) {
            // It went out while this press waited, for another form that holds the same text.
            is Publication.Published -> if (press.open || state.attempt.number > press.sent) return done(id, state)
            is Publication.Sent -> if (!press.gated) {
                val now = when (val read = read(id)) {
                    is StapelResult.Ok -> read.value.standing()
                    is StapelResult.Err -> return PublishResult.Failed(read.error)
                }
                if (press.copy.behind(id)) return PublishResult.Behind
                (publications.on(id, PublicationEvent.Read(now)) as? Publication.Published)?.let { return done(id, it) }
                press.standing = now
            }
            else -> Unit
        }
        return null
    }

    /** Whether [saved] is how the listing stands: nothing was done to it since, and nothing is on its way. */
    private fun current(id: Int, saved: SellerDraft?): Boolean = saved != null && fresh[id] === saved && id !in adrift

    /** The listing is read before the gate is asked, unless it stands as it was just [saved]; null when it says what the form does. */
    private suspend fun overtakenBefore(id: Int, press: Press, saved: SellerDraft?): PublishResult? {
        if (press.standing != null || current(id, saved)) return null
        (read(id) as? StapelResult.Err)?.let { return PublishResult.Failed(it.error) }
        return PublishResult.Behind.takeIf { press.copy.behind(id) }
    }

    private suspend fun attempt(id: Int, press: Press, saved: SellerDraft?): PublishResult {
        val was = publications[id]
        val earlier = was as? Publication.Sent
        val standing = press.standing ?: saved?.takeIf { current(id, it) }?.standing() ?: when (val read = read(id)) {
            is StapelResult.Ok -> if (press.copy.behind(id)) return PublishResult.Behind else read.value.standing()
            is StapelResult.Err -> return PublishResult.Failed(read.error)
        }
        fresh -= id
        // A write still on its way moves the time of the last change when it comes: that time then tells of no publication.
        val before = if (id in adrift) standing.copy(changed = null) else standing
        val attempt = Attempt(++attempts, if (earlier != null) earlier.attempt.key else newToken(), before, again = earlier != null)
        // Open before it is sent: a caller that is gone before the answer leaves it open.
        publications.on(id, PublicationEvent.Send(attempt))
        return when (val answer = send(id, attempt)) {
            is StapelResult.Ok -> done(id, publications.on(id, PublicationEvent.Taken(attempt, statusOf(answer.value.status))))
            is StapelResult.Err -> {
                val error = ListingsError.of(answer.error)
                publications.on(
                    id,
                    when {
                        error.unanswered -> PublicationEvent.Silence(attempt)
                        error.reason == ListingsErrorReason.SignInRequired -> PublicationEvent.NotSent(attempt, was)
                        else -> PublicationEvent.Declined(attempt)
                    },
                )
                when {
                    error.unanswered -> readBack(id, press.copy) ?: PublishResult.Failed(error)
                    error.status == BAD_REQUEST -> PublishResult.Refused(verdicts(id), error)
                    else -> PublishResult.Failed(error)
                }
            }
        }
    }

    /** The one request of an attempt. The contract has no field for [Attempt.key] yet; when it has, it goes here. */
    @Suppress("UNUSED_PARAMETER")
    private suspend fun send(id: Int, attempt: Attempt): StapelResult<PublishResponse, StapelError> = api.listingsPublish(id)

    /** Looks at the listing once, right after an attempt got no answer: often the server had taken it. */
    private suspend fun readBack(id: Int, copy: ListingCopy?): PublishResult? {
        val now = (read(id) as? StapelResult.Ok)?.value?.standing() ?: return null
        if (copy.behind(id)) return PublishResult.Behind
        return (publications.on(id, PublicationEvent.Read(now)) as? Publication.Published)?.let { done(id, it) }
    }

    private suspend fun done(id: Int, publication: Publication): PublishResult = when (publication) {
        is Publication.Published -> PublishResult.Done(id, publication.status).also { listings.listings.refresh(id) }
        // The listing was written while the attempt was on its way: what is out is not what was saved last.
        else -> PublishResult.Failed(ListingsError.of(TransportFailure.Unexpected("the listing was written while it was being published")))
    }

    /**
     * Moves the listing [id] to [to], one of the app's [SellerConfig.moves]. The server decides where a move towards the board ends (the board or the
     * queue), so the answer names the status. A move refused because the listing is there already is a success.
     */
    public suspend fun move(id: Int, to: ListingStatus): StapelResult<ListingStatus, ListingsError> {
        if (to !in setup.config.moves) return StapelResult.Err(ListingsError.of(TransportFailure.Unexpected("this app does not offer the move")))
        val target = ListingStatusEnum.of(to.wire ?: return StapelResult.Err(ListingsError.of(TransportFailure.Unexpected("no such move"))))
        return inTurn(id) { moved(id, to, target) }
    }

    private suspend fun moved(id: Int, to: ListingStatus, target: ListingStatusEnum): StapelResult<ListingStatus, ListingsError> =
        when (val answer = writing(id) { api.listingsTransition(id, ListingTransitionRequest(target)) }) {
            is StapelResult.Ok -> StapelResult.Ok(statusOf(answer.value.status)).also { listings.listings.refresh(id) }
            is StapelResult.Err -> {
                val error = ListingsError.of(answer.error)
                val now = if (error.status == CONFLICT || error.unanswered) (api.getListingsDraft(id) as? StapelResult.Ok)?.value?.let { statusOf(it.status.wire) } else null
                if (now != null && (now == to || (to.submitted && now.submitted))) StapelResult.Ok(now).also { listings.listings.refresh(id) } else StapelResult.Err(error)
            }
        }

    /** Deletes the listing [id]; one that is gone already is deleted. Refused where the app's [SellerConfig.delete] is off. */
    public suspend fun delete(id: Int): StapelResult<Unit, ListingsError> {
        if (!setup.config.delete) return StapelResult.Err(ListingsError.of(TransportFailure.Unexpected("this app does not offer deleting")))
        return when (val answer = inTurn(id) { api.deleteListings(id) }) {
            is StapelResult.Ok -> StapelResult.Ok(Unit).also { listings.listings.refresh(id) }
            is StapelResult.Err -> {
                val error = ListingsError.of(answer.error)
                if (error.reason == ListingsErrorReason.NotFound) StapelResult.Ok(Unit).also { listings.listings.refresh(id) } else StapelResult.Err(error)
            }
        }
    }

    /** One page of the seller's own listings in [tab], the newest first. */
    public suspend fun mine(tab: MyListingsTab, cursor: PageCursor? = null): StapelResult<Page<MyListing>, ListingsError> = api.listListingsMyListings(
        limit = PAGE,
        status = tab.statuses.mapNotNull { it.wire }.map { ListListingsMyListingsStatusItem.of(it) },
        anchor = cursor?.text,
        direction = if (cursor == null) null else ListListingsMyListingsDirection.of("next"),
    ).mapError { ListingsError.of(it) }.map { page -> Rows(page.items.map { it.toDomain(setup.config) }, page.nextAnchor.takeIf { page.hasNext }) }

    /** How many listings each tab holds. */
    public suspend fun counters(): StapelResult<MyCounters, ListingsError> =
        api.getListingsMyCounters().map { MyCounters(it.active, it.drafts, it.archived, it.blocked) }.mapError { ListingsError.of(it) }

    /** The newest draft carrying [token], if the server has one. */
    private suspend fun find(token: String): StapelResult<Int?, ListingsError> {
        val rows = when (val page = api.listListingsMyListings(limit = LOOK, status = listOf(ListListingsMyListingsStatusItem.Draft))) {
            is StapelResult.Ok -> page.value.items
            is StapelResult.Err -> return StapelResult.Err(ListingsError.of(page.error))
        }
        var hidden: ListingsError? = null
        for (row in rows) {
            when (val draft = api.getListingsDraft(row.id)) {
                is StapelResult.Ok -> if (compose(draft.value.draftMeta)?.text(TOKEN) == token) return StapelResult.Ok(row.id)
                // One this client cannot read is no reason to lose the others.
                is StapelResult.Err -> if (draft.error.unreadable) hidden = ListingsError.of(draft.error) else return StapelResult.Err(ListingsError.of(draft.error))
            }
        }
        // It may be the very draft looked for when its creation could not be read either: no other is made then.
        return hidden?.takeIf { token in unreadable }?.let { StapelResult.Err(it) } ?: StapelResult.Ok(null)
    }

    /**
     * What the server refuses in the saved draft: its verdict field by field and, since the verdict does not look
     * at the photos, a draft without one where a refusal names nothing else. Empty when neither can be read.
     */
    private suspend fun verdicts(id: Int): List<DraftIssue> {
        val named = (api.getListingsValidateDraft(id) as? StapelResult.Ok)?.value?.results.orEmpty().mapNotNull { it.toIssue() }
        if (named.isNotEmpty()) return named
        val held = (api.getListingsDraft(id) as? StapelResult.Ok)?.value ?: return emptyList()
        return if (held.imagesDraft.isNullOrEmpty()) listOf(DraftIssue(ComposeField.Photos, AttributeProblem.Missing)) else emptyList()
    }

    private class Rows(override val items: List<MyListing>, override val nextCursor: PageCursor?) : Page<MyListing> {
        override val prevCursor: PageCursor? get() = null

        // The contract's `count` is the size of the page.
        override val total: Int? get() = null
    }

    private companion object {
        const val PAGE = 24
        const val LOOK = 5
        const val BAD_REQUEST = 400
        const val CONFLICT = 409
    }
}

/** Tells one account from another, as the server compares them. */
private val CallAccount.name: String get() = id?.lowercase().orEmpty()

private const val COMPOSE = "stapel_compose"
private const val TOKEN = "token"
private const val NO_PRICE = "no_price"
private const val CATEGORY_LABEL = "category_label"
private const val TERMS = "terms"
private val AMOUNT = Regex("\\d{1,10}(\\.\\d{1,2})?")
private val COORDINATE = Regex("-?\\d{1,3}(\\.\\d{1,6})?")

private val StapelError?.unreadable: Boolean get() = (this as? TransportCarrier)?.failure is TransportFailure.ContractViolation

/** A decimal without the zeros one answer has and another has not. */
private fun String.even(): String = if ('.' in this) trimEnd('0').trimEnd('.') else this

/** What a seller would tell two versions of a listing apart by, however the server spells it. */
private fun DraftContent.plain(): DraftContent = copy(
    title = title.trim(), description = description.trim(), price = price.even(), categoryLabel = null, currency = null, answers = answers.bare(),
    place = place?.let { it.copy(latitude = it.latitude?.even(), longitude = it.longitude?.even()) },
)

private fun decimal(text: String): Decimal? = text.takeIf(COORDINATE::matches)?.let(::Decimal)

/** A price that cannot be read is not sent: the form says so, and the server keeps what it has. */
private fun DraftContent.priceSendable(): Boolean = noPrice || priceText().isEmpty() || AMOUNT.matches(priceText())

private fun DraftContent.decimalPrice(): Decimal? = priceText().takeIf { !noPrice && AMOUNT.matches(it) }?.let(::Decimal)

/** What this library keeps with a draft, under its own key of the draft's free notes; the server merges keys. */
private fun meta(content: DraftContent, token: String?): JsonElement = JsonObject(
    mapOf(
        COMPOSE to JsonObject(
            buildMap {
                token?.let { put(TOKEN, JsonPrimitive(it)) }
                if (content.noPrice) put(NO_PRICE, JsonPrimitive(true))
                content.categoryLabel?.let { put(CATEGORY_LABEL, JsonPrimitive(it)) }
                // The server keeps the codes of a draft and not what they are called.
                val named = content.answers.mapNotNull { (slug, value) -> (value as? AttributeValue.Terms)?.labels?.filterKeys { it in value.codes }?.ifEmpty { null }?.let { slug to it } }
                if (named.isNotEmpty()) put(TERMS, JsonObject(named.associate { (slug, labels) -> slug to JsonObject(labels.mapValues { JsonPrimitive(it.value) }) }))
            },
        ),
    ),
)

/** The answers of [content] as the contract types them; one it cannot hold is left out, and the rest go. */
private fun AttributeSchema.features(content: DraftContent): Map<String, FeatureDto> = toWire(content.answers).features()

private fun Map<String, JsonObject>.features(): Map<String, FeatureDto> = buildMap {
    for ((slug, wire) in this@features) {
        try {
            put(slug, WireJson.decodeFromJsonElement(FeatureDto.serializer(), wire))
        } catch (_: IllegalArgumentException) {
            // An answer of a field this library does not draw, handed in by the app in a form the contract does not have.
        }
    }
}

private fun compose(meta: JsonElement?): JsonObject? = (meta as? JsonObject)?.get(COMPOSE) as? JsonObject

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

/** The answers with what their terms were called when they were picked. */
private fun Map<String, AttributeValue>.named(labels: JsonObject?): Map<String, AttributeValue> = if (labels == null) this else mapValues { (slug, value) ->
    val known = labels[slug] as? JsonObject
    if (known == null || value !is AttributeValue.Terms) value else value.copy(labels = value.codes.mapNotNull { code -> known.text(code)?.let { code to it } }.toMap())
}

private fun ListingDraft.toDraft(): SellerDraft {
    val notes = compose(draftMeta)
    val answers = featuresDraft.orEmpty().mapValues { WireJson.encodeToJsonElement(FeatureDto.serializer(), it.value) as JsonObject }
    val label = locationLabelDraft.orEmpty()
    return SellerDraft(
        id = id,
        content = DraftContent(
            title = titleDraft.orEmpty(),
            description = descriptionDraft.orEmpty(),
            categoryId = categoryId?.ifBlank { null },
            categoryLabel = notes?.text(CATEGORY_LABEL),
            // The server writes cents to every amount; a seller who typed none sees none.
            price = priceDraft?.text.orEmpty().let { if (it.substringAfter('.', "").all { digit -> digit == '0' }) it.substringBefore('.') else it },
            noPrice = (notes?.get(NO_PRICE) as? JsonPrimitive)?.booleanOrNull == true && priceDraft == null,
            photos = imagesDraft.orEmpty().filter { it.isNotBlank() },
            place = if (label.isBlank() && latDraft == null) null else ListingPlace(label, locationIdDraft?.ifBlank { null }, latDraft?.text, lonDraft?.text),
            answers = AttributeSchema.answers(answers).named(notes?.get(TERMS) as? JsonObject),
            currency = currency?.ifBlank { null },
        ),
        status = statusOf(status.wire),
        moderation = moderationStatus.toDomain(),
        stored = answers,
        updatedAt = updatedAt,
    )
}

private fun SellerDraft.standing(): Standing = Standing(status, moderation, updatedAt)

private fun MyListingCard.toDomain(config: SellerConfig): MyListing {
    val amount = price ?: priceDraft
    return MyListing(
        id = id,
        title = (title?.trim()?.ifEmpty { null } ?: titleDraft?.trim())?.ifEmpty { null },
        photo = (images.orEmpty() + imagesDraft.orEmpty()).firstOrNull { it.isNotBlank() },
        price = amount?.let { ListingPrice(it.text, currency?.ifBlank { null }) },
        status = status?.let { statusOf(it.wire) } ?: ListingStatus.Other,
        moderation = moderationStatus.toDomain(),
        moves = availableTransitions.map { statusOf(it.wire) }.filter { it != ListingStatus.Other && it in config.moves },
        updatedAt = updatedAt,
        erasable = config.delete,
    )
}

private fun ModerationStatus?.toDomain(): ModerationState = when (this) {
    ModerationStatus.NotSubmitted, null -> ModerationState.NotSubmitted
    ModerationStatus.Pending -> ModerationState.Pending
    ModerationStatus.Approved -> ModerationState.Approved
    ModerationStatus.Rejected -> ModerationState.Rejected
    ModerationStatus.NeedsReview -> ModerationState.NeedsReview
    is ModerationStatus.Unknown -> ModerationState.Other
}

/** The status the wire calls [wire]. */
internal fun statusOf(wire: String): ListingStatus = ListingStatus.entries.firstOrNull { it.wire == wire } ?: ListingStatus.Other

/** What the wire calls this status; null for one this library does not know. */
internal val ListingStatus.wire: String?
    get() = when (this) {
        ListingStatus.Draft -> "draft"
        ListingStatus.Pending -> "pending"
        ListingStatus.Published -> "published"
        ListingStatus.Paused -> "paused"
        ListingStatus.Expired -> "expired"
        ListingStatus.Sold -> "sold"
        ListingStatus.Rejected -> "rejected"
        ListingStatus.Blocked -> "blocked"
        ListingStatus.Archived -> "archived"
        ListingStatus.Other -> null
    }

/** On the board or on its way there. */
internal val ListingStatus.submitted: Boolean get() = this == ListingStatus.Published || this == ListingStatus.Pending

/**
 * Nothing says whether the write happened: no answer came, the answer could not be read, or the server failed.
 * A refusal says it did not.
 */
internal val ListingsError.unanswered: Boolean
    get() = reason != ListingsErrorReason.SignInRequired && status.let { it == null || it !in REFUSALS || it == REQUEST_TIMEOUT }

/** The server itself never said it was done with the request: it may still carry it out. */
private val ListingsError.unheard: Boolean get() = status.let { it == null || it == REQUEST_TIMEOUT || it in GATEWAY }

private val REFUSALS = 400..499
private val GATEWAY = 502..504
private const val REQUEST_TIMEOUT = 408

private fun FeatureValidationResult.toIssue(): DraftIssue? {
    if (status == FeatureValidationResultStatus.Ok) return null
    val bound = (refValue as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.doubleOrNull
    return when (slug) {
        "category_id" -> DraftIssue(ComposeField.Category, if (params.isNullOrEmpty()) AttributeProblem.Missing else AttributeProblem.NotAnOption)
        "location" -> DraftIssue(ComposeField.Place, AttributeProblem.Missing)
        "price" -> DraftIssue(ComposeField.Price, AttributeProblem.Refused)
        "description" -> DraftIssue(
            ComposeField.Description,
            when (error?.wire) {
                "description_too_short" -> AttributeProblem.Below
                "description_too_long" -> AttributeProblem.Above
                else -> AttributeProblem.of(error?.wire)
            },
            bound = bound,
        )
        // A word about the answers as a whole names no field: the refusal is shown as it is.
        "_root" -> null
        else -> {
            val problem = if (localizableError == FEATURE_NOT_ALLOWED) AttributeProblem.NotAnOption else AttributeProblem.of(error?.wire)
            DraftIssue(ComposeField.Attribute, problem, slug, bound)
        }
    }
}

private const val FEATURE_NOT_ALLOWED = "error.400.listing_feature_not_allowed"
