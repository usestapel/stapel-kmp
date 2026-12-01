package stapel.chat.api

import stapel.wire.CODEGEN_RUNTIME_ABI
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated chat client against its pinned contract (stapel-chat 0.13.0, profile 2). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, ChatContract.RUNTIME_ABI)
        assertEquals("0.13.0", ChatContract.VERSION)
        assertEquals("888dd911b3c6baea67c734481f65f71eb8faeec1", ChatContract.REF)
        assertEquals(2, ChatContract.PROFILE)
    }

    @Test
    fun thePinnedContractShipsNoExamples() {
        // stapel-chat 0.13.0's schema carries no named examples; the round trip is proven by the
        // hand-written fixtures of the domain tests instead. A contract that adds examples fails here first.
        assertEquals(0, ChatContractExamples.all.size)
    }
}
