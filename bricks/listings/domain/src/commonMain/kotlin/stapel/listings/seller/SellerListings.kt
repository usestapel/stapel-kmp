package stapel.listings.seller

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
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
import stapel.listings.error.ListingsError
import stapel.listings.error.ListingsErrorReason
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.result.StapelResult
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
 * Every write is made safe to ask for again as far as that goes without a key in the contract (what it cannot cover
 * is in `MODULE.md`): a new draft carries a token and is looked for before it is created a second time; a save writes
 * whole fields; a publication that got no answer is remembered and the listing is read before it is asked for again;
 * a move and a deletion that the server refuses as already done are read back and count as done.
 *
 * A listing is given only pictures this client stored as the same account or that the listing already holds.
 *
 * One per app, next to the [StapelListings] it is built on (`listingsSellerModule()` is one way to make it).
 *
 * @param listings the listings library: its client, and its listings, which are read again after a change made here.
 * @param sessions who the seller is.
 * @param clock stamps what was read.
 * @param setup what the seller's side is wired with; by default nothing optional is.
 */
public class SellerListings(
    private val listings: StapelListings,
    internal val sessions: StateFlow<SessionState>,
    internal val clock: Clock,
    private val setup: SellerSetup = SellerSetup(),
) {
    private val api: ListingsApi = listings.api

    /** Tokens of drafts whose creation may have reached the server without an answer. */
    private val unanswered = HashSet<String>()

    /** The drafts such a creation turned out to have made, by token: every later write of that form goes there. */
    private val found = HashMap<String, Int>()

    /** Publications that got no answer, by listing: how the listing stood right before each was asked for. */
    private val unsettled = HashMap<Int, Standing>()

    /** The pictures this client stored, by the account each was stored as. */
    private val uploaded = HashMap<String, MutableSet<String>>()

    /** The pictures each listing holds, as the server last answered for it. */
    private val held = HashMap<Int, Set<String>>()

    /** The app's switches. */
    public val config: SellerConfig get() = setup.config

    internal val assistant: ListingAssistant? get() = setup.assistant

    /** What a seller is offered here, once the deployment has said what it allows. */
    public suspend fun offer(): StapelResult<SellerOffer, ListingsError> = setup.capabilities.read()
        .map { offerOf(setup.config, it, uploads = setup.uploader != null && setup.account != null, assistant = setup.assistant != null) }
        .mapError { ListingsError.of(it) }

    /** The form of the category [categoryId]; null when the app has wired no source of forms. */
    public suspend fun schema(categoryId: String): StapelResult<AttributeSchema?, ListingsError> {
        val source = setup.fields ?: return StapelResult.Ok(null)
        return source.fields(categoryId).map { AttributeSchema.parse(it) }.mapError { ListingsError.of(it) }
    }

    /** A token for a draft about to be created; null when the app gave no id generator. */
    public fun newToken(): String? = setup.ids?.uuid()

    /** The photos of one form, living in [scope]; null when the app has wired no uploader. */
    public fun photos(scope: CoroutineScope): ListingPhotos? {
        val uploader = setup.uploader ?: return null
        val account = setup.account ?: return null
        return ListingPhotos(uploader, account, setup.config.photoPurpose, scope, stored = ::uploaded)
    }

    /** The listing [id] as its seller edits it. */
    public suspend fun open(id: Int): StapelResult<SellerDraft, ListingsError> =
        api.getListingsDraft(id).map { it.toDraft().also(::holds) }.mapError { ListingsError.of(it) }

    /** Notes that this client stored the picture [ref] as [account]. */
    internal fun uploaded(account: CallAccount, ref: String) {
        uploaded.getOrPut(account.name) { HashSet() } += ref
    }

    private fun holds(draft: SellerDraft) {
        held[draft.id] = draft.content.photos.toSet()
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
    public suspend fun create(content: DraftContent, schema: AttributeSchema?, token: String?): StapelResult<SellerDraft, ListingsError> {
        if (token != null) {
            found[token]?.let { id ->
                val answer = save(id, content, schema, token)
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
                        return save(id, content, schema, token)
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
                locationIdDraft = content.place?.id,
                locationLabelDraft = content.place?.label?.takeIf { it.fits() },
                latDraft = content.place?.latitude?.let(::decimal),
                lonDraft = content.place?.longitude?.let(::decimal),
                featuresDraft = features,
                draftMeta = meta(content, token),
            ),
        )
        // An answer, a refusal included, says whether there is a draft; silence, and an answer that cannot be read, leave it open.
        if (answer is StapelResult.Ok || !ListingsError.of((answer as StapelResult.Err).error).unanswered) token?.let { unanswered -= it }
        return answer.map { it.toDraft().also(::holds) }.mapError { ListingsError.of(it) }
    }

    /**
     * Writes [content] into the listing [id]: every field whole, so a repeat changes nothing. The currency is the
     * listing's own and is never written here: the app's is given to a listing only when it is created.
     */
    public suspend fun save(id: Int, content: DraftContent, schema: AttributeSchema?, token: String? = null): StapelResult<SellerDraft, ListingsError> {
        val place = content.place
        // What the listing holds is asked of the server when this client has not read the listing yet.
        val has = held[id] ?: when (val read = open(id)) {
            is StapelResult.Ok -> read.value.content.photos.toSet()
            is StapelResult.Err -> return read
        }
        val features: Maybe<Map<String, FeatureDto>?> = if (schema == null) Maybe.Absent
        else Maybe.Present(schema.features(content))
        val title = content.title.trim()
        return api.patchListings(
            id,
            PatchedListingDraft(
                categoryId = Maybe.Present(content.categoryId),
                titleDraft = if (title.fits()) Maybe.Present(title) else Maybe.Absent,
                descriptionDraft = Maybe.Present(content.description),
                priceDraft = if (content.priceSendable()) Maybe.Present(content.decimalPrice()) else Maybe.Absent,
                imagesDraft = Maybe.Present(attachable(content.photos, has)),
                locationIdDraft = Maybe.Present(place?.id.orEmpty()),
                locationLabelDraft = if (place?.label.orEmpty().fits()) Maybe.Present(place?.label.orEmpty()) else Maybe.Absent,
                latDraft = Maybe.Present(place?.latitude?.let(::decimal)),
                lonDraft = Maybe.Present(place?.longitude?.let(::decimal)),
                featuresDraft = features,
                draftMeta = Maybe.Present(meta(content, token)),
            ),
        ).map { it.toDraft().also(::holds) }.mapError { ListingsError.of(it) }
    }

    /**
     * Publishes the saved listing [id], after the app's [PublishGate]. No answer does not mean no publication: how
     * the listing stood right before is kept, the listing is read, and a publication that turns out to have
     * happened counts as done. While that cannot be read the publication stays open, and the next call settles
     * it ([settle]) before anything is asked of the server again.
     *
     * A listing that was not on its way to the board shows a publication by being there. One that already was
     * (on the board, or waiting for a verdict) shows it only by having changed since, which is told from the time of
     * its last change alone.
     *
     * @param fresh the listing as a save answered it just now, nothing written since; without it the listing is read.
     */
    public suspend fun publish(id: Int, fresh: SellerDraft? = null): PublishResult {
        settle(id)?.let { return it }
        setup.gate?.let { gate ->
            (gate.beforePublish(id) as? StapelResult.Err)?.let { return PublishResult.Failed(ListingsError.of(it.error)) }
        }
        val before = fresh?.takeIf { it.id == id }?.let { Standing(it.status, it.updatedAt) } ?: when (val read = api.getListingsDraft(id)) {
            is StapelResult.Ok -> Standing(statusOf(read.value.status.wire), read.value.updatedAt)
            is StapelResult.Err -> return PublishResult.Failed(ListingsError.of(read.error))
        }
        // Open before it is asked for: a caller that is gone before the answer leaves it open too.
        unsettled[id] = before
        return when (val answer = api.listingsPublish(id)) {
            is StapelResult.Ok -> {
                unsettled -= id
                listings.listings.refresh(id)
                PublishResult.Done(answer.value.listingId, statusOf(answer.value.status))
            }
            is StapelResult.Err -> {
                val error = ListingsError.of(answer.error)
                if (!error.unanswered) unsettled -= id
                when {
                    error.unanswered -> settle(id) as? PublishResult.Done ?: PublishResult.Failed(error)
                    error.status == BAD_REQUEST -> PublishResult.Refused(verdicts(id), error)
                    else -> PublishResult.Failed(error)
                }
            }
        }
    }

    /**
     * Settles a publication of [id] that got no answer, by reading the listing: [PublishResult.Done] when it
     * happened, [PublishResult.Failed] while the listing cannot be read (nothing is asked again on a guess), null
     * when none is open or it did not happen, and publishing may be asked for.
     */
    public suspend fun settle(id: Int): PublishResult? {
        val before = unsettled[id] ?: return null
        val now = when (val read = api.getListingsDraft(id)) {
            is StapelResult.Ok -> read.value
            is StapelResult.Err -> return PublishResult.Failed(ListingsError.of(read.error))
        }
        unsettled -= id
        val status = statusOf(now.status.wire)
        val happened = status.submitted && (!before.status.submitted || before.changed == null || now.updatedAt != before.changed)
        return if (happened) PublishResult.Done(id, status).also { listings.listings.refresh(id) } else null
    }

    /**
     * Moves the listing [id] to [to], one of the app's [SellerConfig.moves]. The server decides where a move towards the board ends (the board or the
     * queue), so the answer names the status. A move refused because the listing is there already is a success.
     */
    public suspend fun move(id: Int, to: ListingStatus): StapelResult<ListingStatus, ListingsError> {
        if (to !in setup.config.moves) return StapelResult.Err(ListingsError.of(TransportFailure.Unexpected("this app does not offer the move")))
        val target = ListingStatusEnum.of(to.wire ?: return StapelResult.Err(ListingsError.of(TransportFailure.Unexpected("no such move"))))
        return when (val answer = api.listingsTransition(id, ListingTransitionRequest(target))) {
            is StapelResult.Ok -> StapelResult.Ok(statusOf(answer.value.status)).also { listings.listings.refresh(id) }
            is StapelResult.Err -> {
                val error = ListingsError.of(answer.error)
                val now = if (error.status == CONFLICT || error.unanswered) (api.getListingsDraft(id) as? StapelResult.Ok)?.value?.let { statusOf(it.status.wire) } else null
                if (now != null && (now == to || (to.submitted && now.submitted))) StapelResult.Ok(now).also { listings.listings.refresh(id) } else StapelResult.Err(error)
            }
        }
    }

    /** Deletes the listing [id]; one that is gone already is deleted. Refused where the app's [SellerConfig.delete] is off. */
    public suspend fun delete(id: Int): StapelResult<Unit, ListingsError> {
        if (!setup.config.delete) return StapelResult.Err(ListingsError.of(TransportFailure.Unexpected("this app does not offer deleting")))
        return when (val answer = api.deleteListings(id)) {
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
        for (row in rows) {
            when (val draft = api.getListingsDraft(row.id)) {
                is StapelResult.Ok -> if (compose(draft.value.draftMeta)?.text(TOKEN) == token) return StapelResult.Ok(row.id)
                is StapelResult.Err -> return StapelResult.Err(ListingsError.of(draft.error))
            }
        }
        return StapelResult.Ok(null)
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

    /** How a listing stood: its status and when it last changed. */
    private class Standing(val status: ListingStatus, val changed: Instant?)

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
private val AMOUNT = Regex("\\d{1,10}(\\.\\d{1,2})?")
private val COORDINATE = Regex("-?\\d{1,3}(\\.\\d{1,6})?")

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
            },
        ),
    ),
)

