package stapel.listings

import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import stapel.cache.ManagedStapelCache
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WorkspacePartitions
import stapel.listings.api.ListingsApiClient
import stapel.listings.api.ListingsOperations
import stapel.listings.api.model.FavoriteToggleResponse
import stapel.listings.api.model.ListingCard
import stapel.listings.api.model.ListingDetail
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ListingStatusPublic
import stapel.listings.api.model.ListingStatusPublicScope
import stapel.listings.api.model.ListingStock
import stapel.listings.api.model.ListingStockSource
import stapel.listings.api.model.PaginatedListingCardList
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.CallAccount
import stapel.wire.Decimal
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.wire.PageCursor
import stapel.wire.WireJson

/** Operation ids used by the tests. */
internal object Ops {
    val DETAIL: String = ListingsOperations.getListings.id
    val STATUS: String = ListingsOperations.getListingsStatus.id
    val SAVE: String = ListingsOperations.listingsFavorite.id
    val UNSAVE: String = ListingsOperations.listingsUnfavorite.id
    val SAVED: String = ListingsOperations.listListingsMyFavorites.id
    val ENGAGEMENT: String = ListingsOperations.getListingsEngagement.id
}

internal val DAY: Instant = Instant.parse("2026-03-04T05:06:07Z")

internal fun detail(
    id: Int = 7,
    title: String? = "Desk lamp",
    price: String? = "45.00",
    favourite: Boolean? = false,
    status: ListingStatusEnum? = ListingStatusEnum.Published,
    features: List<JsonElement> = emptyList(),
    images: List<String>? = listOf("listing/a", "listing/b"),
): ListingDetail = ListingDetail(
    id = id, owner = "seller-1", categoryId = "12", title = title, description = "Works.", price = price?.let(::Decimal), currency = "EUR",
    images = images, locationLabel = "Riverside", geoPrecisionKm = 1.113, features = features, featuresTitle = emptyList(),
    featuresBadges = emptyList(), featuresSearch = JsonNull, status = status, stock = ListingStock(true, null, ListingStockSource.known.first()),
    publishedAt = DAY, createdAt = DAY, updatedAt = DAY, isFavorited = favourite, viewed = false, viewCount = 3,
)

internal fun card(id: Int, favourite: Boolean? = true): ListingCard = ListingCard(
    id = id, title = "Item $id", price = Decimal("10.00"), currency = "EUR", images = listOf("listing/$id"), featuresTitle = emptyList(),
    featuresBadges = emptyList(), geoPrecisionKm = 1.113, status = ListingStatusEnum.Published, isFavorited = favourite, viewed = false, viewCount = 0,
)

internal fun page(vararg ids: Int, next: String? = null): PaginatedListingCardList =
    PaginatedListingCardList(ids.map { card(it) }, next?.let(::PageCursor), null, next != null, false, ids.size)

internal fun gone(deleted: Boolean) = ListingStatusPublic(ListingStatusPublicScope.known.first(), deleted)

internal fun refusal(code: String, status: Int): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

internal val notFound: FakeAnswer = refusal("error.404.not_found", 404)
internal val offline: FakeAnswer = FakeAnswer.Failure(TransportFailure.Offline("test"))

/** A transport whose answers can be held back; the answer is decided when the request is sent. */
internal class GatedTransport(private val fake: FakeApiTransport) : ApiTransport by fake {
    private val gates = mutableListOf<Pair<String, CompletableDeferred<Unit>>>()
    private val loose = HashSet<CompletableDeferred<Unit>>()
    private val before = HashSet<CompletableDeferred<Unit>>()

    /** The account each call was made for, by operation id: [NAMELESS] for a session that names none, null for a call bound to nobody. */
    val madeFor = mutableListOf<Pair<String, String?>>()

    /** Like [holdNext], but a caller that gives up is let go, as a client that drops a request the server still works on. */
    fun holdNextLoosely(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { loose += it; gates += operationId to it }

    /** Holds the next answer to [operationId] until the result is completed. */
    fun holdNext(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates += operationId to it }

    /** Holds the next request of [operationId] on its way: the server sees it once the result is completed. */
    fun delayNext(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { before += it; gates += operationId to it }

    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
        val gate = gates.firstOrNull { it.first == spec.id }?.also { gates -= it }?.second
        if (gate in before) withContext(NonCancellable) { gate?.await() }
        madeFor += spec.id to currentCoroutineContext()[CallAccount]?.let { it.id ?: NAMELESS }
        val answer = fake.execute(spec, call)
        gate?.let { if (it in loose) it.await() else withContext(NonCancellable) { it.await() } }
        return answer
    }

    companion object {
        const val NAMELESS = "(nameless)"
    }
}

/** [flow] that can move on between a reader's look at it and the next one. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class TurningSessions(private val flow: MutableStateFlow<SessionState>) : StateFlow<SessionState> by flow {
    /** The state right after the next collected one was read. */
    var next: SessionState? = null

    override suspend fun collect(collector: FlowCollector<SessionState>): Nothing = flow.collect { seen ->
        next?.let { next = null; flow.value = it }
        collector.emit(seen)
    }
}

/** The library over a scripted transport, a memory cache and a session the test sets. */
internal class Fixture(private val scope: TestScope, session: SessionState = member(1), workspaces: WorkspacePartitions? = null) {
    val fake = FakeApiTransport()
    val transport = GatedTransport(fake)
    val sessions = MutableStateFlow(session)
    val turning = TurningSessions(sessions)
    private val clock = scope.virtualTimeClock()
    val cache: ManagedStapelCache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock, workspaces = workspaces))
    val listings = StapelListings(ListingsApiClient(transport), cache, turning, clock, scope.backgroundScope)
    val context = PresenterContext(scope.backgroundScope)

    /** What the server holds as saved. */
    val saved = HashSet<Int>()

    init {
        fake.on(Ops.SAVE) { call -> id(call).let { saved += it; FakeAnswer.Value(FavoriteToggleResponse(true, it)) } }
        fake.on(Ops.UNSAVE) { call -> id(call).let { saved -= it; FakeAnswer.Value(FavoriteToggleResponse(false, it)) } }
        fake.on(Ops.DETAIL) { call -> FakeAnswer.Value(detail(id(call), favourite = id(call) in saved)) }
    }

    /** Signs [session] in, the way the app does: the cache follows the account. */
    suspend fun enter(session: SessionState) {
        cache.setAccount((session as? SessionState.Authenticated)?.accountId)
        sessions.value = session
    }

    fun sent(): List<String> = fake.calls.map { it.first }

    fun count(operationId: String): Int = fake.calls.count { it.first == operationId }

    companion object {
        fun member(generation: Long, account: String = "u$generation"): SessionState = SessionState.Authenticated(generation, account)

        fun id(call: OperationCall<*>): Int = call.pathParams.first().toInt()
    }
}
