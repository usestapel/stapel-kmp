package stapel.permissions.notifications

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import platform.UserNotifications.UNAuthorizationStatus
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemPermissions
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/** A notification centre that keeps the callbacks: whether, when and how often they are called is the test's. */
private class HeldCentre : NotificationCentre {
    override val inApp = true
    val statuses = mutableListOf<(UNAuthorizationStatus?) -> Unit>()
    val asks = mutableListOf<(Boolean?) -> Unit>()

    /** Not null: every settings query is answered with it at once. */
    var answers: UNAuthorizationStatus? = null

    override fun status(answer: (UNAuthorizationStatus?) -> Unit) {
        statuses += answer
        answers?.let(answer)
    }

    override fun ask(options: ULong, answer: (granted: Boolean?) -> Unit) {
        asks += answer
    }
}

/** `getNotificationSettings` that calls back late, twice or never. */
@OptIn(ExperimentalCoroutinesApi::class)
class IosSilentCentreTest {
    private val kind = PermissionKind.Notifications
    private val centre = HeldCentre()
    private val system = SystemPermissions(
        platformPermissions(object : PlatformContext {}, listOf(IosNotificationsHandler(kind, provisional = false, centre))),
        InMemoryPermissionPromptStore(),
    )

    @Test
    fun aCentreThatNeverCallsBackIsUnknownAtTheLimit() = runTest {
        assertEquals(PermissionStatus.Unknown, system.status(kind))
        assertEquals(5_000, currentTime)
        assertEquals(1, centre.statuses.size, "one question, no polling")
    }

    @Test
    fun aLateCallbackAndASecondOneAreTakenOnce() = runTest {
        system.status(kind)
        centre.statuses.single()(UNAuthorizationStatusAuthorized)
        centre.statuses.single()(UNAuthorizationStatusDenied)
        runCurrent()
        assertEquals(PermissionStatus.Granted(), system.statuses.value[kind])
    }

    @Test
    fun aSilentCentreIsNotAskedForAPrompt() = runTest {
        assertEquals(PermissionStatus.Unknown, system.request(kind))
        assertTrue(centre.asks.isEmpty(), "the prompt's wait has no limit, so a silent centre must not get one")
    }

    @Test
    fun thePromptWaitsWithoutALimit() = runTest {
        centre.answers = UNAuthorizationStatusNotDetermined
        val asked = async { system.request(kind) }
        runCurrent()
        advanceTimeBy(10.hours)
        assertFalse(asked.isCompleted, "the person was given up on")
        centre.answers = UNAuthorizationStatusAuthorized
        centre.asks.single()(true)
        assertEquals(PermissionStatus.Granted(), asked.await())
    }

    @Test
    fun thePersonsAnswerStandsWhenTheCentreGoesSilentAfterIt() = runTest {
        for ((said, status) in listOf(true to PermissionStatus.Granted(), false to PermissionStatus.Denied, null to PermissionStatus.Unknown)) {
            centre.answers = UNAuthorizationStatusNotDetermined
            val asked = async { system.request(kind) }
            runCurrent()
            centre.answers = null
            centre.asks.last()(said)
            assertEquals(status, asked.await(), "the prompt answered $said")
        }
    }
}
