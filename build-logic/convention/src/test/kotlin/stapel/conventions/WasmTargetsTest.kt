package stapel.conventions

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Inversions of `checkWasmTargets` (the opt-out file) and `checkWebSize` (the web app's budget). */
class WasmTargetsTest {
    private val room = ":substrate:stapel-cache-room|stapel-cache-room|false|:substrate:stapel-cache"
    private val cache = ":substrate:stapel-cache|stapel-cache|true|"
    private val reason = mapOf("stapel-cache-room" to "bundled SQLite has no wasmJs variant")

    @Test
    fun `an opted-out module with a reason and no target passes`() {
        assertEquals(emptyList(), wasmTargetErrors(listOf(cache, room), reason))
    }

    @Test
    fun `a module without the target must be listed`() {
        assertEquals(1, wasmTargetErrors(listOf(cache, room), emptyMap()).size)
        assertTrue(wasmTargetErrors(listOf(cache, room), emptyMap()).single().contains("no line in"))
    }

    @Test
    fun `a listed module that has the target fails, so the line cannot go stale`() {
        val withTarget = room.replace("|false|", "|true|")
        assertTrue(wasmTargetErrors(listOf(cache, withTarget), reason).single().contains("has a wasmJs target; remove the line"))
    }

    @Test
    fun `a line without a reason, or for no module, fails`() {
        assertTrue(wasmTargetErrors(listOf(cache, room), mapOf("stapel-cache-room" to "")).single().contains("without a reason"))
        assertTrue(wasmTargetErrors(listOf(cache, room), reason + ("stapel-gone" to "x")).single().contains("'stapel-gone' is listed"))
    }

    @Test
    fun `a web module may not depend on a module without the target`() {
        val app = ":substrate:stapel-app|stapel-app|true|:substrate:stapel-cache-room"
        assertTrue(wasmTargetErrors(listOf(cache, room, app), reason).single().contains("depends on :substrate:stapel-cache-room"))
    }

    @Test
    fun `the opt-out file keeps comments out and reasons whole`() {
        val parsed = parseWasmOptOuts(listOf("# header", "", "stapel-a=needs X = Y first", "stapel-b="))
        assertEquals(mapOf("stapel-a" to "needs X = Y first", "stapel-b" to ""), parsed)
    }

    @Test
    fun `the repository's opt-out file gives every line a reason`() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, WASM_OPT_OUT) }.first { it.isFile }
        val blank = parseWasmOptOuts(file.readLines()).filterValues { it.isBlank() }
        assertEquals(emptyMap(), blank)
        assertTrue("stapel-cache-room" in parseWasmOptOuts(file.readLines()), "Room's bundled SQLite has no browser build")
    }

    @Test
    fun `the web size budget fails over the ceiling and on unknown or missing lines`(@TempDir dir: File) {
        val wasm = File(dir, "app.wasm").apply { writeBytes(ByteArray(4096) { (it % 7).toByte() }) }
        val js = File(dir, "app.js").apply { writeText("console.log(1)\n".repeat(50)) }
        val sizes = webSizes(listOf(wasm, js, File(dir, "index.html").apply { writeText("<html>") }))
        assertEquals(4096L, sizes["wasm.raw"])
        assertEquals(js.length(), sizes["js.raw"])
        assertTrue(sizes.getValue("wasm.gzip") in 1 until 4096)
        val fits = sizes.mapValues { it.value.toString() }
        assertEquals(emptyList(), webSizeErrors(sizes, fits))
        assertTrue(webSizeErrors(sizes, fits + ("wasm.raw" to "4095")).single().startsWith("wasm.raw: 4096 bytes > budget 4095"))
        assertTrue(webSizeErrors(sizes, fits - "js.gzip").single().contains("js.gzip: no budget line"))
        assertTrue(webSizeErrors(sizes, fits + ("css.raw" to "1")).single().contains("not a measured size"))
        assertTrue(webSizeErrors(sizes, fits + ("js.raw" to "big")).single().contains("not a byte count"))
    }
}
