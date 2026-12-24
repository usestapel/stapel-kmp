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

    private val base = mapOf("base.wasm.raw" to "1000", "base.wasm.gzip" to "400", "base.js.raw" to "100", "base.js.gzip" to "50")

    @Test
    fun `the web size is the sum of the files of a kind`(@TempDir dir: File) {
        val wasm = File(dir, "app.wasm").apply { writeBytes(ByteArray(4096) { (it % 7).toByte() }) }
        val js = File(dir, "app.js").apply { writeText("console.log(1)\n".repeat(50)) }
        val sizes = webSizes(listOf(wasm, js, File(dir, "index.html").apply { writeText("<html>") }))
        assertEquals(4096L, sizes["wasm.raw"])
        assertEquals(js.length(), sizes["js.raw"])
        assertTrue(sizes.getValue("wasm.gzip") in 1 until 4096)
    }

    @Test
    fun `the web size ceiling is the base plus the caps of the bricks in the build`() {
        val budget = webSizeBudget(base + mapOf("brick.a" to "default", "brick.b" to "900000/300000 a calendar"), listOf("b", "a"))
        assertEquals(emptyList(), budget.errors)
        assertEquals(mapOf("wasm.raw" to 1_601_000L, "wasm.gzip" to 550_400L, "js.raw" to 100L, "js.gzip" to 50L), budget.ceiling)
        assertEquals(emptyList(), webSizeErrors(budget.ceiling, budget.ceiling))
        assertTrue(webSizeErrors(budget.ceiling + ("wasm.raw" to 1_601_001L), budget.ceiling).single().startsWith("wasm.raw: 1601001 bytes > 1601000"))
    }

    @Test
    fun `a brick without a web size line fails naming the line to add and its cap gives no room`() {
        val budget = webSizeBudget(base + ("brick.a" to "default"), listOf("a", "maps"))
        assertTrue("add `brick.maps=default`" in budget.errors.single(), budget.errors.toString())
        assertEquals(701_000L, budget.ceiling["wasm.raw"])
    }

    @Test
    fun `a web size cap above the default needs a reason and a line needs its brick`() {
        fun errors(vararg lines: Pair<String, String>, partial: Boolean = false) = webSizeBudget(base + lines, listOf("a"), partial).errors
        assertTrue("needs its reason" in errors("brick.a" to "700001/1").single())
        assertTrue("needs its reason" in errors("brick.a" to "1/250001").single())
        assertEquals(emptyList(), errors("brick.a" to "700000/250000"))
        assertTrue("is neither" in errors("brick.a" to "a lot").single())
        assertTrue("remove the line" in errors("brick.a" to "default", "brick.gone" to "default").single())
        assertEquals(emptyList(), errors("brick.a" to "default", "brick.gone" to "default", partial = true))
        assertTrue("unknown line" in errors("brick.a" to "default", "wasm.raw" to "1").single())
        assertTrue("no line" in webSizeBudget(base - "base.js.gzip", emptyList()).errors.single())
        assertTrue("not a byte count" in webSizeBudget(base + ("base.js.raw" to "big"), emptyList()).errors.single())
    }
}
