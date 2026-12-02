package stapel.permissions.platform

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The Android "asked once" inference (pure, so it runs on every target) and the handler platform. */
class InferenceTest {
    @Test
    fun androidStatusOfAPermissionThatIsNotGranted() {
        // rationale (null = no activity on screen) × the recorded answer
        val cases = listOf(
            Triple(null, null, PermissionStatus.CanAsk), // never asked: Android cannot tell, the layer can
            Triple(false, null, PermissionStatus.CanAsk),
            Triple(true, null, PermissionStatus.CanAsk),
            Triple(null, SystemAnswer.MayAskAgain, PermissionStatus.CanAsk),
            Triple(false, SystemAnswer.MayAskAgain, PermissionStatus.CanAsk),
            Triple(true, SystemAnswer.MayAskAgain, PermissionStatus.CanAsk),
            Triple(null, SystemAnswer.Final, PermissionStatus.Denied),
            Triple(false, SystemAnswer.Final, PermissionStatus.Denied),
            Triple(true, SystemAnswer.Final, PermissionStatus.CanAsk), // reset since: the system asks again
        )
        for ((rationale, previous, expected) in cases) {
            assertEquals(expected, androidStatus(rationale, previous), "rationale=$rationale previous=$previous")
        }
    }

    @Test
    fun androidAnswerRightAfterThePrompt() {
        assertEquals(PermissionStatus.CanAsk, androidAnswer(rationaleAfter = true, previous = null), "a first refusal")
        assertEquals(PermissionStatus.CanAsk, androidAnswer(rationaleAfter = false, previous = null), "the first prompt dismissed without a choice")
        assertEquals(PermissionStatus.Denied, androidAnswer(rationaleAfter = false, previous = SystemAnswer.MayAskAgain), "a second refusal is final")
        assertEquals(PermissionStatus.CanAsk, androidAnswer(rationaleAfter = true, previous = SystemAnswer.MayAskAgain))
        assertEquals(PermissionStatus.Denied, androidAnswer(rationaleAfter = false, previous = SystemAnswer.Final))
    }

    @Test
    fun aKindWithoutAHandlerHasNoSuchPermission() = runTest {
        val platform = platformPermissions(object : stapel.runtime.PlatformContext {}, listOf(PermissionHandlers.photosPick()))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosPick, null))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), platform.status(PermissionKind("acme.nfc"), null))
        assertEquals(PermissionRequestResult(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), false), platform.request(PermissionKind("acme.nfc"), null))
    }

    @Test
    fun twoHandlersForOneKindAreAWiringError() {
        assertFailsWith<IllegalArgumentException> {
            platformPermissions(object : stapel.runtime.PlatformContext {}, listOf(PermissionHandlers.photosPick(), PermissionHandlers.photosPick()))
        }
    }
}
