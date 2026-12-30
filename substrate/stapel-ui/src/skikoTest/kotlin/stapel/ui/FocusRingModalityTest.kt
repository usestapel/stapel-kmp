package stapel.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.runtime.Untracked
import stapel.tokens.Argb
import stapel.tokens.ColorTokens
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.StapelPresetTokens
import stapel.tokens.StapelTokens
import stapel.tokens.ThemeMode
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ChipSpec
import stapel.ui.skin.FoundationSkin
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The focus ring follows the web `:focus-visible` rule: shown for keyboard-driven focus, never after a pointer.
@OptIn(ExperimentalTestApi::class)
class FocusRingModalityTest {
    private var ring = Color.Unspecified
    private var modality: StapelInputModalityState? = null

    private fun ComposeUiTest.window(
        tokens: StapelTokens = StapelDefaultTokens,
        mode: ThemeMode = ThemeMode.Light,
        content: @Composable () -> Unit,
    ) = setContent {
        StapelTheme(skin = FoundationSkin, tokens = tokens, mode = mode) {
            ring = StapelTheme.colors.focusRing
            modality = LocalStapelInputModality.current
            Column(Modifier.padding(16.dp)) { content() }
        }
    }

    // The ring is a 2 dp border on the element's edge: the pixel at the top edge's middle is the ring's colour or not.
    private fun SemanticsNodeInteraction.ringShown(): Boolean {
        val px = captureToImage().toPixelMap()
        val c = px[px.width / 2, 1]
        return abs(c.red - ring.red) + abs(c.green - ring.green) + abs(c.blue - ring.blue) < 0.03f
    }

    private fun ComposeUiTest.tab() {
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
    }

    private fun ComposeUiTest.chip() = window {
        FoundationSkin.Chip(ChipSpec("Fresh", ChipKind.Choice, false, {}, testTag = "subject", event = Untracked("test")), Modifier)
        FoundationSkin.Button(ButtonSpec("Other", {}, ButtonVariant.Secondary, testTag = "other", event = Untracked("test")), Modifier)
    }

    private fun ComposeUiTest.button() = window {
        FoundationSkin.Button(ButtonSpec("Go", {}, ButtonVariant.Secondary, testTag = "subject", event = Untracked("test")), Modifier)
        FoundationSkin.Button(ButtonSpec("Other", {}, ButtonVariant.Secondary, testTag = "other", event = Untracked("test")), Modifier)
    }

    private fun ComposeUiTest.keyboardThenPointer(name: String) {
        val subject = onNodeWithTag("subject")
        val other = onNodeWithTag("other")
        assertTrue(!subject.ringShown(), "$name: no ring before any input")
        tab()
        subject.assertIsFocused()
        assertTrue(subject.ringShown(), "$name: Tab to it shows the ring")
        subject.performClick()
        waitForIdle()
        subject.assertIsFocused()
        assertTrue(!subject.ringShown(), "$name: a click after Tab hides the ring")
        tab()
        other.assertIsFocused()
        assertTrue(other.ringShown(), "$name: Tab after a click shows the ring on the next element")
        assertTrue(!subject.ringShown(), "$name: the element focus left has no ring")
    }

    // A press focuses the element only where Compose requests focus on click (desktop, web); on iOS it never
    // does, so there the press leaves the element unfocused and the ring hidden, and the ring of an element
    // focused BEFORE a press is covered by keyboardThenPointer.
    private fun ComposeUiTest.pointerOnly(name: String, touch: Boolean) {
        val subject = onNodeWithTag("subject")
        val press = if (touch) "a touch" else "a mouse click"
        assertEquals(StapelInputModality.Keyboard, modality?.current, "$name: the window starts in keyboard modality")
        if (touch) subject.performTouchInput { click() } else subject.performClick()
        waitForIdle()
        assertEquals(StapelInputModality.Pointer, modality?.current, "$name: $press switches the window to pointer modality")
        if (aPointerPressFocuses) subject.assertIsFocused() else subject.assertIsNotFocused()
        assertTrue(!subject.ringShown(), "$name: $press leaves no ring on the element")
    }

    @Test
    fun chipRingFollowsKeyboardNotPointer() = runComposeUiTest { chip(); keyboardThenPointer("chip") }

    @Test
    fun buttonRingFollowsKeyboardNotPointer() = runComposeUiTest { button(); keyboardThenPointer("button") }

