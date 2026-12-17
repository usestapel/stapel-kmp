package stapel.tools.lint.rules

import dev.detekt.api.Config
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import stapel.tools.lint.StapelRule

/**
 * `StapelRawTestTag` (the UI interaction canon, G-U1): a test tag is written only through the seam —
 * `Modifier.stapelTestTag(tag)` / `stapelTestTag(tag, key)` for a non-interactive element, the event or mark
 * of an interactive one (the theme derives its tag) — so tags follow `LocalStapelTestTags` (off in release
 * builds) and share the identity of the analytics record. **Reports** a call of `testTag(…)` (any receiver:
 * `Modifier.testTag(…)`, `.testTag(…)`) and the property form inside a `semantics { }` /
 * `clearAndSetSemantics { }` block (`testTag = …`). A spec's or wrapper's named argument `testTag = …` is
 * not the property form and passes. **Exempt** tests by default; a project exempts the seam's own file in
 * its overlay (this repository: `stapel-ui`'s `TestTags.kt`). **Cannot see** a tag set through a helper of
 * the app's own that wraps `testTag` (only its definition is reported) or a `SemanticsPropertyReceiver`
 * extension called by another name.
 */
public class StapelRawTestTag(config: Config) : StapelRule(
    config,
    "A test tag is written outside the seam (raw testTag).",
) {
    /** detekt visitor: `testTag(…)` calls. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeExpression?.text != "testTag") return
        report(expression, "testTag(", FIX)
    }

    /** detekt visitor: `testTag = …` inside a semantics block. */
    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationToken != KtTokens.EQ) return
        val left = expression.left as? KtNameReferenceExpression ?: return
        if (left.getReferencedName() != "testTag") return
        if (!insideSemanticsBlock(expression)) return
        report(expression, "semantics { testTag = }", FIX)
    }

    private fun insideSemanticsBlock(expression: KtBinaryExpression): Boolean {
        var lambda = expression.getParentOfType<KtLambdaExpression>(strict = true)
        while (lambda != null) {
            val owner = lambda.getParentOfType<KtCallExpression>(strict = true)
            if (owner?.calleeExpression?.text in SEMANTICS_BLOCKS) return true
            lambda = lambda.getParentOfType(strict = true)
        }
        return false
    }

    private companion object {
        val SEMANTICS_BLOCKS = setOf("semantics", "clearAndSetSemantics")
        const val FIX = "writes a test tag outside the seam: it ships in release builds and is a second name for the element. " +
            "Use Modifier.stapelTestTag(tag) (stapelTestTag(tag, key) for a repeated element) or the element's event or mark."
    }
}
