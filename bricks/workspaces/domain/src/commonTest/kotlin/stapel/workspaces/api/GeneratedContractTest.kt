package stapel.workspaces.api

import kotlinx.serialization.SerializationException
import stapel.result.ErrorCode
import stapel.wire.AuthRequirement
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.WireJson
import stapel.workspaces.DefaultWorkspaceRefusals
import stapel.workspaces.api.error.WorkspacesErrorCatalog
import stapel.workspaces.api.model.WorkspaceResponse
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated workspaces client against its pinned contract (stapel-workspaces 0.44.1, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, WorkspacesContract.RUNTIME_ABI)
        assertEquals("0.44.1", WorkspacesContract.VERSION)
        assertEquals(2, WorkspacesContract.PROFILE)
    }

    @Test
    fun everyContractExampleDecodes() {
        val failures = WorkspacesContractExamples.all.mapNotNull { example ->
            try {
                WireJson.decodeFromString(example.serializer, example.json)
                null
            } catch (e: SerializationException) {
                "${example.operationId} ${e.message?.lineSequence()?.first()}"
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun aWorkspaceOfMoreThanTwoGigabytesDecodes() {
        val json = """{"id":"w","name":"W","slug":"w","type":"work","owner_id":"o","settings":{},"storage_used_bytes":3221225472,
            "storage_limit_bytes":5368709120,"member_count":1,"my_role":"owner","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}"""
        val read = WireJson.decodeFromString(WorkspaceResponse.serializer(), json)
        assertEquals(3_221_225_472L to 5_368_709_120L, read.storageUsedBytes to read.storageLimitBytes)
    }

    /** The keys the library reacts to by itself are the contract's: a re-pin that drops one, or its parameter, stops here. */
    @Test
    fun theContractDeclaresEveryDefaultRefusal() {
        assertEquals(
            setOf("error.403.forbidden_workspace", "error.403.membership_suspended", "error.404.workspace_not_found"),
            DefaultWorkspaceRefusals.keys,
        )
        val undeclared = DefaultWorkspaceRefusals.keys.filter { WorkspacesErrorCatalog.spec(ErrorCode(it)) == null }
        assertEquals(emptyList(), undeclared)
        assertEquals(listOf("reason"), WorkspacesErrorCatalog.spec(ErrorCode("error.403.membership_suspended"))?.params)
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

    @Test
    fun whatUsesUpAnInvitationOrTriesAJoinCodeIsMarkedAndAPreviewIsNot() {
        val marked = listOf(
            WorkspacesOperations.invitationsAccept, WorkspacesOperations.invitationsClaim, WorkspacesOperations.invitationsDecline,
            WorkspacesOperations.getJoinCodes, WorkspacesOperations.createJoinRequests,
        )
        assertEquals(emptyList(), marked.filterNot { it.checksProof }.map { it.id })
        assertEquals(false, WorkspacesOperations.getInvitations.checksProof)
    }
}
