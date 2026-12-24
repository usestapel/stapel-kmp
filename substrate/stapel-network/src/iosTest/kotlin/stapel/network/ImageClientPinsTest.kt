package stapel.network

import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ImageClientPinsTest {
    private val pins = CertificatePins.Builder().pin("api.example.com", "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "sha256/AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=").build()

    private fun challengeHandler(pins: CertificatePins) =
        platformImageClient(pins).use { (it.engine.config as DarwinClientEngineConfig).challengeHandler }

    @Test
    fun theImageClientAnswersTheTlsChallengeWithThePins() {
        assertNotNull(challengeHandler(pins))
        assertNull(challengeHandler(CertificatePins.None))
    }
}
