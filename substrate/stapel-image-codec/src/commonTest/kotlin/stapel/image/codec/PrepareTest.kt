package stapel.image.codec

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import org.koin.dsl.module
import stapel.di.stapelKoin
import stapel.image.DownscalePolicy
import stapel.image.ExifOrientation
import stapel.image.ImageHeader
import stapel.image.ImageProbe
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.KeepReason
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.codec.di.imageCodecModule
import stapel.runtime.StapelDispatchers
import stapel.testing.TestDispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The platform-independent orchestration around a codec, and the Koin factory. */
class PrepareTest {
    private class FakeCodec(private val stored: PixelSize, private val encoded: Int, private val alpha: Boolean? = false) : Codec {
        var probes = 0
        var renders = 0
        var closed = 0

        override suspend fun probe(source: ImageSource, header: ImageHeader): ImageProbe {
            probes++
            return ImageProbe(header.format, stored, header.orientation ?: ExifOrientation.Normal, source.size, header.hasLocation, header.animated)
        }

        override suspend fun render(source: ImageSource, probe: ImageProbe, target: PixelSize): Rendered {
            renders++
            return object : Rendered {
                override val realAlpha: Boolean? = alpha
                override suspend fun encode(format: OutputFormat, quality: Float): ByteArray = ByteArray(encoded)
                override fun close() {
                    closed++
                }
            }
        }
    }

    private fun source(bytes: ByteArray, name: String = "a.png") = ImageSource(name, null, bytes.size.toLong()) { Buffer().apply { write(bytes) } }

    private val pngHeader = byteArrayOf(0x89.toByte()) + "PNG\r\n\u001A\n".encodeToByteArray() +
        byteArrayOf(0, 0, 0, 13) + "IHDR".encodeToByteArray() + byteArrayOf(0, 0, 2, 0, 0, 0, 1, 0, 8, 2, 0, 0, 0) +
        byteArrayOf(0, 0, 0, 0) + byteArrayOf(0, 0, 0, 0) + "IDAT".encodeToByteArray()

    @Test
    fun aGifIsKeptWithoutAskingTheCodec() = runTest {
        val codec = FakeCodec(PixelSize(4000, 3000), 10)
        val prepared = prepareWith(codec, source("GIF89a".encodeToByteArray() + ByteArray(8), "x.gif"), DownscalePolicy.FullHd)
        assertEquals(PrepareOutcome.Kept(KeepReason.Animated), prepared.outcome)
        assertEquals(0, codec.probes + codec.renders, "a GIF is never decoded")
    }

    @Test
    fun aReencodeThatIsNotSmallerAndWasNotNeededKeepsTheSource() = runTest {
        val bytes = pngHeader + ByteArray(100)
        val codec = FakeCodec(PixelSize(512, 256), encoded = 10_000)
        val prepared = prepareWith(codec, source(bytes), DownscalePolicy.FullHd)
        assertEquals(PrepareOutcome.Kept(KeepReason.SmallerAsIs), prepared.outcome)
        assertEquals(1, codec.closed, "the rendered pixels are released")
    }

    @Test
    fun aReencodeTakesTheEncodedBytesAndANameThatMatchesThem() = runTest {
        val bytes = pngHeader + ByteArray(100)
        val codec = FakeCodec(PixelSize(4000, 2000), encoded = 50)
        val prepared = prepareWith(codec, source(bytes, "shot.png"), DownscalePolicy.FullHd)
        assertEquals(PrepareOutcome.Reencoded(PixelSize(4000, 2000), PixelSize(1920, 960), OutputFormat.Jpeg), prepared.outcome)
        assertEquals("shot.jpg", prepared.fileName)
        assertEquals(50L, prepared.size)
        assertEquals(1, codec.closed)
    }

    @Test
    fun undeterminedAlphaOnAnAlphaCapableSourceStaysPng() = runTest {
        val codec = FakeCodec(PixelSize(4000, 2000), encoded = 50, alpha = null)
        val prepared = prepareWith(codec, source(pngHeader + ByteArray(100), "logo.png"), DownscalePolicy.FullHd)
        assertIs<PrepareOutcome.Reencoded>(prepared.outcome)
        assertEquals(OutputFormat.Png, (prepared.outcome as PrepareOutcome.Reencoded).format)
    }

    @Test
    fun theKoinFactoryBindsThePlatformTranscoderOnTheIoDispatcher() = runTest {
        val app = stapelKoin(
            listOf(module { single<StapelDispatchers> { TestDispatchers(StandardTestDispatcher()) } }, imageCodecModule()),
            global = false,
        )
        assertTrue(app.koin.get<ImageTranscoder>() is PlatformImageTranscoder)
        app.close()
    }
}
