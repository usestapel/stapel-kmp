package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StapelUntrackedInteractionTest {
    private val rule get() = StapelUntrackedInteraction(config())

    @Test
    fun `reports handlers born here without an event`() {
        val findings = rule.lintAt(
            """
            fun Row(vm: Vm) {
                Modifier.clickable { vm.open() }
                Modifier.clickable(onClick = vm::open)
                Modifier.combinedClickable(onClick = { vm.open() }, onLongClick = { vm.menu() })
                Modifier.toggleable(value = on, onValueChange = { vm.toggle(it) })
                Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { vm.zoom() }) }
                Modifier.draggable(state, Orientation.Horizontal, onDragStopped = { vm.settle() })
                StapelButton(text = label, onClick = { vm.send() })
                PullToRefreshSpec(refreshing = r, onRefresh = { vm.refresh() })
                val open = { vm.open() }
                Modifier.clickable(onClick = open)
                Modifier.anchoredDraggable(state, Orientation.Horizontal)
            }
            """,
        )
        assertEquals(
            listOf(
                "clickable.onClick", "clickable.onClick", "combinedClickable.onClick", "combinedClickable.onLongClick",
                "toggleable.onValueChange", "detectTapGestures.onDoubleTap", "draggable.onDragStopped",
                "StapelButton.onClick", "PullToRefreshSpec.onRefresh", "clickable.onClick", "anchoredDraggable",
            ),
            subjects(findings),
        )
    }

    @Test
    fun `tracked, forwarded, decorative and movement handlers pass`() {
        val findings = rule.lintAt(
            """
            fun Row(onOpen: () -> Unit, spec: RowSpec, vm: Vm) {
                Modifier.clickable(onClick = onOpen)
                Modifier.clickable(onClick = spec.onClick)
                Modifier.clickable(onClick = tracked("chat.row.opened") { vm.open() })
                Modifier.clickable { track("chat.row.opened"); vm.open() }
                Modifier.clickable { }
                spec.onJump?.let { jump -> Modifier.clickable(onClick = jump) }
                Modifier.clickable(onClick = if (enabled) onOpen else ({ }))
                Modifier.verticalScroll(rememberScrollState())
                Modifier.pointerInput(Unit) { detectDragGestures(onDrag = { _, d -> offset += d }) }
                StapelButton(text = label, onClick = onOpen)
                items.forEach { item -> Modifier.clickable(onClick = item.open) }
            }
            class Holder(private val onTap: () -> Unit) { fun m() = Modifier.clickable(onClick = onTap) }
            fun Swipe(state: S, vm: Vm) {
                Modifier.anchoredDraggable(state, Orientation.Horizontal)
                LaunchedEffect(state.settledValue) { trackEvent("chat.row.swiped") }
            }
            """,
        )
        assertEquals(emptyList(), findings)
    }

    @Test
    fun `tests, demos and stories are exempt`() {
        val code = "fun r(vm: Vm) { Modifier.clickable { vm.open() } }"
        assertTrue(rule.lintAt(code, "/repo/bricks/chat/ui/src/commonTest/kotlin/A.kt").isEmpty())
        assertTrue(rule.lintAt(code, "/repo/bricks/chat/demo/src/commonMain/kotlin/A.kt").isEmpty())
    }
}
