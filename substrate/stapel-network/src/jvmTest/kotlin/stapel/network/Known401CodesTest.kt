package stapel.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.network.internal.CREDENTIAL_REFUSED
import stapel.network.internal.PROOF_REFUSED
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a 401 means is decided by codes written down in this module. The pinned contracts say which codes the servers have:
 * a code renamed, dropped or added there fails here at the contract update, instead of silently reading as "unknown".
 */
class Known401CodesTest {
    /** Codes of a service whose contract is not pinned here (stapel-recordings). */
    private val elsewhere = setOf("error.401.share_passcode_required")

    /** Treated as unknown on purpose: repeated once after a renewal, except on an operation marked `checksProof`. */
    private val undecided = setOf(
        // May speak of the session's own account, whose renewal then says so, or of the account typed.
        "error.401.account_disabled",
        "error.401.token_invalid",
        "error.401.token_revoked",
        "error.401.user_not_found",
        // About a key of the app or of a feed, not about a person.
        "error.401.analytics_feed_token",
        "error.401.analytics_write_key",
    )

    private val pinned: Set<String> = checkNotNull(File(CONTRACTS).listFiles()).map { File(it, "errors.json") }.filter { it.isFile }
        .flatMap { Json.parseToJsonElement(it.readText()).jsonArray }.map { it.jsonObject }
        .filter { it.getValue("status").jsonPrimitive.int == 401 }.map { it.getValue("code").jsonPrimitive.content }.toSet()

    @Test
    fun everyKnownCodeIsOneAServerHas() {
        assertTrue(pinned.size > 5, "pinned: $pinned")
        assertEquals(emptySet(), CREDENTIAL_REFUSED + PROOF_REFUSED + undecided - elsewhere - pinned, "in no contract: renamed or dropped?")
    }

    @Test
    fun every401CodeOfTheContractsIsDecided() {
        assertEquals(emptySet(), pinned - CREDENTIAL_REFUSED - PROOF_REFUSED - undecided, "decide them in Refused401.kt, or list them here")
    }

    @Test
    fun theSharedTableSaysTheSame() {
        val rule = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/cases-401.json")).readText()).jsonObject.getValue("rule").jsonObject
        fun codes(key: String) = rule.getValue(key).jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(codes("renew_and_repeat_once"), CREDENTIAL_REFUSED)
        assertEquals(codes("never"), PROOF_REFUSED)
    }

    private companion object {
        /** Gradle runs tests in the module directory (substrate/stapel-network). */
        const val CONTRACTS = "../../contracts"
    }
}
