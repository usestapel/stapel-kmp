package stapel.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.result.StapelResult
import stapel.testing.FakeTransport
import stapel.wire.AuthRequirement
import stapel.wire.OperationCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The table of 401 cases shared with the web libraries (`cases-401.json`), run through the pipeline. */
class Cases401Test {
    private fun JsonObject.text(key: String): String? = getValue(key).jsonPrimitive.contentOrNull

    @Test
    fun everyCaseOfTheSharedTable() = runTest {
        val table = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/cases-401.json")).readText()).jsonObject
        val cases = table.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size > 20, "cases: ${cases.size}")
        val wrong = cases.mapNotNull { case ->
            val wire = FakeTransport()
            val session = FakeAuthenticator()
            for (answer in case.getValue("answers").jsonArray.map { it.jsonObject }) {
                val status = answer.getValue("status").jsonPrimitive.int
                val code = answer["code"]?.jsonPrimitive?.contentOrNull
                if (code != null) wire.enqueueEnvelope(status, code) else wire.enqueue(status, if (status == 200) """{"id":"u1"}""" else "")
            }
            val spec = spec<Unit, Me>(
                id = case.text("operation_id")!!, method = "POST", path = "/auth/api/v1/x/", success = mapOf(200 to Me.serializer()),
                auth = if (case.text("auth") == "required") AuthRequirement.Required else AuthRequirement.Optional,
                checksProof = case.getValue("checks_proof").jsonPrimitive.boolean,
            )
            val result = runCatching { StapelTransport(deps(), authenticator = session, transport = wire).execute(spec, OperationCall()) }
            val code = result.fold({ (it as? StapelResult.Err)?.error?.code?.value }, { "sent more than the table says" })
            val expected = Triple(case.getValue("requests").jsonPrimitive.int, case.getValue("refresh").jsonPrimitive.boolean, case.text("result").let { if (it == "none") "stapel.http.401" else it })
            val actual = Triple(wire.requests.size, session.refreshes == 1, code)
            if (expected == actual) null else "${case.text("operation")}, ${case.text("case")}: expected $expected, got $actual"
        }
        assertEquals(emptyList(), wrong)
    }
}
