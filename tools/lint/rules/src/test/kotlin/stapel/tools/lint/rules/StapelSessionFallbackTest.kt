package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StapelSessionFallbackTest {
    private val rule get() = StapelSessionFallback(config())

    @Test
    fun `reports None and defaulted session bindings`() {
        val findings = rule.lintAt(
            """
            val m = module {
                single { Client(getOrNull<RequestAuthenticator>() ?: RequestAuthenticator.None) }
                single { Cache(koin.getOrNull<SessionManager>() ?: FakeSessions) }
                single { Client(stapel.network.RequestAuthenticator.None) }
            }
            """,
        )
        assertEquals(
            listOf("RequestAuthenticator.None", "getOrNull<RequestAuthenticator>() ?:", "getOrNull<SessionManager>() ?:", "stapel.network.RequestAuthenticator.None"),
            subjects(findings),
        )
    }

    @Test
    fun `failing elvis, other types and the owning module pass`() {
        val code = """
            val a = getOrNull<RequestAuthenticator>() ?: error("declare sessionModule() or noSessionsModule()")
            val b = getOrNull<StapelLogger>() ?: NoopLogger
            val c = getOrNull<SessionManager>() ?: throw IllegalStateException("x")
        """
        assertEquals(emptyList(), rule.lintAt(code))
        val overlay = StapelSessionFallback(config("extraExemptPaths" to listOf("**/stapel/network/di/NetworkModule.kt")))
        assertTrue(overlay.lintAt("val n = RequestAuthenticator.None", "/repo/substrate/stapel-network/src/commonMain/kotlin/stapel/network/di/NetworkModule.kt").isEmpty())
    }
}
