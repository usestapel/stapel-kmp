package stapel.ui

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IconIdsTest {
    /** Every `StapelIcon` member of [StapelIconIds], found by reflection so a new member cannot be forgotten. */
    private fun declaredIds(): Map<String, StapelIcon> =
        StapelIconIds::class.java.declaredMethods
            .filter { it.returnType == StapelIcon::class.java && it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) }
            .associate { it.name to it.invoke(StapelIconIds) as StapelIcon }

    @Test
    fun everyIdOfTheObjectIsDrawnByTheDefaultSetAndHasItsDrawable() {
        val ids = declaredIds()
        assertTrue(ids.size >= 58, "reflection finds the members (${ids.size})")
        val undrawn = ids.filterValues { it.id !in StapelIconIdsDrawn }
        assertTrue(undrawn.isEmpty(), "ids without a glyph in the default set: $undrawn")
        val resources = StapelIconIdsDrawn.filter { id ->
            javaClass.classLoader.getResource("composeResources/stapel.ui.generated.resources/drawable/stapel_icon_${id.replace('-', '_')}.xml") == null
        }
        assertTrue(resources.isEmpty(), "drawn ids without a bundled drawable: $resources")
        assertEquals(ids.values.map { it.id }.toSet(), StapelIconIdsDrawn, "the default set draws exactly the ids of StapelIconIds")
    }
}
