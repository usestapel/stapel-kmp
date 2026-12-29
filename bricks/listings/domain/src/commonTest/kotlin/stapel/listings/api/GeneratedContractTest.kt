package stapel.listings.api

import stapel.listings.api.model.ListingStatusPublic
import stapel.listings.api.model.ListingStatusResponse
import stapel.listings.api.model.PaginatedListingCardList
import stapel.wire.AuthRequirement
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Proves the generated listings client against its pinned contract (stapel-listings 0.31.0, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, ListingsContract.RUNTIME_ABI)
        assertEquals("0.31.0", ListingsContract.VERSION)
        assertEquals(2, ListingsContract.PROFILE)
    }

    @Test
    fun everyContractExampleDecodes() {
        val failures = ListingsContractExamples.all.mapNotNull { example ->
            try {
                WireJson.decodeFromString(example.serializer, example.json)
                null
            } catch (e: IllegalArgumentException) {
                "${example.operationId} ${example.label}: ${e.message?.lineSequence()?.first()}"
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun readingNeedsNoSessionAndSavingDoes() {
        val reads = listOf(ListingsOperations.getListings, ListingsOperations.getListingsStatus, ListingsOperations.getListingsEngagement)
        assertEquals(setOf(AuthRequirement.Optional), reads.map { it.auth }.toSet())
        val saving = listOf(ListingsOperations.listingsFavorite, ListingsOperations.listingsUnfavorite, ListingsOperations.listListingsMyFavorites)
        assertEquals(setOf(AuthRequirement.Required), saving.map { it.auth }.toSet())
    }

    @Test
    fun aNumericAnchorIsACursorAndTheNarrowStatusIsToldFromTheOwners() {
        val page = WireJson.decodeFromString(
            PaginatedListingCardList.serializer(),
            """{"items":[],"next_anchor":41,"prev_anchor":null,"has_next":true,"has_prev":false,"count":0}""",
        )
        assertEquals("41", page.nextCursor?.text)
        assertIs<ListingStatusPublic>(WireJson.decodeFromString(ListingStatusResponse.serializer(), """{"scope":"public","is_deleted":true}"""))
    }
}
