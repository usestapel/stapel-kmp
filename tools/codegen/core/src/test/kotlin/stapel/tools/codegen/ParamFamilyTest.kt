package stapel.tools.codegen

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A query parameter named by a template (`f.<slug>`) is a family of parameters: one map argument. */
class ParamFamilyTest {
    private fun query(name: String, schema: String = """{"type":"string"}""", extra: String = "") =
        """{"in":"query","name":"$name","schema":$schema,"description":"Doc of $name."$extra}"""

    private fun generate(vararg params: String): Map<String, String> {
        val dir = Fixtures.contract(
            paths = "{" + Fixtures.get("demo_api_v1_query_retrieve", "query", """{"type":"object"}""", params = params.joinToString(",", "[", "]")) + "}",
        )
        return Fixtures.generate("demo", dir).files
    }

    private fun Map<String, String>.file(name: String): String = entries.single { it.key.endsWith("/$name.kt") }.value

    private fun Map<String, String>.flat(name: String): String = file(name).replace(Regex("\\s+"), " ")

    @Test
    fun oneFamilyIsOneMapArgumentSentAsOnePairPerValue() {
        val files = generate(query("f.<slug>"))
        val api = files.flat("DemoApi")
        val client = files.flat("DemoApiClient")
        assertTrue("fBySlug: Map<String, List<String>> = emptyMap()" in api, api)
        assertTrue("fBySlug.forEach { (key, values) -> values.forEach { add(\"f.\" + key to it) } }" in client, client)
        assertFalse("\"f.<slug>\"" in files.values.joinToString(""), "the template is never a query name")
    }

    @Test
    fun twoFamiliesAreTwoArguments() {
        val files = generate(query("f.<slug>"), query("r.<slug>"))
        val api = files.flat("DemoApi")
        assertTrue("fBySlug: Map<String, List<String>> = emptyMap()" in api && "rBySlug: Map<String, List<String>> = emptyMap()" in api, api)
        val client = files.flat("DemoApiClient")
        assertTrue("add(\"r.\" + key to it)" in client, client)
    }

    @Test
    fun aFamilyStandsBesideOrdinaryParameters() {
        val files = generate(query("q"), query("f.<slug>"), query("limit", """{"type":"integer"}"""))
        val api = files.flat("DemoApiClient")
        assertTrue("add(\"q\" to q)" in api && "add(\"limit\" to limit?.let { it.toString() })" in api, api)
        assertTrue("add(\"f.\" + key to it)" in api, api)
        val keys = files.flat("DemoKeys")
        assertTrue("fBySlug: Map<String, List<String>> = emptyMap()" in keys, keys)
        assertTrue("put(\"f.\" + key, JsonArray(values.map { JsonPrimitive(it) }))" in keys, "the cache key tells the filters apart: $keys")
    }

    @Test
    fun keysAndValuesReachTheTransportRawWhichEncodesThemOnce() {
        val api = generate(query("f.<slug>")).file("DemoApiClient")
        assertFalse("encode" in api, "the transport percent-encodes every query pair; encoding here would do it twice")
    }

    @Test
    fun aListValuedFamilyIsTheSameMap() {
        val api = generate(query("f.<slug>", """{"type":"array","items":{"type":"string"}}""")).flat("DemoApi")
        assertTrue("fBySlug: Map<String, List<String>> = emptyMap()" in api, api)
    }

    @Test
    fun aRequiredFamilyHasNoDefault() {
        val api = generate(query("f.<slug>", extra = ""","required":true""")).flat("DemoApi")
        assertTrue("fBySlug: Map<String, List<String>>)" in api || "fBySlug: Map<String, List<String>>," in api, api)
        assertFalse("fBySlug: Map<String, List<String>> = " in api, api)
    }

    @Test
    fun aNameClashStopsTheRun() {
        for (params in listOf(listOf(query("f.<slug>"), query("f_by_slug")), listOf(query("f.<slug>"), query("f_<slug>")))) {
            val e = assertThrows<GenerationFailed> { generate(*params.toTypedArray()) }
            assertTrue("E-NAME-COLLISION" in e.message.orEmpty(), e.message)
        }
    }

    @Test
    fun aTemplateThatIsNoFamilyStopsTheRun() {
        val bad = listOf(
            query("<slug>"),
            query("f.<slug>.max"),
            query("f.<a>.<b>"),
            query("f.<slug>", """{"type":"integer"}"""),
            """{"in":"header","name":"X-<slug>","schema":{"type":"string"},"description":"D."}""",
        )
        for (param in bad) {
            val e = assertThrows<GenerationFailed>(param) { generate(param) }
            assertEquals(true, "E-PARAM-FAMILY" in e.message.orEmpty(), e.message)
        }
    }
}
