package stapel.auth.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `rememberTextFieldState` puts its text into the saved instance state: an identifier may go there, a secret may not. */
class SecretFieldsTest {
    @Test
    fun onlyAnIdentifierFieldIsSaveable() {
        val sources = File("src/commonMain/kotlin").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty(), "no sources under ${File("").absolutePath}")
        val saveable = sources.flatMap { file ->
            file.readLines().filter { "rememberTextFieldState(" in it }.map { "${file.name}: ${it.trim()}" }
        }
        assertTrue(saveable.isNotEmpty(), "the scan sees no identifier field: it checks nothing")
        assertEquals(emptyList(), saveable.filterNot { "rememberTextFieldState(step.identifier)" in it }, "use remember { TextFieldState() }")
    }
}
