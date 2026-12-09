package stapel.ui.skin

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The arming decorator overrides every slot of the skin contract, so no slot's event is ever dropped. */
class TrackingSkinTest {
    @Test
    fun everySlotOfTheContractIsOverridden() {
        val slots = StapelSkin::class.java.methods.filter { !Modifier.isStatic(it.modifiers) && it.declaringClass == StapelSkin::class.java }
        val own = TrackingSkin::class.java.declaredMethods.map { it.name to it.parameterTypes.toList() }.toSet()
        val missing = slots.filter { (it.name to it.parameterTypes.toList()) !in own }.map { it.name }
        assertTrue(slots.size > 20, "the contract was read: ${slots.map { it.name }}")
        assertEquals(emptyList(), missing, "slots TrackingSkin does not arm")
    }

    @Test
    fun wrappingIsIdempotentAndEqualToTheSkinItWraps() {
        val once = TrackingSkin.of(FoundationSkin)
        assertSame(once, TrackingSkin.of(once))
        assertEquals(TrackingSkin.of(FoundationSkin), once)
    }
}
