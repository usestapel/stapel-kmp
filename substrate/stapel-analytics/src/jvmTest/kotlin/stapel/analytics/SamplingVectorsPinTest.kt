package stapel.analytics

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `sampling-vectors.json` is a byte-identical copy of the web's fixture (`@stapel/analytics`,
 * `packages/analytics/test/fixtures/sampling-vectors.json`); `sampling-vectors.json.sha256` pins it
 * (`shasum -a 256` format). The web repository pins the same digest, so a change to either copy fails
 * here until both the copy and both pins move together.
 */
class SamplingVectorsPinTest {
    @Test
    fun theVectorsMatchTheirPin() {
        val pin = File("sampling-vectors.json.sha256").readText().trim().substringBefore(' ')
        val actual = MessageDigest.getInstance("SHA-256").digest(File("sampling-vectors.json").readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(pin, actual, "sampling-vectors.json drifted from its pin: copy the web fixture byte for byte and update both repositories' pins")
    }
}
