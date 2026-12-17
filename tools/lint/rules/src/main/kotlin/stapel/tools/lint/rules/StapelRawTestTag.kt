package stapel.tools.lint.rules

import dev.detekt.api.Config
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import stapel.tools.lint.StapelRule

/**
 * `StapelRawTestTag` (the UI interaction canon, G-U1): a test tag is written only through the seam —
 * `Modifier.stapelTestTag(tag)` / `stapelTestTag(tag, key)` for a non-interactive element, the event or mark
 * of an interactive one (the theme derives its tag) — so tags follow `LocalStapelTestTags` (off in release
 * builds) and share the identity of the analytics record. **Reports**:
 * - a call of `testTag(…)` (any receiver: `Modifier.testTag(…)`, `.testTag(…)`), also under an import alias of
 *   `androidx.compose.ui.platform.testTag` / `androidx.compose.ui.semantics.testTag`;
 * - the property form `testTag = …` (bare, `this.testTag`, `this@x.testTag`, any receiver; or an alias of
 *   `androidx.compose.ui.semantics.testTag`) inside a `semantics { }` / `clearAndSetSemantics { }` block, a
 *   lambda declared as `SemanticsPropertyReceiver.() -> Unit` (a variable holding it: reported at the
 *   assignment), or a function with a `SemanticsPropertyReceiver` receiver;
 * - any reference to `SemanticsProperties.TestTag` (`set(SemanticsProperties.TestTag, x)`, `config[…]`) and
 *   an import of it.
 *
 * A spec's or wrapper's named argument `testTag = …` is not the property form and passes. **Exempt** tests
 * by default; a project exempts the seam's own file in its overlay (this repository: `stapel-ui`'s
 * `TestTags.kt`). **Cannot see** (no type resolution) a tag set through a helper of the app's own that wraps
 * `testTag` (only its definition is reported), or a `SemanticsPropertyReceiver.() -> Unit` lambda passed
 * straight to a parameter of that type (only one held in a declared variable is seen).
 */
public class StapelRawTestTag(config: Config) : StapelRule(
    config,
    "A test tag is written outside the seam (raw testTag).",
) {
    /** Names the file calls `testTag` by: the name itself and import aliases of the Compose functions. */
    private var callNames: Set<String> = setOf(TEST_TAG)

    /** Names the file assigns the semantics property by: the name itself and aliases of the semantics one. */
    private var propertyNames: Set<String> = setOf(TEST_TAG)

    override fun visitKtFile(file: KtFile) {
        val imports = file.importDirectives
        callNames = setOf(TEST_TAG) + imports.aliasesOf(PLATFORM_TEST_TAG, SEMANTICS_TEST_TAG)
        propertyNames = setOf(TEST_TAG) + imports.aliasesOf(SEMANTICS_TEST_TAG)
        super.visitKtFile(file)
    }

    /** detekt visitor: an import of `SemanticsProperties.TestTag` (its uses are then bare `TestTag`). */
    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        if (importDirective.importedFqName?.asString() == SEMANTICS_PROPERTY) {
            report(importDirective, "SemanticsProperties.TestTag", FIX)
        }
    }

    /** detekt visitor: `testTag(…)` calls, by name or alias. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeExpression?.text !in callNames) return
        report(expression, "testTag(", FIX)
    }

    /** detekt visitor: `SemanticsProperties.TestTag` (any qualification). */
    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        val selector = expression.selectorExpression as? KtNameReferenceExpression ?: return
        if (selector.getReferencedName() != "TestTag") return
        if (expression.receiverExpression.lastName() != "SemanticsProperties") return
        if (expression.getParentOfType<KtImportDirective>(strict = true) != null) return // reported as the import
        report(expression, "SemanticsProperties.TestTag", FIX)
    }

    /** detekt visitor: `testTag = …` in a semantics receiver's scope. */
    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationToken != KtTokens.EQ) return
        val name = when (val left = expression.left) {
            is KtNameReferenceExpression -> left.getReferencedName()
            is KtQualifiedExpression -> (left.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            else -> null
        }
        if (name !in propertyNames) return
        if (!inSemanticsScope(expression)) return
        report(expression, "semantics { testTag = }", FIX)
    }

    private fun inSemanticsScope(expression: KtBinaryExpression): Boolean {
        var lambda = expression.getParentOfType<KtLambdaExpression>(strict = true)
        while (lambda != null) {
            val owner = lambda.getParentOfType<KtCallExpression>(strict = true)
            if (owner != null && owner.calleeExpression?.text in SEMANTICS_BLOCKS && owner.isOwnerOf(lambda)) return true
            val holder = lambda.parent as? KtProperty
            if (holder?.typeReference?.text?.isSemanticsReceiverType() == true) return true
            lambda = lambda.getParentOfType(strict = true)
        }
        var function = expression.getParentOfType<KtNamedFunction>(strict = true)
        while (function != null) {
            if (function.receiverTypeReference?.text?.trim() == RECEIVER) return true
            function = function.getParentOfType(strict = true)
        }
        return false
    }

    private fun KtCallExpression.isOwnerOf(lambda: KtLambdaExpression): Boolean =
        lambdaArguments.any { it.getLambdaExpression() == lambda } ||
            valueArguments.any { it.getArgumentExpression() == lambda }

    private fun String.isSemanticsReceiverType(): Boolean =
        replace(Regex("""\s+"""), "").removePrefix("(").startsWith("$RECEIVER.(")

    private fun org.jetbrains.kotlin.psi.KtExpression.lastName(): String? = when (this) {
        is KtNameReferenceExpression -> getReferencedName()
        is KtQualifiedExpression -> (selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
        else -> null
    }

    private fun List<KtImportDirective>.aliasesOf(vararg fqNames: String): Set<String> =
        filter { it.importedFqName?.asString() in fqNames }.mapNotNull { it.aliasName }.toSet()

    private companion object {
        const val TEST_TAG = "testTag"
        const val PLATFORM_TEST_TAG = "androidx.compose.ui.platform.testTag"
        const val SEMANTICS_TEST_TAG = "androidx.compose.ui.semantics.testTag"
        const val SEMANTICS_PROPERTY = "androidx.compose.ui.semantics.SemanticsProperties.TestTag"
        const val RECEIVER = "SemanticsPropertyReceiver"
        val SEMANTICS_BLOCKS = setOf("semantics", "clearAndSetSemantics")
        const val FIX = "writes a test tag outside the seam: it ships in release builds and is a second name for the element. " +
            "Use Modifier.stapelTestTag(tag) (stapelTestTag(tag, key) for a repeated element) or the element's event or mark."
    }
}
