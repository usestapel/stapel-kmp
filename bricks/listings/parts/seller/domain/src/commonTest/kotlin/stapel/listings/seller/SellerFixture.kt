package stapel.listings.seller

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.io.Buffer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.image.ImageSource
import stapel.listings.DAY
import stapel.listings.Fixture
import stapel.listings.GatedTransport
import stapel.listings.StapelListings
import stapel.listings.api.ListingsApiClient
import stapel.listings.api.ListingsOperations
import stapel.listings.api.model.AvailableTransitions
import stapel.listings.api.model.FeatureDto
import stapel.listings.api.model.FeatureValidationResult
import stapel.listings.api.model.FeatureValidationResultStatus
import stapel.listings.api.model.ListingActionResponse
import stapel.listings.api.model.ListingDraft
import stapel.listings.api.model.ListingDraftRequest
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ListingTransitionRequest
import stapel.listings.api.model.ModerationStatus
import stapel.listings.api.model.MyCountersResponse
import stapel.listings.api.model.MyListingCard
import stapel.listings.api.model.PaginatedMyListingCardList
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.api.model.PublishResponse
import stapel.listings.api.model.ValidationBatchResult
import stapel.listings.refusal
import stapel.listings.seller.attributes.fields
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.OperationCall
import stapel.wire.PageCursor
import stapel.wire.StoredMedia
import stapel.wire.WireJson
import stapel.wire.getOrNull

/** Operation ids of the seller's side. */
internal object SellerOps {
    val CREATE: String = ListingsOperations.createListings.id
    val PATCH: String = ListingsOperations.patchListings.id
    val DRAFT: String = ListingsOperations.getListingsDraft.id
    val VALIDATE: String = ListingsOperations.getListingsValidateDraft.id
    val PUBLISH: String = ListingsOperations.listingsPublish.id
    val MOVE: String = ListingsOperations.listingsTransition.id
    val DELETE: String = ListingsOperations.deleteListings.id
    val MINE: String = ListingsOperations.listListingsMyListings.id
    val COUNTERS: String = ListingsOperations.getListingsMyCounters.id
}

internal val silence: FakeAnswer = FakeAnswer.Failure(TransportFailure.Offline("test"))

/** A success the client cannot read. */
internal fun garbled(operationId: String): FakeAnswer = FakeAnswer.Failure(TransportFailure.ContractViolation(operationId, "test", 200))

/** What becomes of one request. */
internal enum class Fate {
    /** Carried out and answered. */
    Ok,

    /** Carried out; the answer is lost. */
    Lost,

    /** Carried out; the answer cannot be read. */
    Garbled,

    /** Never reached the server, and nobody says so. */
    Missed,

    /** Given up on by the client, and carried out only afterwards ([SellerFixture.land]). */
    Late,

    /** The server failed before it did anything. */
    Failed,

    /** Refused for what it says: not carried out, and said so. */
    Invalid,

    /** Refused for coming too often: not carried out, and said so. */
    Refused,
}

/** One publication the server carried out: the [version] of the draft it took, and the listing right [before] it; [silent] when it left status and review as they were, [approved] when the server gave its verdict with it. */
internal data class Submission(val id: Int, val version: Int, val before: ListingDraft, val late: Boolean, val silent: Boolean, val approved: Boolean)

/** One text the server took: the [title] in place of [over] as the [version] of the listing, its [answers] too or not; [late], after the client had given up on it. */
internal data class Writing(val id: Int, val version: Int, val title: String, val over: String, val answers: Boolean, val late: Boolean)

/** An uploader that stores what it is given under `stored/<file name>`, when the test lets it. */
internal class FakeUploader : MediaUploader {
    /** The account each upload ran as, by file name. */
    val madeFor = mutableListOf<Pair<String, String?>>()

    /** File names whose next upload fails with this error. */
    val failing = HashMap<String, StapelError>()

    /** Held uploads, by file name: completed by the test. */
    val gates = HashMap<String, CompletableDeferred<Unit>>()

    override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
        madeFor += file.fileName to currentCoroutineContext()[CallAccount]?.id
        gates[file.fileName]?.await()
        onProgress?.invoke(1, 2)
        failing.remove(file.fileName)?.let { return StapelResult.Err(it) }
        return StapelResult.Ok(StoredMedia("stored/${file.fileName}", "cdn"))
    }
}

