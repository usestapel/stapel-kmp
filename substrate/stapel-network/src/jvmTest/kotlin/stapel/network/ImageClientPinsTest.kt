package stapel.network

import io.ktor.client.engine.okhttp.OkHttpConfig
import okhttp3.CertificatePinner
import kotlin.test.Test
import kotlin.test.assertEquals

class ImageClientPinsTest {
    private val pins = CertificatePins.Builder().pin("api.example.com", "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "sha256/AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=").build()

    private fun pinner(pins: CertificatePins): CertificatePinner = platformImageClient(pins).use { client ->
        (client.engine.config as OkHttpConfig).preconfigured?.certificatePinner ?: CertificatePinner.DEFAULT
    }

    @Test
    fun theImageClientPinsWhatTheTransportPins() {
        assertEquals(
            pins.byHost.flatMap { (host, set) -> set.map { "$host $it" } },
            pinner(pins).pins.map { "${it.pattern} ${it.hashAlgorithm}/${it.hash.base64()}" },
        )
    }

    @Test
    fun noPinsMeansNoPinner() {
        assertEquals(emptySet(), pinner(CertificatePins.None).pins)
    }
}
