package stapel.listings.seller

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
import stapel.listings.attributes.fields
import stapel.listings.refusal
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
        SellerSetup(
            config = config,
            fields = ListingFieldsSource { id ->
                formReads++
                forms[id]?.let { StapelResult.Ok(fields(it)) } ?: StapelResult.Err(TransportFailure.Offline("no form"))
            },
            uploader = uploader.takeIf { uploads },
            account = ActiveAccount { (sessions.value as? SessionState.Authenticated)?.let { CallAccount(it.accountId) } }.takeIf { uploads },
            ids = stapel.runtime.IdGenerator { "token-${++tokens}" },
            capabilities = capabilities,
            assistant = assistant,
            gate = gate,
        ),
    )
    val seller: SellerListings get() = listings.seller
    val context = PresenterContext(scope.backgroundScope)

    /** What the server holds. */
    val drafts = LinkedHashMap<Int, ListingDraft>()
    private var nextId = 100

    /** What the server's verdict says of the draft, when publishing is refused by it. */
    var verdict: List<FeatureValidationResult> = emptyList()

    init {
        fake.on(SellerOps.CREATE) { call ->
            val body = call.body as ListingDraftRequest
            val id = nextId++
            draft(
                id, body.categoryId, body.titleDraft, body.descriptionDraft, body.priceDraft?.text, body.imagesDraft, body.featuresDraft, body.draftMeta,
                label = body.locationLabelDraft, currency = body.currency ?: "USD",
            ).let { FakeAnswer.Value(it) }
        }
        fake.on(SellerOps.PATCH) { call ->
            val body = call.body as PatchedListingDraft
            val id = Fixture.id(call)
            val held = drafts[id] ?: return@on refusal("error.404.not_found", 404)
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
                draftMeta = meta,
            )
            drafts[id] = next
            FakeAnswer.Value(next)
        }
        fake.on(SellerOps.DRAFT) { call -> drafts[Fixture.id(call)]?.let { FakeAnswer.Value(it) } ?: refusal("error.404.not_found", 404) }
        fake.on(SellerOps.VALIDATE) { FakeAnswer.Value(ValidationBatchResult(verdict.isEmpty(), verdict)) }
        fake.on(SellerOps.PUBLISH) { call ->
            val id = Fixture.id(call)
            val held = drafts[id] ?: return@on refusal("error.404.not_found", 404)
            drafts[id] = held.copy(status = ListingStatusEnum.Pending)
            FakeAnswer.Value(PublishResponse(true, id, "pending"))
        }
        fake.on(SellerOps.MOVE) { call ->
            val id = Fixture.id(call)
            val to = (call.body as ListingTransitionRequest).to
            val held = drafts[id] ?: return@on refusal("error.404.not_found", 404)
            if (held.status == to) return@on refusal("error.409.invalid_listing_transition", 409)
            drafts[id] = held.copy(status = to)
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

    fun count(operationId: String): Int = fake.calls.count { it.first == operationId }

    fun bodies(operationId: String): List<Any?> = fake.calls.filter { it.first == operationId }.map { it.second.body }

    /** A cursor the tests never follow. */
    val noCursor: PageCursor? = null
}

private typealias Decimal = stapel.wire.Decimal
