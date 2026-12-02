package stapel.permissions.platform

import kotlinx.coroutines.test.runTest
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * On the iOS simulator, in the bare test executable. Its bundle has no usage strings and no bundle
 * id — exactly the situation in which iOS would terminate an app that asks — so every kind that needs
 * a usage string must answer the named [PermissionStatus.Misconfigured] for both status and request,
 * never prompt and never crash. A system prompt cannot be answered in a unit test; status reads of
 * kinds whose keys are present are real only in an app (the reference app's smoke), not here.
 */
class IosPermissionsTest {
    private val context = object : PlatformContext {}
    private val platform = platformPermissions(context, PermissionHandlers.all(context))

    private val expected: Map<PermissionKind, List<String>> = mapOf(
        PermissionKind.Notifications to listOf("CFBundleIdentifier"),
        PermissionKind.NotificationsProvisional to listOf("CFBundleIdentifier"),
        PermissionKind.Microphone to listOf("NSMicrophoneUsageDescription"),
        PermissionKind.Camera to listOf("NSCameraUsageDescription"),
        PermissionKind.PhotosRead to listOf("NSPhotoLibraryUsageDescription"),
        PermissionKind.PhotosAdd to listOf("NSPhotoLibraryAddUsageDescription"),
        PermissionKind.LocationWhenInUse to listOf("NSLocationWhenInUseUsageDescription"),
        PermissionKind.LocationAlways to listOf("NSLocationWhenInUseUsageDescription", "NSLocationAlwaysAndWhenInUseUsageDescription"),
        PermissionKind.Contacts to listOf("NSContactsUsageDescription"),
        PermissionKind.Bluetooth to listOf("NSBluetoothAlwaysUsageDescription"),
        PermissionKind.Motion to listOf("NSMotionUsageDescription"),
        PermissionKind.Tracking to listOf("NSUserTrackingUsageDescription"),
    )

    @Test
    fun aMissingUsageStringIsANamedResultNotACrash() = runTest {
        for ((kind, keys) in expected) {
            assertEquals(PermissionStatus.Misconfigured(keys), platform.status(kind, null), "status of $kind")
            val result = platform.request(kind, null)
            assertEquals(PermissionStatus.Misconfigured(keys), result.status, "request of $kind")
            assertFalse(result.prompted, "$kind was not asked")
        }
        val calendar = platform.status(PermissionKind.Calendar, null)
        assertTrue(
            calendar == PermissionStatus.Misconfigured(listOf("NSCalendarsFullAccessUsageDescription")) ||
                calendar == PermissionStatus.Misconfigured(listOf("NSCalendarsUsageDescription")),
            "calendar names the key of this iOS version: $calendar",
        )
    }

    @Test
    fun thePickerNeedsNothing() = runTest {
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosPick, null))
    }

    @Test
    fun settingsDoNotOpenOutsideAnApp() = runTest {
        assertFalse(platform.openSettings(PermissionKind.Camera))
    }

    @Test
    fun theStoreKeepsTheStateInUserDefaults() = runTest {
        val store = platformPermissionStore(context, defaultDispatchers())
        val state = PermissionPromptState().withAnswer(PermissionKind.Camera, SystemAnswer.Final)
        store.save(state)
        assertEquals(state, platformPermissionStore(context, defaultDispatchers()).load())
        store.save(PermissionPromptState())
    }
}
