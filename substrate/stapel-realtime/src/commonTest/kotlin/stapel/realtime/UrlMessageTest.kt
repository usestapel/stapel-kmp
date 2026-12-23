package stapel.realtime

import stapel.network.CredentialOrigins
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UrlMessageTest {
    private fun refusal(call: () -> Unit): String {
        val message = assertFailsWith<IllegalArgumentException> { call() }.message!!
        assertFalse("s3cret" in message || "t0k" in message, message)
        return message
    }

    @Test
    fun theSocketUrlRefusalDoesNotRepeatSecrets() {
        val message = refusal { socketUrl("https://admin:s3cret@h.test/api?token=t0k", "https://admin:s3cret@other.test/j?token=t0k") }
        assertTrue("base: https://h.test, path: https://other.test" in message, message)
        refusal { socketUrl("https://h.test", "//admin:s3cret@other.test/j?token=t0k") }
    }

    @Test
    fun theSocketRequestRefusalDoesNotRepeatTheQuery() {
        val target = CredentialOrigins(setOf("https://h.test")).target("https://h.test/j/s3cret?token=t0k")!!
        val message = refusal { SocketRequest(target, null) }
        assertTrue("https://h.test" in message, message)
    }
}
