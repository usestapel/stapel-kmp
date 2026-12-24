package stapel.categories.api

import stapel.categories.api.model.CategoryChild
import stapel.categories.internal.toEntries
import stapel.categories.model.CategoryEntry
import stapel.wire.AuthRequirement
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.WireJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Proves the generated categories client against its pinned contract (stapel-categories 0.26.1, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, CategoriesContract.RUNTIME_ABI)
        assertEquals("0.26.1", CategoriesContract.VERSION)
        assertEquals(2, CategoriesContract.PROFILE)
    }

    @Test
    fun everyContractExampleDecodes() {
        val failures = CategoriesContractExamples.all.mapNotNull { example ->
            try {
                WireJson.decodeFromString(example.serializer, example.json)
                null
            } catch (e: SerializationException) {
                "${example.operationId} ${example.label}: ${e.message?.lineSequence()?.first()}"
            }
        }
        assertEquals(4, CategoriesContractExamples.all.size)
        assertEquals(emptyList(), failures)
    }

    @Test
    fun theReadsNeedNoSession() {
        val reads = listOf(
            CategoriesOperations.listCategoriesRoots, CategoriesOperations.listCategoriesCarousel, CategoriesOperations.listCategoriesChildren,
            CategoriesOperations.getCategoriesBySlug, CategoriesOperations.getCategories,
        )
        assertEquals(setOf(AuthRequirement.Optional), reads.map { it.auth }.toSet())
    }

    @Test
    fun theThreeKindsOfChildrenAreToldApartOnTheWire() {
        val common = """"name":"A","slug":"a","children_as":null,"children_axis_label":"","children_axis_tag":"","children_expand_by":"",
            "children_pks":[],"children_count":0,"features":[],"tn_parent":1,"tn_ancestors_pks":"1","tn_children_pks":"","revision":1"""
        val json = """[{"id":2,$common},{"id":3,"linked":true,$common},{"name":"New","value":"new","virtual":true,"filter":{"condition":"new"}}]"""
        val entries = WireJson.decodeFromString(ListSerializer(CategoryChild.serializer()), json).toEntries()
        assertIs<CategoryEntry.Row>(entries[0])
        assertIs<CategoryEntry.Link>(entries[1])
        assertEquals(mapOf("condition" to "new"), assertIs<CategoryEntry.Value>(entries[2]).filter)
    }
}
