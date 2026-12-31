@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package stapel.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.auth.api.AuthOperations
import stapel.wire.OperationSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The generated operations carry the marks of the overlay: every one that takes something a person typed or presented. */
class ProofOperationsTest {
    private val all: List<OperationSpec<*, *, *>> = AuthOperations::class.java.methods
        .filter { it.parameterCount == 0 && it.returnType == OperationSpec::class.java }
        .map { it.invoke(AuthOperations) as OperationSpec<*, *, *> }

    private val proofs = setOf("code", "backup_code", "otp_code", "password", "old_password", "credential", "challenge_token", "grant_token", "token", "access_token")

    /** They set a password for someone else and ask about a token for a service: no person's proof is checked. */
    private val notProofs = setOf("auth_api_v1_admin_users_create", "auth_api_v1_oauth2_introspect_create")

    @Test
    fun everyOperationWithAProofInItsBodyIsMarked() {
        assertTrue(all.size > 100, "operations found: ${all.size}")
        val unmarked = all.filter { spec ->
            val fields = spec.body?.descriptor?.let { d -> (0 until d.elementsCount).map(d::getElementName) }.orEmpty()
            fields.any { it in proofs } && !spec.checksProof && spec.id !in notProofs
        }.map { it.id }
        assertEquals(emptyList(), unmarked, "add them to checks_proof in contracts/auth/overlay.json")
        assertEquals(40, all.count { it.checksProof })
    }

    @Test
    fun theSharedTableHasTheMarksOfTheGeneratedOperations() {
        val table = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/cases-401.json")).readText()).jsonObject
        val said = table.getValue("cases").jsonArray.map { it.jsonObject }
            .associate { it.getValue("operation_id").jsonPrimitive.content to it.getValue("checks_proof").jsonPrimitive.boolean }
        assertTrue(said.size > 8, "operations in the table: ${said.keys}")
        val marks = all.associate { it.id to it.checksProof }
        assertEquals(said.toSortedMap().toMap(), said.keys.sorted().associateWith { marks[it] })
    }
}
