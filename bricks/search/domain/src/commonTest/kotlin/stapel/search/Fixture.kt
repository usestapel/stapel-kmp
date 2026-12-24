package stapel.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.search.api.SearchApiClient
import stapel.search.api.SearchOperations
import stapel.search.api.model.FacetLabels
import stapel.search.api.model.FacetMeta
import stapel.search.api.model.SearchItem
import stapel.search.api.model.SearchResponse
import stapel.search.api.model.SuggestResponse
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.search.api.model.RangeAxis as RangeAxisDto

internal object Ops {
    val QUERY: String = SearchOperations.getQuery.id
    val SUGGEST: String = SearchOperations.getSuggest.id
}

/**
 * A transport whose answers can be held back. A held answer arrives even to a caller that was cancelled, which is
 * what a slow network does to a request that could not be recalled.
 */
internal class GatedTransport(private val fake: FakeApiTransport) : ApiTransport by fake {
    private val gates = mutableListOf<Pair<(OperationCall<*>) -> Boolean, CompletableDeferred<Unit>>>()

    /** Holds the answers to the calls [match] picks until the result is completed. */
    fun hold(match: (OperationCall<*>) -> Boolean): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates += match to it }

    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
        val answer = fake.execute(spec, call)
        gates.firstOrNull { it.first(call) }?.let { (_, gate) -> withContext(NonCancellable) { gate.await() } }
        return answer
    }
}

internal fun OperationCall<*>.param(name: String): String? = query.firstOrNull { it.first == name }?.second

internal fun item(id: String, promoted: Boolean = false, card: Map<String, String> = emptyMap()): SearchItem = SearchItem(
    key = id, score = 0.0, promoted = promoted, ownerKey = "seller", distanceKm = null, card = JsonObject(card.mapValues { JsonPrimitive(it.value) }),
)

internal fun labels(
    label: String?,
    values: Map<String, String> = emptyMap(),
    key: String = "",
    translatable: Boolean = false,
    dependsOn: String? = null,
    gated: Boolean? = null,
    order: Int? = null,
): FacetLabels = FacetLabels(
    label = label, labelTranslatable = false, urlKey = key, translatable = translatable, values = values, vocabulary = null,
    dependsOn = dependsOn, gated = gated, order = order,
)

internal fun meta(core: List<String> = listOf("price"), ranges: Map<String, RangeAxisDto> = emptyMap()): FacetMeta = FacetMeta(
    approximate = false, candidates = 0, counted = emptyList(), skipped = emptyList(), droppedFilters = emptyList(), coreRanges = core,
    ranges = ranges, dependentFacets = "staged", plan = "category", withheld = emptyList(), categories = emptyList(),
)

internal fun answer(
    vararg ids: String,
    next: String? = null,
    count: Int? = ids.size,
    atLeast: Boolean = false,
    facets: Map<String, Map<String, Int>> = emptyMap(),
    labels: Map<String, FacetLabels> = emptyMap(),
    meta: FacetMeta = meta(),
    sort: String = "relevance",
): SearchResponse = SearchResponse(
    items = ids.map { item(it) }, categoryResolved = null, facets = facets, facetLabels = labels, facetMeta = meta, nextAnchor = next,
    prevAnchor = null, hasNext = next != null, hasPrev = false, count = count, countIsLowerBound = atLeast,
    exactTotal = count != null && !atLeast, degraded = emptyList(), backend = "test", language = "en", sort = sort, tookMs = 1,
)

internal fun suggestions(vararg terms: String): SuggestResponse =
    SuggestResponse(categories = emptyList(), terms = terms.toList(), items = terms.toList(), language = "en", degraded = emptyList(), backend = "test")

internal fun refusal(code: String, status: Int = 400): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

/** The library over a scripted transport. */
internal class Fixture(scope: TestScope) {
    val fake = FakeApiTransport()
    val transport = GatedTransport(fake)
    val search = StapelSearch(SearchApiClient(transport), scope.virtualTimeClock())
    val context = PresenterContext(scope.backgroundScope)

    /** Every query sent, the counts included. */
    val queries: List<OperationCall<*>> get() = fake.calls.filter { it.first == Ops.QUERY }.map { it.second }

    fun onQuery(answer: (OperationCall<*>) -> SearchResponse) = fake.on(Ops.QUERY) { FakeAnswer.Value(answer(it)) }
}
