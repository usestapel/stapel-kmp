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
 * - carried by the component: the call names its outcome, `event = <Tracking>` (`eventArgument`: a
 *   declared event, `FlowStep(…)` or `Untracked("reason")`; the literal `null` does not count) — the
 *   theme records it when the handler fires;
 * - wrapped: `onClick = tracked(ChatEvents.MessageSent) { … }` (`wrappers`; the component then names
 *   `event = HandlerRecords`, the answer to the required `event`, and is not a double count), or its lambda body calls an
 *   emitter (`track(…)`, `trackEvent(…)`, `trackFlowStep(…)`, or a local holding `rememberTrack()`:
 *   `emitters`, `emitterFactories`);
 * - forwarded: a parameter of the enclosing function or lambda, a constructor property, or a member
 *   of a value (`spec.onClick`) — the event belongs where that handler is born; also a lambda that
 *   invokes such a handler of the canon's vocabulary with a value (`{ spec.onSelect(i) }`,
 *   `{ onCheckedChange(true) }`: `forwardedHandlers`), as a skin does with the spec it draws;
 * - decorative: an empty lambda (`clickable { }` swallowing a click);
 * - not statically known (a call result, a member of another class).
 *
 * A whole-site gesture is fine when the enclosing function emits (`emitters` or `wrappers` anywhere in
 * it). Movement is not an interaction: `verticalScroll`, `horizontalScroll`, `scrollable`, lazy lists,
 * drag and transform deltas (`onDrag`, `onGesture`) need no event; their commit does (`onDragEnd`,
 * `onDragStopped`, `onRefresh`).
 *
 * One interaction is one event: a component call that names `event =` and also wraps or emits in its
 * handler is reported as a double count.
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
    private val emitterFactories: List<String> by config(listOf("rememberTrack"))
    private val eventArgument: String by config("event")
    private val handlerRecords: String by config("HandlerRecords")
    private val forwardedHandlers: List<String> by config(
        listOf(
            "onClick", "onLongClick", "onDoubleClick", "onCheckedChange", "onValueChange", "onToggle", "onSelect", "onSelected",
            "onRefresh", "onSubmit", "onSend", "onConfirm", "onAction", "onTap", "onDoubleTap", "onLongPress", "onDragEnd",
            "onDragStopped",
        ),
    )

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
        val carried = !trailingAllowed && call.valueArguments.any {
            it.getArgumentName()?.asName?.asString() == eventArgument && it.getArgumentExpression()?.text.let { text -> text != "null" && text != handlerRecords }
        }
        for (arg in call.valueArguments) {
            val named = arg.getArgumentName()?.asName?.asString()
            val handler = when {
                named != null -> named.takeIf { it in names }
                arg is KtLambdaArgument && trailingAllowed -> trailingName
                else -> null
            } ?: continue
            val value = arg.getArgumentExpression() ?: continue
            if (carried) {
                if (wrapsOrEmits(value)) {
                    report(
                        value,
                        "$callee.$handler+$eventArgument",
                        "records one interaction twice: the component records its `$eventArgument` and the handler " +
                            "emits too. Keep one (the `$eventArgument`; a computed prop goes into `TrackedEvent`).",
                    )
                }
                continue
            }
            val bad = untracked(value, depth = 0) ?: continue
            report(
                bad,
                "$callee.$handler",
                "creates an interaction with no analytics event. Name it on the component — " +
                    "`$eventArgument = <Catalog>.<Event>` (or `FlowStep(…)`, `Untracked(\"<reason>\")`) — or wrap " +
                    "the handler (`$handler = tracked(<Catalog>.<Event>) { … }`) or emit inside it " +
                    "(`track(…)`, a flow step); forward a handler you received instead of re-creating it. " +
                    "Deliberately untracked: @Suppress(\"StapelUntrackedInteraction\") // <reason>.",
            )
        }
    }

    private fun checkWholeSite(call: KtCallExpression, callee: String) {
        val owner = call.parents.firstOrNull { it is KtDeclarationWithBody } as? KtElement ?: call.containingKtFile
        if (!emits(owner)) {
            report(
                call,
                callee,
                "is a gesture whose outcome no analytics event records. Emit when it settles " +
                    "(`val track = rememberTrack()`; `track(<Catalog>.<Event>)` where the settled value is handled, in this function); " +
                    "deliberately untracked: @Suppress(\"StapelUntrackedInteraction\") // <reason>.",
            )
        }
    }

    /** The born, untracked part of a handler expression, or null when it is tracked, forwarded or unknown. */
    private fun untracked(e: KtExpression, depth: Int): KtExpression? {
        if (depth > 4) return null
        return when (e) {
            is KtParenthesizedExpression -> e.expression?.let { untracked(it, depth + 1) }
            is KtLambdaExpression -> e.takeUnless {
                emits(it.bodyExpression) || it.bodyExpression?.statements.isNullOrEmpty() || forwards(it.bodyExpression)
            }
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

    private fun emits(body: KtElement?): Boolean = body != null &&
        body.collectDescendantsOfType<KtCallExpression>().any { c ->
            val n = c.calleeExpression?.text
            n in emitters || n in wrappers || c.isEmitterLocal()
        }

    /** A call of a local initialised by an emitter factory (`val record = rememberTrack()`; `record(…)`). */
    private fun KtCallExpression.isEmitterLocal(): Boolean {
        val ref = calleeExpression as? KtNameReferenceExpression ?: return false
        val init = resolveLocal(ref) as? KtCallExpression ?: return false
        return init.calleeExpression?.text in emitterFactories
    }

    /** True when [value] is wrapped (`tracked(…)`) or a lambda that emits. */
    private fun wrapsOrEmits(value: KtExpression): Boolean = when (value) {
        is KtCallExpression -> value.calleeExpression?.text in wrappers
        is KtLambdaExpression -> emits(value.bodyExpression)
        is KtParenthesizedExpression -> value.expression?.let(::wrapsOrEmits) ?: false
        else -> false
    }

    /**
     * True when [body] invokes a received handler of the canon's vocabulary (`spec.onSelect(i)`,
     * `item.onClick()`, `spec.onClick?.invoke()`, a parameter `onCheckedChange(true)`): the lambda only
     * passes a value on to a handler whose event is decided where that handler was born.
     */
    private fun forwards(body: KtExpression?): Boolean = body != null &&
        body.collectDescendantsOfType<KtCallExpression>().any { c ->
            when (val callee = c.calleeExpression) {
                is KtNameReferenceExpression -> {
                    val name = callee.getReferencedName()
                    when {
                        name == "invoke" -> {
                            val receiver = (c.parent as? KtQualifiedExpression)?.receiverExpression
                            val last = (receiver as? KtQualifiedExpression)?.selectorExpression ?: receiver
                            last is KtNameReferenceExpression && last.getReferencedName() in forwardedHandlers &&
                                (receiver is KtQualifiedExpression || resolveLocal(last) == null)
                        }
                        name !in forwardedHandlers -> false
                        c.parent is KtQualifiedExpression && (c.parent as KtQualifiedExpression).selectorExpression == c -> true
                        else -> resolveLocal(callee).let { it == null || untracked(it, depth = 1) == null } && isReceived(callee)
                    }
                }
                else -> false
            }
        }

    /** True when [ref] names a parameter of an enclosing function or lambda, or a local initialised from a member. */
    private fun isReceived(ref: KtNameReferenceExpression): Boolean {
        val name = ref.getReferencedName()
        for (scope in ref.parents) {
            when (scope) {
                is KtFunctionLiteral -> if (scope.valueParameters.any { it.name == name }) return true
                is KtFunction -> if (scope.valueParameters.any { it.name == name }) return true
                is KtClass -> if (scope.primaryConstructorParameters.any { it.name == name }) return true
            }
        }
        return resolveLocal(ref) is KtQualifiedExpression
    }
}
