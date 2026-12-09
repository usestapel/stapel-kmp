package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.parents
import stapel.tools.lint.StapelRule

/**
 * `StapelUntrackedInteraction` (twin of `stapel/clickable-needs-event`): an interaction a person commits
 * carries an analytics event at the place where its handler is born.
 *
 * Sites: interaction modifiers and gesture detectors (`clickable`, `combinedClickable`, `toggleable`,
 * `selectable`, `draggable`, `detectTapGestures`, `detectDragGestures`, `pullToRefresh`, …: the
 * `interactions` list, `callee:handler,handler` with `*` marking the parameter a trailing lambda
 * fills), the skin's own components and specs (`components` regex: `Stapel*`, `*Spec`, with the
 * `componentHandlers` named arguments) and whole-site gestures with no commit callback
 * (`anchoredDraggable`, `transformable`, `detectTransformGestures`: `wholeSites`).
 *
 * A handler is fine when it is
 * - wrapped: `onClick = tracked("chat.message.sent") { … }` (`wrappers`), or its lambda body calls an
 *   emitter (`track(…)`, `trackEvent(…)`, `trackFlowStep(…)`: `emitters`);
 * - forwarded: a parameter of the enclosing function or lambda, a constructor property, or a member
 *   of a value (`spec.onClick`) — the event belongs where that handler is born;
 * - decorative: an empty lambda (`clickable { }` swallowing a click);
 * - not statically known (a call result, a member of another class).
 *
 * A whole-site gesture is fine when the enclosing function emits (`emitters` or `wrappers` anywhere in
 * it). Movement is not an interaction: `verticalScroll`, `horizontalScroll`, `scrollable`, lazy lists,
 * drag and transform deltas (`onDrag`, `onGesture`) need no event; their commit does (`onDragEnd`,
 * `onDragStopped`, `onRefresh`).
 */