/** The answers of [content] as the contract types them; one it cannot hold is left out, and the rest go. */
private fun AttributeSchema.features(content: DraftContent): Map<String, FeatureDto> = buildMap {
    for ((slug, wire) in toWire(content.answers)) {
        try {
            put(slug, WireJson.decodeFromJsonElement(FeatureDto.serializer(), wire))
        } catch (_: IllegalArgumentException) {
            // An answer of a field this library does not draw, handed in by the app in a form the contract does not have.
        }
    }
}

private fun compose(meta: JsonElement?): JsonObject? = (meta as? JsonObject)?.get(COMPOSE) as? JsonObject

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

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
            price = priceDraft?.text.orEmpty(),
            noPrice = (notes?.get(NO_PRICE) as? JsonPrimitive)?.booleanOrNull == true && priceDraft == null,
            photos = imagesDraft.orEmpty().filter { it.isNotBlank() },
            place = if (label.isBlank() && latDraft == null) null else ListingPlace(label, locationIdDraft?.ifBlank { null }, latDraft?.text, lonDraft?.text),
            answers = AttributeSchema.answers(answers),
            currency = currency?.ifBlank { null },
        ),
        status = statusOf(status.wire),
        moderation = moderationStatus.toDomain(),
        stored = answers,
        updatedAt = updatedAt,
    )
}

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

private val REFUSALS = 400..499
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
