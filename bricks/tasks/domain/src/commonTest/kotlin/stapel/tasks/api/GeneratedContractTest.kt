package stapel.tasks.api

import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.PatchedTaskUpdateRequest
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.Maybe
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated tasks client against its pinned contract (stapel-tasks 0.5.1, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, TasksContract.RUNTIME_ABI)
        assertEquals("0.5.1", TasksContract.VERSION)
        assertEquals(2, TasksContract.PROFILE)
        assertEquals(0, TasksContractExamples.all.size, "the contract names no examples; decode them here when it does")
    }

    @Test
    fun aPositionKeepsEveryDigit() {
        val json = """{"board_id":"b","columns":[],"cards":{"todo":[{"id":"1","board_id":"b","column":"todo","category":"active",
            "position":"1.000000000000001","title":"T","description":"","creator_id":null,"due_at":"2026-01-02T00:00:00Z"}]},"truncated":true}"""
        val cards = WireJson.decodeFromString(BoardCardsResponse.serializer(), json)
        assertEquals("1.000000000000001", cards.cards!!.getValue("todo").single().position)
    }

    @Test
    fun aFieldIsSentOnlyWhenNamedAndNullClearsIt() {
        assertEquals("""{"priority":null}""", WireJson.encodeToString(PatchedTaskUpdateRequest.serializer(), PatchedTaskUpdateRequest(priority = Maybe.Present(null))))
    }
}