public class StapelUntrackedInteraction(config: Config) : StapelRule(
    config,
    "An interaction handler is born here without an analytics event.",
) {
    override val defaultExemptPaths: List<String> = TEST_PATHS + listOf("**/demo/**", "**/showcase/**")

    private val interactions: List<String> by config(
        listOf(
            "clickable:onClick*",
            "combinedClickable:onClick*,onLongClick,onDoubleClick",
            "toggleable:onValueChange*",
            "triStateToggleable:onClick*",
            "selectable:onClick*",
            "draggable:onDragStopped",
            "draggable2D:onDragStopped",
            "pullToRefresh:onRefresh",
            "detectTapGestures:onTap*,onDoubleTap,onLongPress",
            "detectDragGestures:onDragEnd",
            "detectHorizontalDragGestures:onDragEnd",
            "detectVerticalDragGestures:onDragEnd",
            "detectDragGesturesAfterLongPress:onDragEnd",
        ),
    )
    private val wholeSites: List<String> by config(
        listOf("anchoredDraggable", "transformable", "detectTransformGestures", "swipeable"),
    )
    private val components: String by config("""Stapel[A-Z]\w*|[A-Z]\w*Spec""")
    private val componentHandlers: List<String> by config(
        listOf(
            "onClick", "onLongClick", "onCheckedChange", "onToggle", "onSelect", "onSelected", "onRefresh",
            "onSubmit", "onSend", "onConfirm", "onAction",
        ),
    )
    private val wrappers: List<String> by config(listOf("tracked"))
    private val emitters: List<String> by config(listOf("track", "trackEvent", "trackFlowStep", "tracked"))

    private val sites: Map<String, List<String>> by lazy {
        interactions.associate { it.substringBefore(':') to it.substringAfter(':', "").split(',').filter(String::isNotBlank) }
    }
    private val componentRegex: Regex by lazy { Regex(components) }

    /** detekt visitor: checks every call expression. */
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = expression.calleeExpression?.text ?: return
        when {
            callee in wholeSites -> checkWholeSite(expression, callee)
            callee in sites -> checkHandlers(expression, callee, sites.getValue(callee), trailingAllowed = true)
            componentRegex.matches(callee) ->
                checkHandlers(expression, callee, componentHandlers, trailingAllowed = false)
        }
    }

    private fun checkHandlers(call: KtCallExpression, callee: String, handlers: List<String>, trailingAllowed: Boolean) {
        val names = handlers.map { it.removeSuffix("*") }
        val trailingName = handlers.firstOrNull { it.endsWith("*") }?.removeSuffix("*")
        for (arg in call.valueArguments) {
            val named = arg.getArgumentName()?.asName?.asString()
            val handler = when {
                named != null -> named.takeIf { it in names }
                arg is KtLambdaArgument && trailingAllowed -> trailingName
                else -> null
            } ?: continue
            val value = arg.getArgumentExpression() ?: continue
            val bad = untracked(value, depth = 0) ?: continue
            report(
                bad,
                "$callee.$handler",
                "creates an interaction with no analytics event. Wrap the handler — " +
                    "`$handler = tracked(\"<area>.<object>.<action>\") { … }` — or emit inside it " +
                    "(`track(…)`, a flow step); forward a handler you received instead of re-creating it. " +
                    "Deliberately untracked: @Suppress(\"StapelUntrackedInteraction\") // <reason>.",
            )
        }
    }

    private fun checkWholeSite(call: KtCallExpression, callee: String) {
        val owner = call.parents.firstOrNull { it is KtDeclarationWithBody } as? KtElement ?: call.containingKtFile
        val emits = owner.collectDescendantsOfType<KtCallExpression>().any {
            val n = it.calleeExpression?.text
            n in emitters || n in wrappers
        }
        if (!emits) {
            report(
                call,
                callee,
                "is a gesture whose outcome no analytics event records. Emit when it settles " +
                    "(`track(\"<area>.<object>.<action>\")` where the settled value is handled, in this function); " +
                    "deliberately untracked: @Suppress(\"StapelUntrackedInteraction\") // <reason>.",
            )
        }
    }

    /** The born, untracked part of a handler expression, or null when it is tracked, forwarded or unknown. */
    private fun untracked(e: KtExpression, depth: Int): KtExpression? {
        if (depth > 4) return null
        return when (e) {
            is KtParenthesizedExpression -> e.expression?.let { untracked(it, depth + 1) }
            is KtLambdaExpression -> e.takeUnless { emits(it.bodyExpression) || it.bodyExpression?.statements.isNullOrEmpty() }
            is KtNamedFunction -> e.takeUnless { emits(it.bodyExpression) }
            is KtCallableReferenceExpression -> e
            is KtCallExpression -> null
            is KtConstantExpression -> null
            is KtIfExpression -> listOfNotNull(e.then, e.`else`).firstNotNullOfOrNull { untracked(it, depth + 1) }
            is KtWhenExpression -> e.entries.mapNotNull { it.expression }.firstNotNullOfOrNull { untracked(it, depth + 1) }
            is KtBinaryExpression -> if (e.operationReference.text == "?:") {
                listOfNotNull(e.left, e.right).firstNotNullOfOrNull { untracked(it, depth + 1) }
            } else {
                null
            }
            is KtQualifiedExpression -> null
            is KtThisExpression -> null
            is KtNameReferenceExpression -> resolveLocal(e)?.let { untracked(it, depth + 1) }
            is KtBlockExpression -> e.statements.lastOrNull()?.let { untracked(it, depth + 1) }
            else -> null
        }
    }

    /** The initializer of a local `val name = …` declared in an enclosing body before [ref]; null otherwise. */
    private fun resolveLocal(ref: KtNameReferenceExpression): KtExpression? {
        val name = ref.getReferencedName()
        for (scope in ref.parents) {
            when (scope) {
                is KtFunctionLiteral -> if (scope.valueParameters.any { it.name == name } || name == "it") return null
                is KtFunction -> if (scope.valueParameters.any { it.name == name }) return null
                is KtClass -> if (scope.primaryConstructorParameters.any { it.name == name }) return null
            }
            if (scope is KtBlockExpression) {
                val local = scope.statements.filterIsInstance<KtProperty>()
                    .lastOrNull { it.name == name && it.textOffset < ref.textOffset && it.isLocal }
                if (local != null) return local.initializer
            }
        }
        return null
    }

    private fun emits(body: KtExpression?): Boolean = body != null &&
        body.collectDescendantsOfType<KtCallExpression>().any { c ->
            val n = c.calleeExpression?.text
            n in emitters || n in wrappers
        }
}
