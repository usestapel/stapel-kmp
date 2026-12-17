package stapel.navigation.compose.engine

import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackChannelInputTest {
    private class Handler(enabled: Boolean) : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, enabled) {
        var completed = 0
        override fun onBackCompleted() {
            completed++
        }
    }

    @Test
    fun aBackWithNoEnabledHandlerGoesToTheFallback() {
        val dispatcher = NavigationEventDispatcher()
        val handler = Handler(enabled = false)
        dispatcher.addHandler(handler)
        val input = BackChannelInput()
        dispatcher.addInput(input)
        var fallback = 0

        assertFalse(input.handled, "the display's handler is disabled until it has drawn a stack it can pop")
        input.requestBack { fallback++ }
        assertEquals(1, fallback, "nobody would receive the back: the navigator pops")
        assertEquals(0, handler.completed)
    }

    @Test
    fun aBackWithAnEnabledHandlerGoesThroughTheDispatcher() {
        val dispatcher = NavigationEventDispatcher()
        val handler = Handler(enabled = false)
        dispatcher.addHandler(handler)
        val input = BackChannelInput()
        dispatcher.addInput(input)
        var fallback = 0

        handler.isBackEnabled = true
        assertTrue(input.handled)
        input.requestBack { fallback++ }
        assertEquals(1, handler.completed, "the handler (an interceptor, a sheet, the display) takes the back")
        assertEquals(0, fallback)

        handler.isBackEnabled = false
        assertFalse(input.handled, "follows the handler being disabled again")
    }

    @Test
    fun anInputAddedAfterTheHandlerSeesItAndARemovedOneFallsBack() {
        val dispatcher = NavigationEventDispatcher()
        val handler = Handler(enabled = true)
        dispatcher.addHandler(handler)
        val input = BackChannelInput()
        assertFalse(input.handled, "not added: no dispatcher (a bare host)")
        dispatcher.addInput(input)
        assertTrue(input.handled)

        dispatcher.removeInput(input)
        assertFalse(input.handled)
        var fallback = 0
        input.requestBack { fallback++ }
        assertEquals(1, fallback)
        assertEquals(0, handler.completed)
    }
}
