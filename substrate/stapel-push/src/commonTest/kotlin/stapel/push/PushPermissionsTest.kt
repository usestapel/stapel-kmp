package stapel.push

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.permissions.GrantLimit
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.PromptChoice
import stapel.permissions.ScenarioPurpose
import stapel.permissions.SystemAnswer
import stapel.permissions.SystemPermissions
import stapel.permissions.UnsupportedReason
import stapel.permissions.notifications.Notifications
import stapel.permissions.notifications.NotificationsProvisional
import stapel.push.testing.FakePushProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** The provider's notification permission answered by the permissions layer; the layer's prompt as the rationale. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PushPermissionsTest {
    private class Layer : PermissionPlatform {
        val statuses = mutableMapOf<PermissionKind, PermissionStatus>()
        var answer: PermissionStatus = PermissionStatus.Granted()
        val asked = mutableListOf<PermissionKind>()

        override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus =
            statuses[kind] ?: PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)

        override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult {
            asked += kind
            statuses[kind] = answer
            return PermissionRequestResult(answer, prompted = true)
        }

        override suspend fun openSettings(kind: PermissionKind): Boolean = true
    }

    private val layer = Layer()
    private val system = SystemPermissions(layer, InMemoryPermissionPromptStore())

    @Test
    fun theStatusComesFromTheLayerAndTheRequestToo() = runTest {
        val fake = FakePushProvider()
        val provider = fake.withPermissions(system)
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.CanAsk
        assertEquals(PushPermission.NotDetermined, provider.permission())
        assertEquals(PushPermission.Granted, provider.requestPermission(provisional = false))
        assertEquals(listOf<PermissionKind>(PermissionKind.Notifications), layer.asked)
        assertEquals(0, fake.prompts, "the provider's own prompt is not used")
        assertSame(provider, provider.withPermissions(system), "applied once")
    }

    @Test
    fun everyStatusMapsToAPushPermission() = runTest {
        val provider = FakePushProvider().withPermissions(system)
        val cases = listOf(
            PermissionStatus.Granted() to PushPermission.Granted,
            PermissionStatus.Denied to PushPermission.Denied,
            PermissionStatus.Restricted to PushPermission.Denied,
            PermissionStatus.Misconfigured(listOf("android.permission.POST_NOTIFICATIONS")) to PushPermission.Denied,
            PermissionStatus.Unsupported(UnsupportedReason.NotNeeded) to PushPermission.Granted,
            PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission) to PushPermission.Unsupported,
        )
        for ((status, expected) in cases) {
            layer.statuses[PermissionKind.Notifications] = status
            assertEquals(expected, provider.permission(), "$status")
        }
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.CanAsk
        layer.statuses[PermissionKind.NotificationsProvisional] = PermissionStatus.Granted(setOf(GrantLimit.Provisional))
        assertEquals(PushPermission.Provisional, provider.permission(), "iOS provisional: delivered quietly")
    }

    @Test
    fun anUnknownStatusIsNoPermissionAtAll() = runTest {
        val provider = FakePushProvider().withPermissions(system)
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.Unknown
        assertNull(provider.knownPermission(), "a silence was named an answer")
        val answers = mutableListOf<PushPermission>()
        backgroundScope.launch { provider.permissionAnswers.collect { answers += it } }
        runCurrent()
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.Granted()
        system.status(PermissionKind.Notifications)
        runCurrent()
        assertEquals(PushPermission.Granted, answers.last(), "an answer to anyone's question reaches the controller")
    }

    @Test
    fun aProvisionalRequestAsksTheQuietKind() = runTest {
        val provider = FakePushProvider(platform = DevicePlatform.Ios).withPermissions(system)
        layer.answer = PermissionStatus.Granted(setOf(GrantLimit.Provisional))
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.CanAsk
        provider.requestPermission(provisional = true)
        assertEquals(listOf<PermissionKind>(PermissionKind.NotificationsProvisional), layer.asked)
    }

    @Test
    fun aProviderThatCannotWorkKeepsItsOwnAnswer() = runTest {
        val provider = FakePushProvider(availability = ProviderAvailability.Unsupported("desktop")).withPermissions(system)
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.Granted()
        provider.requestPermission(provisional = false)
        assertTrue(layer.asked.isEmpty())
    }

    @Test
    fun theLayersPromptIsTheRationale() = runTest {
        val permissions = Permissions(system, object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(1_800_000_000_000)
        })
        permissions.attachHost()
        val scenario = PermissionScenario("settings.push", PermissionKind.Notifications, ScenarioPurpose.Essential)
        val rationale = permissionsPushRationale(permissions, scenario)
        layer.statuses[PermissionKind.Notifications] = PermissionStatus.CanAsk

        backgroundScope.launch { permissions.prompt.filterNotNull().first().answer(PromptChoice.Primary) }
        assertTrue(rationale.explain(), "continued and granted")

        layer.statuses[PermissionKind.Notifications] = PermissionStatus.CanAsk
        backgroundScope.launch { permissions.prompt.filterNotNull().first().answer(PromptChoice.Secondary) }
        assertFalse(rationale.explain(), "not now: the OS prompt stays unspent")

        assertFailsWith<IllegalArgumentException> {
            permissionsPushRationale(permissions, PermissionScenario("mic", PermissionKind("microphone"), ScenarioPurpose.Essential))
        }
    }
}
