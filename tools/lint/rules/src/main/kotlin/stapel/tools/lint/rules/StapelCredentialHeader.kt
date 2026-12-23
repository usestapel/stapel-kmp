package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import stapel.tools.lint.StapelRule
import stapel.tools.lint.oneLine

/**
 * `StapelCredentialHeader`: the session's credentials are attached in one place. `CredentialOrigins`
 * (stapel-network) compares the parsed URL's scheme, host and port with the app's own origins, and only the
 * `CredentialTarget` it returns builds a credential header; a request that names `Authorization`, `Cookie`, the
 * CSRF or the workspace header itself, writes a `"Bearer …"` value, calls Ktor's `bearerAuth`, or turns the
 * browser's cookies on has skipped that comparison. The one file that names them is exempt through the overlay.
 */
public class StapelCredentialHeader(config: Config) : StapelRule(
    config,
    "A session credential is attached outside CredentialOrigins.",
) {
    private val headers: List<String> by config(listOf("Authorization", "Proxy-Authorization", "Cookie", "X-Requested-With", "X-Workspace-Id"))
    private val valuePrefixes: List<String> by config(listOf("Bearer "))
    private val references: List<String> by config(
        listOf("HttpHeaders.Authorization", "HttpHeaders.ProxyAuthorization", "HttpHeaders.Cookie", "RequestCredentials.INCLUDE"),
    )
    private val imports: List<String> by config(listOf("org.w3c.fetch.INCLUDE"))
    private val calls: List<String> by config(listOf("bearerAuth", "basicAuth"))

    /** detekt visitor: header names and credential values written as string literals. */
    override fun visitStringTemplateExpression(expression: KtStringTemplateExpression) {
        super.visitStringTemplateExpression(expression)
        val first = (expression.entries.firstOrNull() as? KtLiteralStringTemplateEntry)?.text ?: return
        val name = expression.entries.size == 1 && headers.any { it.equals(first, ignoreCase = true) }
        val value = valuePrefixes.any { first.startsWith(it, ignoreCase = true) }
        if (name || value) report(expression, expression.text.oneLine(), FIX)
    }

    /** detekt visitor: header names taken from a constant (`HttpHeaders.Authorization`). */
    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        val text = expression.text
        if (references.any { text == it || text.endsWith(".$it") }) report(expression, text, FIX)
    }

    /** detekt visitor: the browser's `credentials: "include"`. */
    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        val name = importDirective.importedFqName?.asString() ?: return
        if (name in imports) report(importDirective, name, FIX)
    }

    /** detekt visitor: client helpers that write the header. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = expression.calleeExpression?.text ?: return
        if (name in calls) report(expression, "$name(", FIX)
    }

    private companion object {
        const val FIX = "attaches a session credential without comparing the URL's origin. Ask CredentialOrigins.target(url) " +
            "(stapel-network) and take the header from the CredentialTarget it returns; null means the request goes without."
    }
}
