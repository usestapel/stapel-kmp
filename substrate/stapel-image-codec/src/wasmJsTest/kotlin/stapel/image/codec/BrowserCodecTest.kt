package stapel.image.codec

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageFormat
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PrepareOutcome
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserCodecTest {
    private val png = byteArrayOf(0x89.toByte()) + "PNG\r\n\u001A\n".encodeToByteArray() +
        byteArrayOf(0, 0, 0, 13) + "IHDR".encodeToByteArray() + byteArrayOf(0, 0, 0x10, 0, 0, 0, 0x0C, 0, 8, 2, 0, 0, 0) +
        byteArrayOf(0, 0, 0, 0) + byteArrayOf(0, 0, 0, 0) + "IDAT".encodeToByteArray()

    @Test
    fun aPictureIsKeptAsItIsUntilTheBrowserCodecExists() = runTest {
        val source = ImageSource("photo.png", "image/png", png.size.toLong()) { Buffer().apply { write(png) } }
        val prepared = PlatformImageTranscoder(EmptyCoroutineContext).prepare(source, DownscalePolicy.FullHd)
        assertEquals(PrepareOutcome.Kept(KeepReason.Undecodable("${ImageFormat.Png} is not decodable on this device")), prepared.outcome)
        assertEquals("photo.png", prepared.fileName)
    }
}
