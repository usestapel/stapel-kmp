@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UrlForMessageTest {
    @Test
    fun onlySchemeHostAndPortAreNamed() {
        assertEquals("https://h.test:8443", urlForMessage("https://admin:s3cret@h.test:8443/join/s3cret?token=t0k#t0k"))
        assertEquals("wss://[::1]:8000", urlForMessage("wss://[::1]:8000/ws?token=t0k"))
        for (unclear in listOf("/join?token=t0k", "admin:s3cret@h.test", "https://admin:s3cret/x@h.test", "https://admin:12?s3cret@h.test", "https://admin:s3cret", "")) {
            assertEquals("(URL not repeated)", urlForMessage(unclear), unclear)
        }
    }

    @Test
    fun theCleartextEndpointRefusalDoesNotRepeatTheQuery() {
        val client = ClientInfo("com.example.app", "1", "1", ClientPlatform.Android, "Android", "15", "Pixel", "0")
        val message = assertFailsWith<IllegalArgumentException> {
            StapelEnvironment.single("x", "http://10.0.0.5/s3cret?token=t0k", Posture.Live, client)
        }.message!!
        assertTrue("http://10.0.0.5" in message, message)
        assertFalse("s3cret" in message || "t0k" in message, message)
    }
}
