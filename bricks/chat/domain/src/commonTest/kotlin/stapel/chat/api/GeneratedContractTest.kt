package stapel.chat.api

import stapel.wire.CODEGEN_RUNTIME_ABI
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the generated chat client against its pinned contract (stapel-chat 0.14.1, profile 2, and its wire.json). */
class GeneratedContractTest {
    @Test
    fun generatedCodeTargetsThisRuntimeAndThePin() {
        assertEquals(CODEGEN_RUNTIME_ABI, ChatContract.RUNTIME_ABI)
        assertEquals("0.14.1", ChatContract.VERSION)
        assertEquals(ChatContract.VERSION, stapel.chat.api.wire.ChatWire.VERSION, "REST and socket contracts are pinned together")
        assertEquals("2e49ae07126e8cd738e4780f2bd0e1db25c63d1b", ChatContract.REF)
        assertEquals(2, ChatContract.PROFILE)
    }

    @Test
    fun thePinnedContractShipsNoExamples() {
        // stapel-chat 0.14.1's schema carries no named examples; the round trip is proven by the
        // hand-written fixtures of the domain tests instead. A contract that adds examples fails here first.
        assertEquals(0, ChatContractExamples.all.size)
    }
}
