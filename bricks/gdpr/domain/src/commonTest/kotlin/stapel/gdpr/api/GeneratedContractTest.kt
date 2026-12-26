package stapel.gdpr.api

import kotlinx.serialization.SerializationException
import stapel.gdpr.ClosureAddresses
import stapel.gdpr.api.error.GdprErrorCatalog
import stapel.gdpr.error.BY_CODE
import stapel.result.ErrorCode
import stapel.wire.CODEGEN_RUNTIME_ABI
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated gdpr client against its pinned contract (stapel-gdpr 0.10.3). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, GdprContract.RUNTIME_ABI)
        assertEquals("0.10.3", GdprContract.VERSION)
    }

    @Test
    fun everyContractExampleDecodes() {
        val failures = GdprContractExamples.all.mapNotNull { example ->
            try {
                WireJson.decodeFromString(example.serializer, example.json)
                null
            } catch (e: SerializationException) {
                "${example.operationId} ${e.message?.lineSequence()?.first()}"
            }
        }
        assertEquals(emptyList(), failures)
    }

    /** A re-pin that drops a key the closing reacts to stops here. */
    @Test
    fun theContractDeclaresEveryKeyTheLibraryReactsTo() {
        assertEquals(emptyList(), BY_CODE.keys.filter { GdprErrorCatalog.spec(ErrorCode(it)) == null })
    }

    @Test
    fun theDefaultAddressesAreTheContracts() {
        val own = ClosureAddresses()
        assertEquals(
            listOf(GdprOperations.userAccountClose, GdprOperations.userAccountCancelClose, GdprOperations.getUserAccountCloseStatus).map { it.module to it.path },
            listOf(own.close, own.cancel, own.status).map { it.module to it.path },
        )
        assertEquals("POST", GdprOperations.userAccountClose.method)
    }
}
