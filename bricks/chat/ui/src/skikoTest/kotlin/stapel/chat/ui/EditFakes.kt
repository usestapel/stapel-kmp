package stapel.chat.ui

import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageFormat
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditRenderer
import stapel.image.edit.WorkingCopy
import kotlin.io.encoding.Base64

/** A 24 × 16 PNG (any decodable picture: the working copy the editor shows). */
private val PNG: ByteArray = Base64.decode(
    "iVBORw0KGgoAAAANSUhEUgAAABgAAAAQCAIAAACDRijCAAAClUlEQVR4nBXSERuGMBiF4XEyicfJJB4nk3icTOKHk0k8TibxOJnE42TS7/j63h9wX+c65xVC0Al6gRIMglFgBJNgFjjBIlgFCDbBLoiCQ3AKsuAS3IIqeASvQAhJJ+klSjJIRomRTJJZ4iSLZJUg2SS7JEoOySnJkktyS6rkkbzygxSdolcoxaAYFUYxKWaFUyyKVYFiU+yKqDgUpyIrLsWtqIpH8aoP0nSaXqM0g2bUGM2kmTVOs2hWDZpNs2ui5tCcmqy5NLemah7Nqz/I0Bl6gzIMhtFgDJNhNjjDYlgNGDbDboiGw3AasuEy3IZqeAyv+SBLZ+ktyjJYRouxTJbZ4iyLZbVg2Sy7JVoOy2nJlstyW6rlsbz2gxydo3cox+AYHcYxOWaHcyyO1YFjc+yO6DgcpyM7LsftqI7H8boP8nSe3qM8g2f0GM/kmT3Os3hWD57Ns3ui5/Ccnuy5PLeneh7P6z8IOuj/yzDA+C+ECeZ/DhZY+d8GO0Q44IQMF9xQ4YH3ezUR6AJ9QAWGwBgwgSkwB1xgCawBAltgD8TAETgDOXAF7kANPIE3fFCki/QRFRkiY8REpsgccZElssZ/ki2yR2LkiJyRHLkid6RGnsgbPyjRJfqESgyJMWESU2JOuMSSWBMktsSeiIkjcSZy4krciZp4Em/6oEyX6TMqM2TGjMlMmTnjMktmzf9KtsyeiZkjc2Zy5srcmZp5Mm/+oEJX6AuqMBTGgilMhbngCkthLVDYCnshFo7CWciFq3AXauEpvOWDKl2lr6jKUBkrpjJV5oqrLJW1/rfZKnslVo7KWcmVq3JXauWpvPWDGl2jb6jG0BgbpjE15oZrLI21QWNr7I3YOBpnIzeuxt2ojafxNn6Q3Alf0XLvqwAAAABJRU5ErkJggg==",
)

/**
 * A renderer that decodes every file to the same 400 × 300 picture and "renders" an edit as the bytes
 * `edited:<turns>`; it records what was decoded and what was rendered.
 */
class FakeRenderer(private val decodable: Boolean = true) : ImageEditRenderer {
    val decoded = mutableListOf<String>()
    val rendered = mutableListOf<Pair<String, ImageEdit>>()

    override suspend fun workingCopy(source: ImageSource, maxLongEdge: Int): WorkingCopy? {
        decoded += source.fileName
        return if (decodable) WorkingCopy(PixelSize(400, 300), PixelSize(24, 16), ImageFormat.Png, PNG) else null
    }

    override suspend fun render(source: ImageSource, edit: ImageEdit, policy: DownscalePolicy): PreparedImage {
        rendered += source.fileName to edit
        if (edit.isEmpty) return PreparedImage.kept(source, KeepReason.Unedited)
        val bytes = "edited:${edit.quarterTurns}".encodeToByteArray()
        return PreparedImage("edited-${source.fileName}", "image/jpeg", bytes.size.toLong(), PrepareOutcome.Kept(KeepReason.AlreadyCompliant)) {
            Buffer().apply { write(bytes) }
        }
    }
}

/** A picked file named [name]. */
fun pickedFile(name: String): ImageSource = ImageSource(name, "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }
