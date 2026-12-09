package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StapelHardcodedTextTest {
    private val rule get() = StapelHardcodedText(config())

    @Test
    fun `reports prose at text sinks`() {
        val findings = rule.lintAt(
            """
            fun Screen() {
                Text("Sign in to continue")
                Text(text = "Welcome back")
                StapelButton(text = "Send message", onClick = onSend)
                StapelPage(title = "Settings") { }
                Icon(icon, contentDescription = "Close dialog")
                Modifier.semantics { contentDescription = "Recording voice" }
                ButtonSpec(label = "Отправить")
            }
            """,
        )
        assertEquals(
            listOf("Sign in to continue", "Welcome back", "Send message", "Settings", "Close dialog", "Recording voice", "Отправить"),
            subjects(findings),
        )
    }

    @Test
    fun `leaves keys, tags, animation labels, formats and non-sinks alone`() {
        val findings = rule.lintAt(
            """
            fun Screen() {
                Text(strings["chat.composer.send"])
                Text("·")
                Text("12:30")
                Modifier.testTag("chat.send")
                val a = animateFloatAsState(1f, label = "mic-scale")
                val t = rememberInfiniteTransition(label = "pulse dots")
                error("Something went wrong here")
                log.info("Message sent to the server")
                val bundle = mapOf("chat.title" to "Conversations")
                StapelButton(text = strings.send, onClick = onSend)
                Text("stapel.ui.close")
            }
            """,
        )
        assertEquals(emptyList(), findings)
    }

    @Test
    fun `tests, demos and stories are exempt`() {
        val code = """fun s() { Text("Sign in to continue") }"""
        assertTrue(rule.lintAt(code, "/repo/bricks/chat/ui/src/skikoTest/kotlin/A.kt").isEmpty())
        assertTrue(rule.lintAt(code, "/repo/bricks/chat/demo/src/commonMain/kotlin/A.kt").isEmpty())
        assertTrue(rule.lintAt(code, "/repo/showcase/stories/ui/src/commonMain/kotlin/A.kt").isEmpty())
    }

    @Test
    fun `prose heuristic`() {
        assertTrue(StapelHardcodedText.looksLikeProse("Sign in"))
        assertTrue(StapelHardcodedText.looksLikeProse("Cancel"))
        assertFalse(StapelHardcodedText.looksLikeProse("OK"))
        assertFalse(StapelHardcodedText.looksLikeProse("chat.title"))
        assertFalse(StapelHardcodedText.looksLikeProse("onClick"))
        assertFalse(StapelHardcodedText.looksLikeProse("%d / %d"))
    }
}
