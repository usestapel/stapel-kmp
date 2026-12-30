@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.SystemPermissions
import stapel.permissions.withinStatusLimit
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** Any kind's handler may wait for ever: the platform and the layer above it do not. */
@OptIn(ExperimentalCoroutinesApi::class)
class SilentHandlerTest {
    private val nfc = PermissionKind("acme.nfc")

    private inner class Silent : PermissionHandler {
        override val kind: PermissionKind = nfc

        override suspend fun status(previous: SystemAnswer?): PermissionStatus = awaitCancellation()

        override suspend fun request(previous: SystemAnswer?): PermissionRequestResult =
            PermissionRequestResult(withinStatusLimit { status(previous) }, prompted = false)
    }

    private val platform = HandlerPermissionPlatform(object : PlatformContext {}, listOf(Silent())) { false }

    @Test
    fun thePlatformBoundsAStatusReadWithoutTheLayer() = runTest {
        assertEquals(PermissionStatus.Unknown, platform.status(nfc, null))
        assertEquals(5_000, currentTime)
    }

    @Test
    fun theLayersLimitHoldsForAStatusAndForAReadInsideARequest() = runTest {
        val system = SystemPermissions(platform, InMemoryPermissionPromptStore(), statusTimeout = 300.milliseconds)
        assertEquals(PermissionStatus.Unknown, system.status(nfc))
        assertEquals(300, currentTime)
        assertEquals(PermissionStatus.Unknown, system.request(nfc))
        assertEquals(600, currentTime)
    }
}
