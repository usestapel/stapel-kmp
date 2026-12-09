package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import stapel.tools.lint.StapelRule

/**
 * Shared body of the "one seam owns it" rules (network, storage, sockets): an import under one of
 * `imports` (package prefixes or exact names), a call of one of `calls` (`HttpClient`), or a reference
 * to one of `references` (`NSUserDefaults`) outside the modules that own the seam (`extraExemptPaths`).
 */
public abstract class SeamRule(
    config: Config,
    description: String,
    defaultImports: List<String>,
    defaultCalls: List<String>,
    defaultReferences: List<String>,
) : StapelRule(config, description) {
    private val imports: List<String> by config(defaultImports)
    private val calls: List<String> by config(defaultCalls)
    private val references: List<String> by config(defaultReferences)

    /** The fix, appended to every finding. */
    protected abstract val fix: String

    /** detekt visitor: checks every import directive. */
    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        val fq = importDirective.importedFqName?.asString() ?: return
        if (imports.any { fq == it || fq.startsWith("$it.") }) report(importDirective, fq, "is imported outside its seam. $fix")
    }

    /** detekt visitor: checks every call expression. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = expression.calleeExpression?.text ?: return
        if (name in calls) report(expression, "$name(", "is called outside its seam. $fix")
    }

    /** detekt visitor: checks every reference expression. */
    override fun visitReferenceExpression(expression: org.jetbrains.kotlin.psi.KtReferenceExpression) {
        super.visitReferenceExpression(expression)
        if (expression !is KtNameReferenceExpression) return
        val name = expression.getReferencedName()
        if (name !in references) return
        if (generateSequence(expression.parent) { it.parent }.any { it is KtImportDirective }) return
        report(expression, name, "is used outside its seam. $fix")
    }
}
