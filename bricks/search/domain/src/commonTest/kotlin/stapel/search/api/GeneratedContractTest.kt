package stapel.search.api

import stapel.search.api.model.SearchResponse
import stapel.wire.AuthRequirement
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated search client against its pinned contract (stapel-search 0.18.6, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, SearchContract.RUNTIME_ABI)
        assertEquals("0.18.6", SearchContract.VERSION)
        assertEquals(2, SearchContract.PROFILE)
        // The contract has no examples; when it gets some, they belong in a decoding test here.
        assertEquals(0, SearchContractExamples.all.size)
    }

    @Test
    fun searchingNeedsNoSessionAndTheRestDoes() {
        val public = listOf(SearchOperations.getQuery, SearchOperations.getSuggest, SearchOperations.getRanking)
        assertEquals(setOf(AuthRequirement.Optional), public.map { it.auth }.toSet())
        assertEquals(AuthRequirement.Required, SearchOperations.getHealth.auth)
    }

    @Test
    fun anAnswerDecodesWithItsOptionalPartsAbsentAndItsCardUntouched() {
        val json = """{"items":[{"key":"1","score":0,"promoted":true,"owner_key":"o","distance_km":null,"card":{"title":"Lamp","images":["a"],"extra":{"k":[1]}}}],
            "category_resolved":null,"facets":{"size":{"s":2}},"facet_labels":{"size":{"label":null,"label_translatable":false,"url_key":"size","translatable":false,
            "values":{},"vocabulary":null,"order":null}},"facet_meta":{"approximate":false,"candidates":1,"counted":["size"],"skipped":[],"dropped_filters":[],
            "core_ranges":["price"],"ranges":{},"dependent_facets":"flat","plan":"category","withheld":[],"categories":[]},"next_anchor":"n","prev_anchor":null,
            "has_next":true,"has_prev":false,"count":null,"count_is_lower_bound":false,"exact_total":false,"degraded":[],"backend":"b","language":"en","sort":"relevance","took_ms":3}"""
        val answer = WireJson.decodeFromString(SearchResponse.serializer(), json)
        assertEquals("n", answer.nextCursor?.text)
        assertEquals(setOf("title", "images", "extra"), answer.items.single().card.keys)
        assertEquals(2, answer.facets["size"]?.get("s"))
    }
}
