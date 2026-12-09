package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StapelRawNetworkTest {
    @Test
    fun `reports clients and imports outside the seam, not inside`() {
        val code = """
            import io.ktor.client.HttpClient
            val c = HttpClient(engine)
            val s = NSURLSession.sharedSession
        """
        assertEquals(listOf("io.ktor.client.HttpClient", "HttpClient(", "NSURLSession"), subjects(StapelRawNetwork(config()).lintAt(code)))
        val overlay = StapelRawNetwork(config("extraExemptPaths" to listOf("**/substrate/stapel-network/**")))
        assertTrue(overlay.lintAt(code, "/repo/substrate/stapel-network/src/commonMain/kotlin/A.kt").isEmpty())
        assertEquals(emptyList(), StapelRawNetwork(config()).lintAt("val r = http.get(Orders.list())"))
    }
}

class StapelRawStorageTest {
    @Test
    fun `reports platform key-value and keychain access`() {
        val code = """
            import platform.Foundation.NSUserDefaults
            val d = NSUserDefaults.standardUserDefaults
            val p = context.getSharedPreferences("x", 0)
        """
        assertEquals(listOf("platform.Foundation.NSUserDefaults", "NSUserDefaults", "getSharedPreferences("), subjects(StapelRawStorage(config()).lintAt(code)))
        assertEquals(emptyList(), StapelRawStorage(config()).lintAt("val s = cache.store(key)"))
    }
}

class StapelRawSocketTest {
    @Test
    fun `reports sockets outside the realtime seam`() {
        val code = """
            import io.ktor.client.plugins.websocket.webSocket
            suspend fun f() { client.webSocket("wss://x") { } }
        """
        assertEquals(listOf("io.ktor.client.plugins.websocket.webSocket", "webSocket("), subjects(StapelRawSocket(config()).lintAt(code)))
        assertEquals(emptyList(), StapelRawSocket(config()).lintAt("val r = realtime.subscribe(topic)"))
    }
}
