@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * On the iOS simulator, in the bare test executable (no usage strings, no bundle id): the shared
 * machinery, the picker, the settings and the store. Each kind's own answer (the named
 * [PermissionStatus.Misconfigured]) is tested in its artifact. A system prompt cannot be answered in a
 * unit test; status reads of kinds whose keys are present are real only in an app (the reference app's
 * smoke), not here.
 */
class IosPermissionsTest {
    private val context = object : PlatformContext {}
    private val platform = platformPermissions(context)

    @Test
    fun theSharedMachineryNamesMissingKeys() {
        assertEquals(listOf("NSCameraUsageDescription"), missingUsageKeys(listOf("NSCameraUsageDescription")))
        assertFalse(isInAppBundle(), "the test executable has no bundle id")
    }

    @Test
    fun thePickerNeedsNothing() = runTest {
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosPick, null))
    }

    @Test
    fun settingsDoNotOpenOutsideAnApp() = runTest {
        assertFalse(platform.openSettings(PermissionKind("camera")))
    }

    @Test
    fun theStoreKeepsTheStateInUserDefaults() = runTest {
        val store = platformPermissionStore(context, defaultDispatchers())
        val state = PermissionPromptState().withAnswer(PermissionKind("camera"), SystemAnswer.Final)
        store.save(state)
        assertEquals(state, platformPermissionStore(context, defaultDispatchers()).load())
        store.save(PermissionPromptState())
    }
}