internal fun picture(name: String): ListingPicture = ListingPicture(ImageSource(name, "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }, preview = "preview/$name")

/** The seller's side over a scripted server that keeps drafts the way the contract says. */
internal class SellerFixture(
    private val scope: TestScope,
    session: SessionState = Fixture.member(1),
    config: SellerConfig = SellerConfig(place = FieldRule.Off),
    capabilities: SellerCapabilitiesSource = SellerCapabilitiesSource.Open,
    assistant: ListingAssistant? = null,
    gate: PublishGate? = null,
    form: String? = null,
    uploads: Boolean = true,
    source: Boolean = true,
) {
    val fake = FakeApiTransport()
    val transport = GatedTransport(fake)
    val sessions = MutableStateFlow(session)
    val uploader = FakeUploader()
    private val clock = scope.virtualTimeClock()
    private var tokens = 0

    /** The forms the app's source answers with, by category; a missing one is refused. */
    val forms = HashMap<String, String>().apply { form?.let { put("12", it) } }
    var formReads = 0

    val listings = StapelListings(
        ListingsApiClient(transport),
        StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock)),
        sessions,
        clock,
        scope.backgroundScope,
    )
    val seller = SellerListings(
        listings,
        sessions,
        clock,
        scope.backgroundScope,
        SellerSetup(
            config = config,
            fields = ListingFieldsSource { id ->
                formReads++
                forms[id]?.let { StapelResult.Ok(fields(it)) } ?: StapelResult.Err(TransportFailure.Offline("no form"))
            }.takeIf { source },
            uploader = uploader.takeIf { uploads },
            account = ActiveAccount { (sessions.value as? SessionState.Authenticated)?.let { CallAccount(it.accountId) } }.takeIf { uploads },
            ids = stapel.runtime.IdGenerator { "token-${++tokens}" },
            capabilities = capabilities,
            assistant = assistant,
            gate = gate,
        ),
    )
    val context = PresenterContext(scope.backgroundScope)

    /** What the server holds. */
    val drafts = LinkedHashMap<Int, ListingDraft>()
    private var nextId = 100

    /** What the server's verdict says of the draft, when publishing is refused by it. */
    var verdict: List<FeatureValidationResult> = emptyList()

    /** The publications the server carried out, in order. */
    val published = mutableListOf<Submission>()

    /** The listings the server put on their way to the board, one entry per publication it carried out. */
    val submissions: List<Int> get() = published.map { it.id }

    /** How many times each draft was written, its creation included. */
    val versions = HashMap<Int, Int>()

    /** The version of each draft that was published last. */
    val board = HashMap<Int, Int>()

    /** Every text the server took, in order. */
    val writings = mutableListOf<Writing>()

    /** The requests the client gave up on and the server has not carried out yet. */
    private val late = mutableListOf<() -> Unit>()
    private var landing = false

    /** The server gets to the requests the client gave up on. */
    fun land() {
        landing = true
        late.toList().forEach { it() }
        landing = false
        late.clear()
    }

    private fun wrote(id: Int, title: String?, over: String?, answers: Boolean) {
        writings += Writing(id, versions.getValue(id), title.orEmpty(), over.orEmpty(), answers, landing)
    }

    /** What becomes of the next requests of an operation, in order; [Fate.Ok] when nothing is said. */
    val fates = HashMap<String, ArrayDeque<Fate>>()

    /** What the client hears instead of the answer of the next publications the server carries out, in order. */
    val publishHeard = ArrayDeque<FakeAnswer>()

    /** The same for the next creations. */
    val createHeard = ArrayDeque<FakeAnswer>()

    /** What the client hears instead of the listing it reads, by the number of the read; null is the listing. */
    var draftHeard: (Int) -> FakeAnswer? = { null }
    var draftReads = 0

    /** Whether the server publishes only a listing with a point on the map. */
    var placeRequired = false

    /** Whether a publication is approved at once, as a deployment without moderators does; not one of a listing a moderator refused. */
    var autoApprove = false
    private var writes = 0

    /** A moment later than every one before: each write moves the listing's time of change, as the server's does. */
    private fun now() = DAY + (++writes).seconds

    /** The listings a save of which the client heard nothing about, by how many publications there had been. */
    val unheard = mutableListOf<Pair<Int, Int>>()

    private fun answers(operationId: String, carryOut: (OperationCall<*>) -> FakeAnswer) = fake.on(operationId) { call ->
        val fate = fates[operationId]?.removeFirstOrNull() ?: Fate.Ok
        if (operationId == SellerOps.PATCH && fate in setOf(Fate.Lost, Fate.Missed, Fate.Late)) unheard += Fixture.id(call) to published.size
        when (fate) {
            Fate.Ok -> carryOut(call)
            Fate.Lost -> silence.also { carryOut(call) }
            Fate.Garbled -> garbled(operationId).also { carryOut(call) }
            Fate.Missed -> silence
            Fate.Late -> silence.also { late += { carryOut(call) } }
            Fate.Failed -> refusal("error.500.internal", 500)
            Fate.Invalid -> refusal("error.400.validation", 400)
            Fate.Refused -> refusal("error.429.throttled", 429)
        }
    }

    /** Something writes the listing [id] without changing what it says. */
    fun touch(id: Int) {
        drafts[id] = drafts.getValue(id).copy(updatedAt = now())
    }

    /** Lets the next requests of [operationId] end as [next]. */
    fun next(operationId: String, vararg next: Fate) {
        fates.getOrPut(operationId) { ArrayDeque() } += next
    }

    /** A moderator's word on the listing [id], as the server applies it. */
    fun moderate(id: Int, decision: ModerationStatus) {
        val held = drafts.getValue(id)
        val status = when (decision) {
            ModerationStatus.Approved -> if (held.status == ListingStatusEnum.Pending || held.status == ListingStatusEnum.Rejected || held.status == ListingStatusEnum.Blocked) ListingStatusEnum.Published else held.status
            ModerationStatus.Rejected -> when (held.status) {
                ListingStatusEnum.Pending -> ListingStatusEnum.Rejected
                ListingStatusEnum.Published -> ListingStatusEnum.Blocked
                else -> held.status
            }
            else -> held.status
        }
        drafts[id] = held.copy(status = status, moderationStatus = decision, updatedAt = now())
    }

    init {
        answers(SellerOps.CREATE) { call ->
            val body = call.body as ListingDraftRequest
            val id = nextId++
            val made = draft(
                id, body.categoryId, body.titleDraft, body.descriptionDraft, body.priceDraft?.text, body.imagesDraft, body.featuresDraft, body.draftMeta,
                label = body.locationLabelDraft, currency = body.currency ?: "USD",
            ).copy(latDraft = body.latDraft, lonDraft = body.lonDraft, updatedAt = now())
            drafts[id] = made
            versions[id] = 1
            wrote(id, body.titleDraft, null, answers = true)
            createHeard.removeFirstOrNull() ?: FakeAnswer.Value(made)
        }
        restorePatch()
        answers(SellerOps.DRAFT) { call -> draftHeard(++draftReads) ?: drafts[Fixture.id(call)]?.let { FakeAnswer.Value(it) } ?: refusal("error.404.not_found", 404) }
        fake.on(SellerOps.VALIDATE) { FakeAnswer.Value(ValidationBatchResult(verdict.isEmpty(), verdict)) }
        restorePublish()
        fake.on(SellerOps.MOVE) { call ->
            val id = Fixture.id(call)
            val to = (call.body as ListingTransitionRequest).to
            val held = drafts[id] ?: return@on refusal("error.404.not_found", 404)
            if (held.status == to) return@on refusal("error.409.invalid_listing_transition", 409)
            drafts[id] = held.copy(status = to, updatedAt = now())
            FakeAnswer.Value(ListingActionResponse(true, to.wire))
        }
        fake.on(SellerOps.DELETE) { call -> if (drafts.remove(Fixture.id(call)) != null) FakeAnswer.Value(Unit) else refusal("error.404.not_found", 404) }
        fake.on(SellerOps.MINE) { call ->
            val wanted = call.query.filter { it.first == "status" }.mapNotNull { it.second }.flatMap { it.split(",") }.toSet()
            val rows = drafts.values.filter { it.status.wire in wanted }.sortedByDescending { it.id }.map { it.card() }
            FakeAnswer.Value(PaginatedMyListingCardList(rows, null, null, false, false, rows.size))
        }
        fake.on(SellerOps.COUNTERS) {
            fun count(vararg statuses: ListingStatusEnum) = drafts.values.count { it.status in statuses }
            FakeAnswer.Value(
                MyCountersResponse(
                    active = count(ListingStatusEnum.Published, ListingStatusEnum.Pending),
                    archived = count(ListingStatusEnum.Archived, ListingStatusEnum.Paused, ListingStatusEnum.Expired, ListingStatusEnum.Sold),
                    drafts = count(ListingStatusEnum.Draft, ListingStatusEnum.Rejected),
                    blocked = count(ListingStatusEnum.Blocked),
                ),
            )
        }
    }

    /** Puts the server's own answer to a publication back after a test replaced it. */
    fun restorePublish() {
        answers(SellerOps.PUBLISH) { call ->
            val id = Fixture.id(call)
            val held = drafts[id] ?: return@answers refusal("error.404.not_found", 404)
            if (held.status == ListingStatusEnum.Paused || held.status == ListingStatusEnum.Sold) return@answers refusal("error.409.invalid_listing_transition", 409)
            if (placeRequired && (held.latDraft == null || held.lonDraft == null)) {
                verdict = listOf(FeatureValidationResult(slug = "location", status = FeatureValidationResultStatus.ValidationFailed, localizableError = "error.400.listing_location_required"))
                return@answers refusal("error.400.listing_not_publishable", 400)
            }
            // A listing already on the board stays there; either way it goes to the moderators again.
            val approved = autoApprove && held.moderationStatus != ModerationStatus.Rejected
            val status = if (held.status == ListingStatusEnum.Published) held.status else if (approved) ListingStatusEnum.Published else ListingStatusEnum.Pending
            drafts[id] = held.copy(status = status, moderationStatus = if (approved) ModerationStatus.Approved else ModerationStatus.Pending, updatedAt = now())
            published += Submission(id, versions[id] ?: 0, held, landing, silent = drafts.getValue(id).let { it.status == held.status && it.moderationStatus == held.moderationStatus }, approved = approved)
            board[id] = versions[id] ?: 0
            publishHeard.removeFirstOrNull() ?: FakeAnswer.Value(PublishResponse(true, id, status.wire))
        }
    }

    /** Puts the server's own answer to a save back after a test replaced it. */
    fun restorePatch() {
        answers(SellerOps.PATCH) { call ->
            val body = call.body as PatchedListingDraft
            val id = Fixture.id(call)
            val held = drafts[id] ?: return@answers refusal("error.404.not_found", 404)
            val meta = JsonObject((held.draftMeta as? JsonObject).orEmpty() + (body.draftMeta.getOrNull() as? JsonObject).orEmpty())
            val next = held.copy(
                categoryId = body.categoryId.or(held.categoryId),
                currency = (body.currency as? stapel.wire.Maybe.Present)?.value ?: held.currency,
                titleDraft = body.titleDraft.or(held.titleDraft),
                descriptionDraft = body.descriptionDraft.or(held.descriptionDraft),
                priceDraft = body.priceDraft.or(held.priceDraft),
                imagesDraft = body.imagesDraft.or(held.imagesDraft),
                featuresDraft = body.featuresDraft.or(held.featuresDraft),
                locationLabelDraft = body.locationLabelDraft.or(held.locationLabelDraft),
                latDraft = body.latDraft.or(held.latDraft),
                lonDraft = body.lonDraft.or(held.lonDraft),
                draftMeta = meta,
                updatedAt = now(),
            )
            drafts[id] = next
            versions[id] = (versions[id] ?: 0) + 1
            wrote(id, next.titleDraft, held.titleDraft, answers = body.featuresDraft is stapel.wire.Maybe.Present)
            FakeAnswer.Value(next)
        }
    }

    private fun <T> stapel.wire.Maybe<T>.or(held: T): T = if (this is stapel.wire.Maybe.Present) value else held

    /** Puts a listing on the server. */
    fun draft(
        id: Int,
        category: String? = null,
        title: String? = null,
        description: String? = null,
        price: String? = null,
        images: List<String>? = null,
        features: Map<String, FeatureDto>? = null,
        meta: JsonElement? = null,
        status: ListingStatusEnum = ListingStatusEnum.Draft,
        label: String? = null,
        currency: String = "USD",
    ): ListingDraft = ListingDraft(
        id = id, categoryId = category, currency = currency, titleDraft = title, descriptionDraft = description, priceDraft = price?.let(::Decimal),
        imagesDraft = images, locationLabelDraft = label, geohashDraft = "", featuresDraft = features, draftMeta = meta, status = status,
        moderationStatus = ModerationStatus.NotSubmitted, createdAt = DAY, updatedAt = DAY,
    ).also { drafts[id] = it }

    private fun ListingDraft.card(): MyListingCard = MyListingCard(
        id = id, images = emptyList(), featuresTitle = emptyList(), featuresBadges = emptyList(), geoPrecisionKm = 1.0, status = status, isFavorited = null,
        viewed = null, viewCount = 0, moderationStatus = moderationStatus, availableTransitions = moves(status).map { AvailableTransitions.of(it) },
        titleDraft = titleDraft, priceDraft = priceDraft, imagesDraft = imagesDraft, currency = currency, createdAt = DAY, updatedAt = DAY,
    )

    private fun moves(status: ListingStatusEnum): List<String> = when (status) {
        ListingStatusEnum.Published -> listOf("paused", "sold", "archived")
        ListingStatusEnum.Paused -> listOf("published", "archived")
        ListingStatusEnum.Archived -> listOf("published")
        else -> emptyList()
    }

    /** Makes [ref] a picture the signed-in account stored from this client. */
    fun own(ref: String) {
        seller.uploaded(CallAccount((sessions.value as SessionState.Authenticated).accountId), ref)
    }

    fun count(operationId: String): Int = fake.calls.count { it.first == operationId }

    fun bodies(operationId: String): List<Any?> = fake.calls.filter { it.first == operationId }.map { it.second.body }

    /** A cursor the tests never follow. */
    val noCursor: PageCursor? = null
}

private typealias Decimal = stapel.wire.Decimal
