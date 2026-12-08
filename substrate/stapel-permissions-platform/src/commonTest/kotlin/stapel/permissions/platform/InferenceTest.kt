@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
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

    private val context = object : stapel.runtime.PlatformContext {}

    /** A kind that carries its handler, counting how often the platform asks for it. */
    private class CountingKind : PlatformPermissionKind("acme.counted") {
        var created = 0

        override fun handler(context: stapel.runtime.PlatformContext): PermissionHandler {
            created++
            return FixedPermissionHandler(this, PermissionStatus.Granted())
        }
    }

    @Test
    fun aPlatformKindIsAnsweredWithoutAHandlerList() = runTest {
        val platform = platformPermissions(context)
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosPick, null))
        val counted = CountingKind()
        assertEquals(PermissionStatus.Granted(), platform.status(counted, null))
        assertEquals(PermissionRequestResult(PermissionStatus.Granted(), false), platform.request(counted, null))
        assertEquals(1, counted.created, "the kind's handler is created once per platform")
    }

    @Test
    fun anExplicitHandlerOverridesTheKindsOwn() = runTest {
        val counted = CountingKind()
        val override = FixedPermissionHandler(PermissionKind("acme.counted"), PermissionStatus.Restricted)
        val platform = platformPermissions(context, listOf(override, FixedPermissionHandler(PermissionKind.PhotosPick, PermissionStatus.Denied)))
        assertEquals(PermissionStatus.Restricted, platform.status(counted, null), "matched by id")
        assertEquals(PermissionStatus.Denied, platform.status(PermissionKind.PhotosPick, null))
        assertEquals(0, counted.created)
    }

    @Test
    fun aPlainKindWithoutAHandlerHasNoSuchPermission() = runTest {
        val platform = platformPermissions(context)
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), platform.status(PermissionKind("acme.nfc"), null))
        assertEquals(PermissionRequestResult(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), false), platform.request(PermissionKind("acme.nfc"), null))
        val nfc = FixedPermissionHandler(PermissionKind("acme.nfc"), PermissionStatus.Granted())
        assertEquals(PermissionStatus.Granted(), platformPermissions(context, listOf(nfc)).status(PermissionKind("acme.nfc"), null), "an app's own kind")
    }

    @Test
    fun twoHandlersForOneKindAreAWiringError() {
        val nfc = FixedPermissionHandler(PermissionKind("acme.nfc"), PermissionStatus.Granted())
        assertFailsWith<IllegalArgumentException> { platformPermissions(context, listOf(nfc, nfc)) }
    }
}
