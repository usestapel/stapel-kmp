package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.ValueArgument
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import stapel.tools.lint.StapelRule
import stapel.tools.lint.keyValues

/**
 * `StapelPermissionKindLiteral`: a predefined permission kind is named through its artifact
 * (`PermissionKind.Microphone` from `stapel-permissions-microphone`), never rebuilt from its id
 * (`PermissionKind("microphone")`). A literal kind compiles without the artifact on the graph — no
 * handler, no `Info.plist` key check, no manifest entry — and reads `Unsupported` at run time. The
 * predefined ids and the artifact that declares each are data (`predefinedKinds`, `id=artifact`);
 * an app's own kind (`PermissionKind("acme.nfc")`) is untouched. The kind artifacts themselves
 * construct their kinds (exempt in this repository's overlay).
 */
public class StapelPermissionKindLiteral(config: Config) : StapelRule(
    config,
    "A predefined permission kind is constructed from its id instead of being named through its artifact.",
) {
    private val constructors: List<String> by config(listOf("PermissionKind", "PlatformPermissionKind"))
    private val predefinedKinds: List<String> by config(
        listOf(
            "notifications=stapel-permissions-notifications",
            "notifications.provisional=stapel-permissions-notifications",
            "microphone=stapel-permissions-microphone",
            "camera=stapel-permissions-camera",
            "photos.read=stapel-permissions-photos",
            "photos.add=stapel-permissions-photos",
            "photos.pick=stapel-permissions-platform",
            "location.when_in_use=stapel-permissions-location",
            "location.always=stapel-permissions-location",
            "contacts=stapel-permissions-contacts",
            "calendar=stapel-permissions-calendar",
            "bluetooth=stapel-permissions-bluetooth",
            "motion=stapel-permissions-motion",
            "tracking=stapel-permissions-tracking",
        ),
    )

    private val kinds: Map<String, String> by lazy { keyValues(predefinedKinds) }

    /** detekt visitor: checks every call expression. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        check(expression, expression.calleeExpression?.text, expression.valueArguments)
    }

    /** `object Kind : PlatformPermissionKind("…")`: the same construction as a supertype call. */
    override fun visitSuperTypeCallEntry(call: KtSuperTypeCallEntry) {
        super.visitSuperTypeCallEntry(call)
        check(call, call.calleeExpression.typeReference?.text, call.valueArguments)
    }

    private fun check(expression: KtElement, callee: String?, args: List<ValueArgument>) {
        if (callee !in constructors) return
        val arg = args.firstOrNull()?.getArgumentExpression() as? KtStringTemplateExpression ?: return
        val id = (arg.entries.singleOrNull() as? KtLiteralStringTemplateEntry)?.text ?: return
        val artifact = kinds[id] ?: return
        report(
            expression,
            expression.text,
            "rebuilds the predefined kind '$id'. Depend on $artifact and use the kind it declares " +
                "(PermissionKind.<Kind>): the artifact brings the platform handler and the Info.plist check.",
        )
    }
}
