package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals

class StapelDirectSkinSlotTest {
    private val rule get() = StapelDirectSkinSlot(config())

    @Test
    fun `reports a direct slot call`() {
        val findings = rule.lintAt("fun s() { StapelTheme.skin.Tabs(spec, Modifier) }")
        assertEquals(listOf("StapelTheme.skin.Tabs("), subjects(findings))
    }

    @Test
    fun `wrappers, lower-case members and slots without a wrapper pass`() {
        assertEquals(emptyList(), rule.lintAt("fun s() { StapelTabs(spec); StapelTheme.skin.toString(); StapelTheme.colors.text; skin.Floating(m) { } }"))
    }
}
