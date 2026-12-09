package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import stapel.tools.lint.StapelRule

/**
 * `StapelRawColor` (twin of `stapel/no-raw-colors`): a colour is born in exactly one place, the token
 * source; everything else reads a role (`StapelTheme.colors.<role>`, a skin's own palette). Reports
 * `Color(0xFF…)`, `Color(r, g, b[, a])` / `Color.hsv(…)` / `Color.hsl(…)` with literal channels,
 * `Argb(0x…)` (the token value type), `Color.Red`-style named constants and a `"#RRGGBB[AA]"` string.
 * `Color.Transparent` and `Color.Unspecified` name a relationship, not a colour, and stay allowed.
 */
public class StapelRawColor(config: Config) : StapelRule(
    config,
    "A colour literal outside the token source; read a role from StapelTheme.colors (or the skin's palette) instead.",
) {
    private val constructors: List<String> by config(listOf("Color", "Argb"))
    private val factories: List<String> by config(listOf("Color.hsv", "Color.hsl"))
    private val namedColors: List<String> by config(
        listOf("Black", "DarkGray", "Gray", "LightGray", "White", "Red", "Green", "Blue", "Yellow", "Cyan", "Magenta"),
    )

    /** detekt visitor: checks every call expression. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = expression.calleeExpression?.text ?: return
        val parent = expression.parent
        val qualified = if (parent is KtDotQualifiedExpression && parent.selectorExpression == expression) {
            "${parent.receiverExpression.text}.$name"
        } else {
            name
        }
        val literalChannels = expression.valueArguments.isNotEmpty() &&
            expression.valueArguments.all { it.getArgumentExpression().isNumericLiteral() }
        if (!literalChannels) return
        when {
            qualified in factories -> report(parent, parent.text, MESSAGE)
            parent !is KtDotQualifiedExpression || parent.selectorExpression != expression ->
                if (name in constructors) report(expression, expression.text, MESSAGE)
        }
    }

    /** detekt visitor: checks every dot qualified expression. */
    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        val selector = expression.selectorExpression as? KtNameReferenceExpression ?: return
        if (expression.receiverExpression.text == "Color" && selector.getReferencedName() in namedColors) {
            report(expression, expression.text, MESSAGE)
        }
    }

    /** detekt visitor: checks every string template expression. */
    override fun visitStringTemplateExpression(expression: KtStringTemplateExpression) {
        super.visitStringTemplateExpression(expression)
        val entries = expression.entries
        val only = entries.singleOrNull() as? KtLiteralStringTemplateEntry ?: return
        if (HEX.matches(only.text)) report(expression, expression.text, MESSAGE)
    }

    private fun KtExpression?.isNumericLiteral(): Boolean = when (this) {
        is KtConstantExpression -> text.firstOrNull()?.isDigit() == true || text.startsWith(".")
        is KtPrefixExpression -> (operationReference.text == "-" || operationReference.text == "+") &&
            baseExpression.isNumericLiteral()
        else -> false
    }

    private companion object {
        val HEX = Regex("#(?:[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")
        const val MESSAGE = "is a raw colour. Read a role from StapelTheme.colors (or the skin's own palette); a new " +
            "colour is a token in the theme (tokens-source), never a literal in a library or a screen."
    }
}
