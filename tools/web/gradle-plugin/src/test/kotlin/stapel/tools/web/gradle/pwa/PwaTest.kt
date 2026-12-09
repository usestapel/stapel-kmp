package stapel.tools.web.gradle.pwa

import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PwaTest {
    private fun spec(name: String = "Shop \"one\"") = PwaSpec(
        name = name, shortName = "Shop", description = null, themeColor = "#1f6feb", backgroundColor = "#ffffff",
        icon = null, lang = "en", offlineTitle = "Offline", offlineBody = "No connection", offlineRetry = "Retry",
    )

    private fun distribution(app: String = "console.log(1)"): File {
        val dir = Files.createTempDirectory("stapel-pwa").toFile()
        File(dir, "index.html").writeText("<html><head><title>x</title></head><body></body></html>")
        File(dir, "app.js").writeText(app)
        File(dir, "app.js.map").writeText("{}")
        File(dir, "a1.wasm").writeBytes(byteArrayOf(0, 97, 115, 109))
        return dir
    }

    @Test
    fun theDistributionBecomesAnInstallableApp() {
        val dir = distribution()
        writePwa(dir, spec())
        val manifest = File(dir, "manifest.webmanifest").readText()
        assertTrue("\"name\": \"Shop \\\"one\\\"\"" in manifest, manifest)
        assertTrue("\"display\": \"standalone\"" in manifest)
        assertTrue("\"purpose\": \"maskable\"" in manifest)
        for (size in PWA_ICON_SIZES) assertEquals(size, ImageIO.read(File(dir, "icons/icon-$size.png")).width)
        val index = File(dir, "index.html").readText()
        assertTrue(index.indexOf("manifest.webmanifest") < index.indexOf("</head>"))
        assertTrue("<script src=\"pwa.js\"></script>" in index)
        val worker = File(dir, "sw.js").readText()
        for (file in listOf("\"app.js\"", "\"a1.wasm\"", "\"index.html\"", "\"offline.html\"", "\"pwa.js\"", "\"icons/icon-192.png\"")) {
            assertTrue(file in worker, "precached: $file")
        }
        assertFalse("app.js.map" in worker, "source maps are not precached")
        assertFalse("\"sw.js\"" in worker)
        assertTrue("Offline" in File(dir, "offline.html").readText())
    }

    @Test
    fun theCacheIsNamedByTheBuildsContent() {
        fun cacheOf(dir: File) = Regex("stapel-pwa-([0-9a-f]{16})").find(File(dir, "sw.js").readText())!!.groupValues[1]
        val first = distribution().also { writePwa(it, spec()) }
        val same = distribution().also { writePwa(it, spec()) }
        val changed = distribution(app = "console.log(2)").also { writePwa(it, spec()) }
        assertEquals(cacheOf(first), cacheOf(same), "the same build, the same worker: no update offered")
        assertNotEquals(cacheOf(first), cacheOf(changed), "a new build is a new worker")
    }

    @Test
    fun runningTwiceKeepsOneSetOfHeadTags() {
        val dir = distribution()
        writePwa(dir, spec())
        writePwa(dir, spec())
        assertEquals(1, Regex("rel=\"manifest\"").findAll(File(dir, "index.html").readText()).count())
    }
}
