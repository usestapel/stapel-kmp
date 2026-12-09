package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import stapel.tools.lint.StapelRule

/**
 * `StapelDirectSkinSlot` (stapel-ui MODULE.md, "Wrappers carry defaults"): a screen calls a slot's
 * wrapper (`StapelButton(…)`, `StapelTabs(…)`), never the skin method (`StapelTheme.skin.Button(…)`):
 * the wrapper carries the defaults (floor copy, the shared interaction rules), the skin method takes
 * none. Skins and the wrappers themselves (`stapel-ui`, the skin artifacts) are exempt in this
 * repository's overlay. Slots with no wrapper (`slotsWithoutWrapper`: surfaces a brick composes itself,
 * such as `Floating` and `Backdrop`) pass; a slot that gains a wrapper leaves that list.
 */
public class StapelDirectSkinSlot(config: Config) : StapelRule(
    config,
    "A skin slot is called directly instead of through its wrapper.",
) {
    private val skinReceivers: List<String> by config(listOf("StapelTheme.skin", "skin"))
    private val slotsWithoutWrapper: List<String> by config(listOf("Floating", "Backdrop"))

    /** detekt visitor: checks every call expression. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val parent = expression.parent as? KtDotQualifiedExpression ?: return
        if (parent.selectorExpression != expression) return
        val slot = expression.calleeExpression?.text ?: return
        if (slot.firstOrNull()?.isUpperCase() != true || slot in slotsWithoutWrapper) return
        if (parent.receiverExpression.text !in skinReceivers) return
        report(
            parent,
            "${parent.receiverExpression.text}.$slot(",
            "calls the skin slot directly. Call its wrapper (Stapel$slot(…) and friends): it carries the defaults " +
                "every skin relies on.",
        )
    }
}