    @Test
    fun aMouseClickOnAChipLeavesNoRing() = runComposeUiTest { chip(); pointerOnly("chip", touch = false) }

    @Test
    fun aTouchOnAChipLeavesNoRing() = runComposeUiTest { chip(); pointerOnly("chip", touch = true) }

    @Test
    fun aMouseClickOnAButtonLeavesNoRing() = runComposeUiTest { button(); pointerOnly("button", touch = false) }

    @Test
    fun aTouchOnAButtonLeavesNoRing() = runComposeUiTest { button(); pointerOnly("button", touch = true) }

    private fun ComposeUiTest.focusedButton(tokens: StapelTokens) {
        window(tokens) {
            FoundationSkin.Button(ButtonSpec("Go", {}, ButtonVariant.Secondary, testTag = "subject", event = Untracked("test")), Modifier)
        }
        tab()
    }

    private fun Argb.toColor() = Color(value.toInt())

    @Test
    fun theRingTakesTheBrandColourOfTheTheme() = runComposeUiTest {
        val crimson = StapelPresetTokens.all.getValue("crimson")
        assertTrue(crimson.light.brand != StapelDefaultTokens.light.brand, "the preset's brand is not the default blue")
        focusedButton(crimson)
        assertTrue(onNodeWithTag("subject").ringShown())
        assertTrue(ring == crimson.light.brand.toColor(), "the ring colour is the brand colour")
    }

    @Test
    fun anExplicitFocusRingTokenWinsOverTheBrand() = runComposeUiTest {
        val base = StapelPresetTokens.all.getValue("crimson")
        val l = base.light
        val own = Argb(0xFF00AA00u)
        val light = ColorTokens(
            l.surface, l.surfaceRaised, l.surfaceSunken, l.surfaceOverlay, l.text, l.textMuted, l.textSubtle, l.textOnAccent,
            l.border, l.borderSubtle, own, l.brand, l.brandHover, l.brandActive, l.brandSubtle, l.link, l.linkHover,
            l.success, l.successBg, l.successBorder, l.successOn, l.warning, l.warningBg, l.warningBorder, l.warningOn,
            l.error, l.errorBg, l.errorBorder, l.errorOn, l.info, l.infoBg, l.infoBorder, l.infoOn,
        )
        val tokens = StapelTokens(
            light, base.dark, base.fontFamily, base.fontSize, base.fontWeight, base.spacing, base.radii, base.controls,
            base.breakpoints, base.responsive, base.elevation, base.sourceId,
        )
        focusedButton(tokens)
        assertTrue(onNodeWithTag("subject").ringShown())
        assertTrue(ring == own.toColor() && ring != l.brand.toColor(), "the explicit token is the ring colour")
    }

    // A ring the colour of the fill is no ring: on a brand button the ring is told apart by its inner band.
    private fun SemanticsNodeInteraction.ringIsToldApartFromTheFill(): Boolean {
        val px = captureToImage().toPixelMap()
        val fill = px[px.width / 8, px.height / 2]
        return (0..8).any { y ->
            val c = px[px.width / 2, y]
            abs(c.red - fill.red) + abs(c.green - fill.green) + abs(c.blue - fill.blue) > 0.15f
        }
    }

    private fun ComposeUiTest.primaryButton(mode: ThemeMode) = window(mode = mode) {
        FoundationSkin.Button(ButtonSpec("Go", {}, ButtonVariant.Primary, testTag = "subject", event = Untracked("test")), Modifier)
    }

    private fun theRingShowsOnABrandFill(mode: ThemeMode) = runComposeUiTest {
        primaryButton(mode)
        val subject = onNodeWithTag("subject")
        assertTrue(!subject.ringIsToldApartFromTheFill(), "$mode: nothing to see before focus")
        tab()
        subject.assertIsFocused()
        assertTrue(subject.ringIsToldApartFromTheFill(), "$mode: Tab onto a brand button shows a ring that differs from its fill")
        subject.performClick()
        waitForIdle()
        assertTrue(!subject.ringIsToldApartFromTheFill(), "$mode: a click hides it again")
    }

    @Test
    fun theRingOnABrandFilledButtonIsVisibleAgainstItsFillInLight() = theRingShowsOnABrandFill(ThemeMode.Light)

    @Test
    fun theRingOnABrandFilledButtonIsVisibleAgainstItsFillInDark() = theRingShowsOnABrandFill(ThemeMode.Dark)
}
