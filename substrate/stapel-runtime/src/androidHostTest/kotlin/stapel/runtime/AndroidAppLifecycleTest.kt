package stapel.runtime

import android.app.Activity
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidAppLifecycleTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun lifecycle() = platformAppLifecycle(PlatformContext(app), CoroutineScope(Dispatchers.Unconfined))

    private fun activity(): ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java)

    /** A translucent activity (a permission prompt) over [main]: [main] is paused, never stopped. */
    private fun promptOver(main: ActivityController<Activity>) {
        main.pause()
        val prompt = activity().create().start().resume()
        prompt.pause()
        main.resume()
        prompt.stop().destroy()
    }

    @Test
    fun aPromptOverAnActivityStartedBeforeTheLifecycleLeavesTheAppInFront() {
        val main = activity().setup()
        val lifecycle = lifecycle()
        promptOver(main)
        assertEquals(AppPhase.Foreground, lifecycle.phase.value, "the app in front is said to be in the background")
        main.pause().stop()
        assertEquals(AppPhase.Background, lifecycle.phase.value)
        main.start().resume()
        assertEquals(AppPhase.Foreground, lifecycle.phase.value)
    }

    @Test
    fun aLifecycleCreatedBeforeTheFirstActivityFollowsIt() {
        val lifecycle = lifecycle()
        assertEquals(AppPhase.Background, lifecycle.phase.value)
        val main = activity().setup()
        assertEquals(AppPhase.Foreground, lifecycle.phase.value)
        promptOver(main)
        assertEquals(AppPhase.Foreground, lifecycle.phase.value)
        main.pause()
        assertEquals(AppPhase.Foreground, lifecycle.phase.value, "a paused activity is still in sight")
        main.stop()
        assertEquals(AppPhase.Background, lifecycle.phase.value)
        main.destroy()
        assertEquals(AppPhase.Background, lifecycle.phase.value)
    }
}
