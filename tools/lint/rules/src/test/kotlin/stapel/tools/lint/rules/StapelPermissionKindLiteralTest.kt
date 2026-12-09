package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StapelPermissionKindLiteralTest {
    private val rule get() = StapelPermissionKindLiteral(config())

    @Test
    fun `reports a predefined kind rebuilt from its id`() {
        val findings = rule.lintAt(
            """
            val a = PermissionKind("bluetooth")
            val b = PermissionKind(id = "location.when_in_use")
            private object K : PlatformPermissionKind("microphone")
            """,
        )
        assertEquals(listOf("PermissionKind(\"bluetooth\")", "PermissionKind(id = \"location.when_in_use\")", "PlatformPermissionKind(\"microphone\")"), subjects(findings))
        assertTrue(findings.first().message.contains("stapel-permissions-bluetooth"))
    }

    @Test
    fun `an app's own kind and named kinds pass`() {
        assertEquals(emptyList(), rule.lintAt("val a = PermissionKind(\"acme.nfc\")\nval b = PermissionKind.Microphone\nval c = PermissionKind(id)"))
    }

    @Test
    fun `the kind artifacts and tests are exempt through paths`() {
        val code = "private object K : PlatformPermissionKind(\"bluetooth\")"
        assertTrue(rule.lintAt(code, "/repo/substrate/stapel-permissions/src/commonTest/kotlin/K.kt").isEmpty())
        val overlay = StapelPermissionKindLiteral(config("extraExemptPaths" to listOf("**/substrate/stapel-permissions-*/src/*Main/**")))
        assertTrue(overlay.lintAt(code, "/repo/substrate/stapel-permissions-bluetooth/src/commonMain/kotlin/K.kt").isEmpty())
    }
}
