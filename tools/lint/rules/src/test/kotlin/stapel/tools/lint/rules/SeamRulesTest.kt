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

class StapelCredentialHeaderTest {
    @Test
    fun `reports a credential attached outside the origin check, not elsewhere`() {
        val code = """
            import org.w3c.fetch.INCLUDE
            val a = "Authorization" to token
            val b = "x-workspace-id" to id
            fun c(t: String) = "Bearer ${'$'}t"
            fun d() { headers.append(HttpHeaders.Authorization, v); bearerAuth(t) }
        """
        assertEquals(
            listOf("org.w3c.fetch.INCLUDE", "\"Authorization\"", "\"x-workspace-id\"", "\"Bearer \$t\"", "HttpHeaders.Authorization", "bearerAuth("),
            subjects(StapelCredentialHeader(config()).lintAt(code)),
        )
        val overlay = StapelCredentialHeader(config("extraExemptPaths" to listOf("**/stapel/network/CredentialOrigins.kt")))
        assertTrue(overlay.lintAt(code, "/repo/substrate/stapel-network/src/commonMain/kotlin/stapel/network/CredentialOrigins.kt").isEmpty())
        assertTrue(overlay.lintAt(code, "/repo/substrate/stapel-network/src/commonMain/kotlin/stapel/network/Other.kt").isNotEmpty())
        val fine = """
            val a = target.authorization(token)
            val b = "Bearer(***)"
            val c = "Authorization of the camera"
            val d = "Accept" to "*/*"
        """
        assertEquals(emptyList(), StapelCredentialHeader(config()).lintAt(fine))
    }

    private fun found(code: String): List<String> = subjects(StapelCredentialHeader(config()).lintAt(code))

    @Test
    fun `reports the SDK's CSRF header constant`() {
        assertEquals(listOf("CSRF_HEADER"), found("import stapel.network.CSRF_HEADER\nval h = CSRF_HEADER to t"))
        assertEquals(listOf("CSRF_HEADER"), found("val h = stapel.network.CSRF_HEADER to t"))
        assertEquals(listOf("stapel.network.CSRF_HEADER"), found("import stapel.network.CSRF_HEADER as H\nval h = H to t"))
    }

    @Test
    fun `reports the workspace plug-in's header constant, not another DEFAULT_HEADER`() {
        val name = "WorkspaceHeaderPlugin.DEFAULT_HEADER"
        assertEquals(listOf(name), found("val h = WorkspaceHeaderPlugin.DEFAULT_HEADER to t"))
        assertEquals(listOf(name), found("val h = stapel.network.WorkspaceHeaderPlugin.Companion.DEFAULT_HEADER to t"))
        // A long subject is shortened in the finding: the start names the import.
        val imported = found("import stapel.network.WorkspaceHeaderPlugin.Companion.DEFAULT_HEADER\nval h = DEFAULT_HEADER to t")
        assertTrue(imported.single().startsWith("stapel.network.WorkspaceHeaderPlugin"), imported.toString())
        assertEquals(emptyList(), found("val h = TableView.DEFAULT_HEADER\nval g = DEFAULT_HEADER"))
    }

    @Test
    fun `reports a concatenated bearer value`() {
        assertEquals(listOf("\"Bearer\""), found("val v = \"Bearer\" + \" \" + t"))
    }
}
