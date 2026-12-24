package stapel.image.compose

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BaseUrlMessageTest {
    @Test
    fun aRefusedBaseUrlIsNotRepeatedWithItsSecrets() {
        val message = assertFailsWith<IllegalArgumentException> { HostRelativeUrls("https://admin:s3cret@h.test/?token=t0k") }.message!!
        assertTrue("https://h.test" in message, message)
        assertFalse("s3cret" in message || "t0k" in message, message)
    }
}
