package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTypeProjection
import stapel.tools.lint.StapelRule

/**
 * `StapelSessionFallback`: who signs requests is declared once per graph (`sessionModule()` or
 * `noSessionsModule()` / `stapelApp { withoutSessions() }`), never inferred from an absent binding.
 * Reports `RequestAuthenticator.None` outside the module that declares an app without sessions, and a
 * `getOrNull<T>() ?: <default>` for an auth or session type (`sessionTypes`) — an elvis that fails
 * (`error(…)`, `throw`, `checkNotNull`) is not a fallback and stays allowed. The silent default is the
 * defect: a graph that forgot the session module signs nothing and never refreshes, and nothing says so.
 */
public class StapelSessionFallback(config: Config) : StapelRule(
    config,
    "An auth/session binding falls back to a default instead of being declared.",
) {
    private val noneReferences: List<String> by config(listOf("RequestAuthenticator.None"))
    private val sessionTypes: List<String> by config(
        listOf("RequestAuthenticator", "SessionManager", "TokenVault", "TokenRefresher", "SessionSupport", "InstallationIdentity"),
    )
    private val failing: List<String> by config(listOf("error", "checkNotNull", "requireNotNull", "TODO"))

    /** detekt visitor: checks every dot qualified expression. */
    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        if (noneReferences.any { expression.text == it || expression.text.endsWith(".$it") }) {
            report(
                expression,
                expression.text,
                "silently signs nothing. Declare the app's session support once: sessionModule() (with sign-in) or " +
                    "noSessionsModule() / stapelApp { withoutSessions() } (stapel-network owns the None binding).",
            )
        }
    }

    /** detekt visitor: checks every binary expression. */
    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationReference.text != "?:") return
        val left = expression.left ?: return
        val call = (left as? KtCallExpression) ?: ((left as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression) ?: return
        if (call.calleeExpression?.text != "getOrNull") return
        val type = call.typeArguments.firstOrNull()?.let(KtTypeProjection::getText)?.substringAfterLast('.') ?: return
        if (type !in sessionTypes) return
        if (expression.right.isFailure()) return
        report(
            expression,
            "getOrNull<$type>() ?:",
            "makes the auth/session wiring optional. Use get<$type>() (the graph declares its session support at " +
                "start, and a missing declaration fails there with the fix named), or fail here with error(…).",
        )
    }

    private fun KtExpression?.isFailure(): Boolean = when (this) {
        is KtThrowExpression -> true
        is KtCallExpression -> calleeExpression?.text in failing
        else -> false
    }
}
