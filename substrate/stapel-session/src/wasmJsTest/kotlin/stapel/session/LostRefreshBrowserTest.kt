package stapel.session

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.runtime.PlatformContext
import stapel.runtime.platformConnectivity
import kotlin.test.Test

/** With the platform's own [stapel.runtime.Connectivity], which takes an unreached server for "offline" for 5 s. */
class LostRefreshBrowserTest {
    private fun TestScope.guessing() = platformConnectivity(PlatformContext(), backgroundScope)

    @Test
    fun aLostRefreshIsRepeatedAtOnce() = runTest { aLostRefreshIsRepeatedAtOnce { guessing() } }

    @Test
    fun aRefreshLostForGoodIsReported() = runTest { aRefreshLostForGoodIsReported { guessing() } }
}
