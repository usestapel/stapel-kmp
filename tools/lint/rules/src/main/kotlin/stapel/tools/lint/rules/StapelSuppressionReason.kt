package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import stapel.tools.lint.StapelRule

/**
 * `StapelSuppressionReason` (twin of `stapel/require-disable-description`): a suppression of a Stapel
 * rule is a documented decision, not a hole. `@Suppress("Stapel…")` (or `@file:Suppress`) needs a
 * comment that says why: on the annotation's own line after it, or on the line right above it.
 *
 * ```kotlin
 * @Suppress("StapelUntrackedInteraction") // the swipe only reveals actions; the action taps are tracked
 * ```
 */
public class StapelSuppressionReason(config: Config) : StapelRule(
    config,
    "A suppression of a Stapel rule carries no reason.",
) {
    override val defaultExemptPaths: List<String> = emptyList()

    private val prefixes: List<String> by config(listOf("Stapel", "detekt:Stapel", "detekt.Stapel", "stapel:"))

    /** detekt visitor: checks every annotation entry. */
    override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) {
        super.visitAnnotationEntry(annotationEntry)
        val short = annotationEntry.shortName?.asString() ?: return
        if (short != "Suppress" && short != "SuppressWarnings") return
        val ids = annotationEntry.valueArguments.mapNotNull { arg ->
            ((arg.getArgumentExpression() as? KtStringTemplateExpression)?.entries?.singleOrNull() as? KtLiteralStringTemplateEntry)?.text
        }.filter { id -> prefixes.any { id.startsWith(it) } }
        if (ids.isEmpty() || hasReason(annotationEntry)) return
        report(
            annotationEntry,
            "@Suppress(${ids.joinToString()})",
            "has no reason. Say why on the same line (`// <reason>`) or on the line above; a suppression is a decision a reviewer reads.",
        )
    }

    private fun hasReason(entry: KtAnnotationEntry): Boolean {
        val text = entry.containingKtFile.text
        val start = entry.textRange.startOffset
        val end = entry.textRange.endOffset
        val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }
        if (REASON.containsMatchIn(text.substring(end, lineEnd))) return true
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        if (lineStart == 0) return false
        val prevStart = text.lastIndexOf('\n', lineStart - 2) + 1
        val previous = text.substring(prevStart, lineStart - 1).trim()
        return PREVIOUS_REASON.matches(previous)
    }

    private companion object {
        val REASON = Regex("""(//|/\*)\s*\S""")
        val PREVIOUS_REASON = Regex("""(//|/\*|\*).*\S.*""")
    }
}
