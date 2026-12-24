package stapel.workspaces.api

import kotlinx.serialization.SerializationException
import stapel.wire.AuthRequirement
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated workspaces client against its pinned contract (stapel-workspaces 0.44.0, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, WorkspacesContract.RUNTIME_ABI)
        assertEquals("0.44.0", WorkspacesContract.VERSION)
        assertEquals(2, WorkspacesContract.PROFILE)
    }

    /**
     * The contract types the byte counters of a workspace as a plain `integer` (32 bits here) and its own
     * example, like the server's default of 5 GiB, does not fit. Until the server declares them `int64`, no
     * workspace with such a limit can be read; the re-pin that brings it empties this list.
     */
    @Test
    fun everyContractExampleDecodesExceptAWorkspaceWithAByteLimit() {
        val failures = WorkspacesContractExamples.all.mapNotNull { example ->
            try {
                WireJson.decodeFromString(example.serializer, example.json)
                null
            } catch (e: SerializationException) {
                "${example.operationId} ${e.message?.lineSequence()?.first()?.substringAfter("path: ")}"
            }
        }
        assertEquals(
            listOf("workspaces_api_v1_create", "workspaces_api_v1_retrieve_2", "workspaces_api_v1_partial_update").map { "$it $.storage_limit_bytes" },
            failures,
        )
    }

    @Test
    fun theCallsTheLibraryMakesAreTheOnesTheContractNames() {
        val used = listOf(
            WorkspacesOperations.retrieve, WorkspacesOperations.create, WorkspacesOperations.updateMePreferredWorkspace, WorkspacesOperations.getMeAccess,
        )
        assertEquals(
            listOf("GET /workspaces/api/v1/", "POST /workspaces/api/v1/", "PUT /workspaces/api/v1/me/preferred-workspace", "GET /workspaces/api/v1/me/access"),
            used.map { "${it.method} ${it.path}" },
        )
        assertEquals(setOf(AuthRequirement.Required), used.map { it.auth }.toSet())
    }
}
