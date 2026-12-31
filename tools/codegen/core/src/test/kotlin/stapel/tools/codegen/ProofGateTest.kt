package stapel.tools.codegen

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An operation that looks like it takes a proof is decided by a person: marked, or listed as none with the reason. */
class ProofGateTest {
    private val ref = """{"${'$'}ref":"#/components/schemas/Thing"}"""

    private fun thing(field: String, type: String = """"type":"string"""") =
        """{"Thing":{"type":"object","description":"A thing.","properties":{"$field":{$type,"description":"A field."}},"required":["$field"]}}"""

    private fun body(field: String, type: String = """"type":"string"""", overlay: String? = null) =
        Fixtures.contract(components = thing(field, type), paths = "{" + Fixtures.post("demo_api_v1_a_create", "a", ref, """{"type":"string"}""") + "}", overlay = overlay)

    private fun address(path: String, params: String) =
        Fixtures.contract(paths = "{" + Fixtures.get("demo_api_v1_a_retrieve", path, """{"type":"string"}""", params = params) + "}")

    private fun undecided(dir: Path) = Fixtures.model("demo", dir).diagnostics.counts()["W-PROOF-UNDECIDED"] ?: 0

    private fun failure(dir: Path): String = assertThrows<GenerationFailed> { Generator("demo", dir, requireProofDecisions = true).run() }.message.orEmpty()

    @Test
    fun itIsAnErrorWhereDecisionsAreRequiredAndAWarningElsewhere() {
        val dir = body("sms_code")
        assertEquals(1, undecided(dir))
        Fixtures.generate("demo", dir)
        val message = failure(dir)
        assertTrue("E-PROOF-UNDECIDED" in message && "demo_api_v1_a_create" in message && "body:sms_code" in message, message)
    }

    @Test
    fun aProofIsSeenInTheBodyTheQueryThePathAndAHeader() {
        val names = listOf(
            "code", "backup_code", "new_password", "otp", "invite_token", "accessToken", "passcode", "client_secret", "credential", "signature", "pin",
        )
        assertEquals(names, names.filter { undecided(body(it)) == 1 })
        fun param(where: String, name: String) = """[{"in":"$where","name":"$name","required":true,"description":"P.","schema":{"type":"string"}}]"""
        assertEquals(1, undecided(address("a", param("query", "token"))))
        assertEquals(1, undecided(address("a", param("header", "X-Closure-Token"))))
        assertEquals(1, undecided(address("invitations/{token}", param("path", "token"))))
        assertEquals(1, undecided(address("qr/{key}/scan", param("path", "key"))))
        assertEquals(1, undecided(address("oauth/callback", "[]")), "what a provider sends the person back with is not declared")
    }

    @Test
    fun aProofIsSeenInsideANestedObject() {
        val inner = """"Inner":{"type":"object","description":"I.","properties":{"code":{"type":"string","description":"C."}},"required":["code"]}"""
        val outer = """"Thing":{"type":"object","description":"T.","properties":{"items":{"type":"array","description":"I.","items":{"${'$'}ref":"#/components/schemas/Inner"}}},"required":["items"]}"""
        val dir = Fixtures.contract(
            components = "{$inner,$outer}",
            paths = "{" + Fixtures.post("demo_api_v1_a_create", "a", ref, """{"type":"string"}""") + "}",
        )
        assertEquals(1, undecided(dir))
    }

    @Test
    fun otherNamesDoNotAsk() {
        val names = listOf("title", "language_code", "country_code", "captcha_token", "encoded", "tokenizer", "scope_key", "pinned")
        assertEquals(emptyList(), names.filter { undecided(body(it)) != 0 })
        assertEquals(0, undecided(body("has_password", """"type":"boolean"""")), "a switch is no password")
    }

    @Test
    fun aDecisionEitherWaySettlesIt() {
        val marked = """{"checks_proof":{"operations":["demo_api_v1_a_create"]}}"""
        val none = """{"checks_proof":{"operations":[],"not_proofs":{"demo_api_v1_a_create":"The code of a thing."}}}"""
        for (overlay in listOf(marked, none)) {
            val dir = body("code", overlay = overlay)
            assertEquals(0, undecided(dir))
            val operations = Generator("demo", dir, requireProofDecisions = true).run().model.operations
            assertEquals(overlay == marked, operations.single().checksProof)
        }
    }

    @Test
    fun aDecisionThatIsStaleDoubleOrWithoutAReasonIsRefused() {
        fun overlay(ops: String, id: String, reason: String) = """{"checks_proof":{"operations":[$ops],"not_proofs":{"$id":"$reason"}}}"""
        assertTrue("E-OVERLAY-STALE" in failure(body("title", overlay = overlay("", "demo_api_v1_gone_create", "Gone."))))
        assertTrue("E-OVERLAY-REDUNDANT" in failure(body("code", overlay = overlay("\"demo_api_v1_a_create\"", "demo_api_v1_a_create", "Both."))))
        assertTrue("E-PROOF-UNDECIDED" in failure(body("code", overlay = overlay("", "demo_api_v1_a_create", ""))))
    }

    @Test
    fun everyPinnedContractIsDecided() {
        val dirs = Files.list(Fixtures.repoRoot.resolve("contracts")).use { s -> s.filter { it.isDirectory() }.sorted().toList() }
        assertTrue(dirs.size > 8, "contracts: $dirs")
        val marked = dirs.associate { dir ->
            val brick = dir.name
            brick to ContractParser(ContractSet.load(brick, dir), requireProofDecisions = true).parse().let { model ->
                assertEquals(emptyList(), model.diagnostics.errors, brick)
                model.operations.count { it.checksProof }
            }
        }.filterValues { it > 0 }
        assertEquals(mapOf("auth" to 40, "gdpr" to 2, "profiles" to 1, "workspaces" to 5), marked)
    }
}
