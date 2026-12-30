package stapel.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import stapel.network.RefreshVerdict
import stapel.runtime.NetworkStatus
import stapel.testing.FakeConnectivity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A refresh lost while the device really is offline, which somebody else has found out. */
@OptIn(ExperimentalCoroutinesApi::class)
class LostRefreshOfflineTest {
    private val network = FakeConnectivity()

    /** Offline from the middle of the lost exchange until [back]; the app is frozen for [frozen] meanwhile. */
    private fun TestScope.interrupted(back: Duration?, frozen: Duration = Duration.ZERO): RefreshOverTheNetwork {
        val net = RefreshOverTheNetwork(this, network, listOf(1.seconds))
        backgroundScope.launch {
            delay(0.5.seconds)
            network.set(NetworkStatus.Offline)
            delay((back ?: return@launch) - 0.5.seconds)
            net.frozen = frozen
            network.set(NetworkStatus.Online())
        }
        return net
    }

    @Test
    fun theRepetitionWaitsForTheNetwork() = runTest {
        val net = interrupted(back = 3.seconds)
        assertIs<RefreshVerdict.Refreshed>(net.refresh())
        assertEquals(listOf(0.seconds, 3.seconds), net.sentAt)
    }

    @Test
    fun withoutANetworkTheCallersAreAnsweredAfterEightSeconds() = runTest {
        val net = interrupted(back = null)
        assertEquals(RefreshVerdict.Unavailable, net.refresh())
        assertEquals(8_000, currentTime)
        assertEquals(1, net.sentAt.size)
    }

    /** The timers stood still, the server's did not: by then the old token counts as stolen. */
    @Test
    fun anAppFrozenWhileItWaitsRepeatsNothingAfterwards() = runTest {
        val net = interrupted(back = 3.seconds, frozen = 20.seconds)
        assertEquals(RefreshVerdict.Unavailable, net.refresh())
        assertEquals(1, net.sentAt.size)
    }
}
