package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import stapel.tools.lint.StapelRule

/**
 * `StapelHardcodedText` (twin of `stapel/no-hardcoded-text`): text a person reads comes from an i18n
 * bundle (`LocalStapelStrings.current[...]`, a module's `Strings.kt`), never a literal at the place it
 * is shown. The sinks: the first argument (or `text =`) of a text composable (`Text`, `BasicText`, …),
 * a user-facing named argument of a composable or a spec (`title =`, `label =`, `contentDescription =`,
 * `placeholder =`, …) and a semantics property assigned in a `semantics { }` block.
 *
 * Only literals that read as prose fire (the React heuristic: a space between words, or one word of
 * four or more letters); keys (`stapel.ui.close`), ids, formats without letters and test tags never do.
 * Animation labels (`label =` of `animate*`, `rememberInfiniteTransition`, `updateTransition`, …) are
 * debugging names, not copy.
 */
public class StapelHardcodedText(config: Config) : StapelRule(
    config,
    "User-visible text is a literal; take it from the i18n bundle.",
) {
    override val defaultExemptPaths: List<String> = TEST_PATHS + listOf("**/demo/**", "**/showcase/**")

    private val textComposables: List<String> by config(listOf("Text", "BasicText", "StapelText", "ClickableText"))
    private val textArguments: List<String> by config(
        listOf(
            "text", "title", "subtitle", "label", "placeholder", "contentDescription", "message", "supportingText",
            "hint", "description", "headline", "caption", "body", "actionLabel", "confirmLabel", "dismissLabel",
            "cancelLabel", "onClickLabel", "onLongClickLabel", "stateDescription", "emptyText", "errorText",
            "helperText", "badge", "tooltip",
        ),
    )
    private val semanticsProperties: List<String> by config(
        listOf("contentDescription", "stateDescription", "paneTitle", "onClickLabel", "text", "error"),
    )
    private val ignoredCallees: List<String> by config(
        listOf(
            "animate*", "rememberInfiniteTransition", "updateTransition", "rememberTransition", "Crossfade",
            "AnimatedContent", "AnimatedVisibility", "testTag", "Log", "log", "println", "error", "require",
            "check", "requireNotNull", "checkNotNull", "TODO", "Exception", "*Exception", "*Error",
        ),
    )

    private val ignored: List<Regex> by lazy { ignoredCallees.map { Regex(it.replace("*", ".*")) } }

    /** detekt visitor: checks every call expression. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = expression.calleeExpression?.text ?: return
        if (ignored.any { it.matches(callee) }) return
        val composable = callee.firstOrNull()?.isUpperCase() == true
        expression.valueArguments.forEachIndexed { i, arg ->
            val value = arg.getArgumentExpression() as? KtStringTemplateExpression ?: return@forEachIndexed
            val name = arg.getArgumentName()?.asName?.asString()
            val sink = when {
                name == null -> i == 0 && callee in textComposables
                callee in textComposables && name == "text" -> true
                else -> name in textArguments && (composable || name.endsWith("Label") || name == "contentDescription")
            }
            if (sink) check(value, if (name != null) "$name =" else "$callee(...)")
        }
    }

    /** detekt visitor: checks every binary expression. */
    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationReference.text != "=") return
        val left = expression.left as? KtNameReferenceExpression ?: return
        if (left.getReferencedName() !in semanticsProperties) return
        val value = expression.right as? KtStringTemplateExpression ?: return
        val lambda = expression.getStrictParentOfType<KtLambdaExpression>() ?: return
        val owner = (lambda.parent?.parent as? KtCallExpression) ?: (lambda.parent?.parent?.parent as? KtCallExpression)
        val ownerName = owner?.calleeExpression?.text ?: return
        if (ownerName == "semantics" || ownerName == "clearAndSetSemantics") check(value, "${left.getReferencedName()} =")
    }

    private fun check(value: KtStringTemplateExpression, where: String) {
        val literal = value.entries.filterIsInstance<KtLiteralStringTemplateEntry>().joinToString(" ") { it.text }
        if (!looksLikeProse(literal)) return
        report(
            value,
            literal.trim(),
            "is user-visible text written as a literal ($where). Add a key to the module's i18n bundle " +
                "(Strings.kt / I18nBundle) and read it through LocalStapelStrings.current; tests, demos and stories are exempt.",
        )
    }

    /** Shared helpers, public for tests and tools. */
    public companion object {
        /** Format placeholders: `%d`, `%1$s`, `%.2f`, `{count}`. */
        private val FORMAT = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]|\{\w+}""")
        private val KEY = Regex("""[a-z0-9_]+(?:[.\-][a-z0-9_]+)+""")
        private val SYMBOLS = Regex("""[\d\s.,:;!?%$#@/\\|()\[\]{}<>=+*~`^&\-]+""")

        /** The React rule's prose heuristic, with keys (`stapel.ui.close`) and identifiers excluded. */
        public fun looksLikeProse(raw: String): Boolean {
            val s = raw.trim()
            if (s.length < 3) return false
            if (s.replace(FORMAT, "").none { it.isLetter() }) return false
            if (SYMBOLS.matches(s)) return false
            if (KEY.matches(s)) return false
            if (s.none { it.isWhitespace() }) {
                if (s.first().isLowerCase() && s.any { it.isUpperCase() }) return false
                val letters = s.count { it.isLetter() }
                return letters >= 4 && letters.toDouble() / s.length > 0.6
            }
            return true
        }
    }
}
