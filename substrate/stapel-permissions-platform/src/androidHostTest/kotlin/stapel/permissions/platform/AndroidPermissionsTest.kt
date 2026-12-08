@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import stapel.permissions.GrantLimit
import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.SystemPermissions
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Android half on the JVM under Robolectric. What the shadows prove: which permissions are asked
 * through which activity, how the manifest's declarations are read, how a grant and
 * `shouldShowRequestPermissionRationale` (set on the shadow) become a status, which settings intent is
 * started. What they cannot prove: the system dialog itself, what a real device's package manager
 * answers for rationale after a real refusal, the Android 11+ "allow all the time" settings hand-off —
 * device behaviour, not run here (no emulator image).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPermissionsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val context = PlatformContext(app)

    private fun declare(vararg permissions: String) {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).requestedPermissions = arrayOf(*permissions)
    }

    /** Prompt activities started since the last call (the started-activity record is shared by the whole test app). */
    private fun promptsStarted(host: Activity): Int =
        generateSequence { shadowOf(host).nextStartedActivity }.count { it.component?.className == StapelPermissionActivity::class.java.name }

    private fun system(vararg handlers: PermissionHandler) =
        InMemoryPermissionPromptStore().let { store -> store to SystemPermissions(platformPermissions(context, handlers.toList()), store) }

    @Test
    fun aKindTheManifestDoesNotDeclareIsMisconfiguredAndNeverPrompts() = runBlocking(Dispatchers.Unconfined) {
        declare()
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.camera(context, PermissionKind.Camera)))
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(PermissionStatus.Misconfigured(listOf(Manifest.permission.CAMERA)), platform.status(PermissionKind.Camera, null))
        val result = platform.request(PermissionKind.Camera, null)
        assertEquals(PermissionStatus.Misconfigured(listOf(Manifest.permission.CAMERA)), result.status)
        assertFalse(result.prompted)
        assertNull(shadowOf(host).nextStartedActivity, "nothing was started")
    }

    @Test
    fun theAskedOnceInferenceThroughTheRealPromptActivity() = runBlocking(Dispatchers.Unconfined) {
        declare(Manifest.permission.CAMERA)
        val (store, system) = system(AndroidPermissionHandlers.camera(context, PermissionKind.Camera))
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        assertEquals(PermissionStatus.CanAsk, system.status(PermissionKind.Camera), "never asked")
        assertEquals(PermissionStatus.CanAsk, system.request(PermissionKind.Camera), "no activity on screen: no prompt")
        assertNull(store.state.answers["camera"], "nothing was asked, nothing recorded")

        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        // First refusal: the system sets the rationale flag.
        val first = async(start = CoroutineStart.UNDISPATCHED) { system.request(PermissionKind.Camera) }
        val started = assertNotNull(shadowOf(host).nextStartedActivity)
        assertEquals(StapelPermissionActivity::class.java.name, started.component?.className)
        val prompt = Robolectric.buildActivity(StapelPermissionActivity::class.java, started).create().get()
        val asked = shadowOf(prompt).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.CAMERA), asked.requestedPermissions.toList())
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, true)
        prompt.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(-1))
        assertEquals(PermissionStatus.CanAsk, first.await())
        assertTrue(prompt.isFinishing)
        assertEquals(SystemAnswer.MayAskAgain, store.state.answers["camera"])

        // Second refusal: no rationale any more — final.
        val second = async(start = CoroutineStart.UNDISPATCHED) { system.request(PermissionKind.Camera) }
        val again = Robolectric.buildActivity(StapelPermissionActivity::class.java, assertNotNull(shadowOf(host).nextStartedActivity)).create().get()
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, false)
        again.onRequestPermissionsResult(0x5350, arrayOf(Manifest.permission.CAMERA), intArrayOf(-1))
        assertEquals(PermissionStatus.Denied, second.await())
        assertEquals(SystemAnswer.Final, store.state.answers["camera"])
        assertEquals(PermissionStatus.Denied, system.status(PermissionKind.Camera), "only the settings help now")
        promptsStarted(host)
        assertEquals(PermissionStatus.Denied, system.request(PermissionKind.Camera), "and no prompt is started")
        assertEquals(0, promptsStarted(host))

        // Granted in the settings: the refusal is forgotten (a later revoke may be asked again).
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertEquals(PermissionStatus.Granted(), system.status(PermissionKind.Camera))
        assertNull(store.state.answers["camera"])
    }

    @Test
    fun aGrantInThePromptIsGranted() = runBlocking(Dispatchers.Unconfined) {
        declare(Manifest.permission.RECORD_AUDIO)
        val (_, system) = system(AndroidPermissionHandlers.microphone(context, PermissionKind.Microphone))
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { system.request(PermissionKind.Microphone) }
        val prompt = Robolectric.buildActivity(StapelPermissionActivity::class.java, assertNotNull(shadowOf(host).nextStartedActivity)).create().get()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        prompt.onRequestPermissionsResult(0x5350, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(0))
        assertEquals(PermissionStatus.Granted(), answer.await())
    }

    @Test
    fun locationAsksTheDeclaredHalvesAndCoarseIsApproximate() = runBlocking(Dispatchers.Unconfined) {
        declare(Manifest.permission.ACCESS_COARSE_LOCATION)
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.locationWhenInUse(context, PermissionKind.LocationWhenInUse)))
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { platform.request(PermissionKind.LocationWhenInUse, null) }
        val prompt = Robolectric.buildActivity(StapelPermissionActivity::class.java, assertNotNull(shadowOf(host).nextStartedActivity)).create().get()
        assertEquals(listOf(Manifest.permission.ACCESS_COARSE_LOCATION), shadowOf(prompt).lastRequestedPermission.requestedPermissions.toList(), "only what the app declared")
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        prompt.onRequestPermissionsResult(0x5350, arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), intArrayOf(0))
        assertEquals(PermissionStatus.Granted(setOf(GrantLimit.Approximate)), pending.await().status)
    }

    @Test
    fun aPartialMediaSelectionIsALimitedGrant() = runBlocking(Dispatchers.Unconfined) {
        declare("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.photosRead(context, PermissionKind.PhotosRead)))
        shadowOf(app).grantPermissions("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        assertEquals(PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection)), platform.status(PermissionKind.PhotosRead, null))
        shadowOf(app).grantPermissions("android.permission.READ_MEDIA_IMAGES")
        assertEquals(PermissionStatus.Granted(), platform.status(PermissionKind.PhotosRead, null))
    }

    @Test
    fun kindsThatNeedNoPermissionOnThisApiLevel() = runBlocking(Dispatchers.Unconfined) {
        declare()
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.photosAdd(context, PermissionKind.PhotosAdd), FixedPermissionHandler(PermissionKind.PhotosPick, PermissionStatus.Unsupported(UnsupportedReason.NotNeeded)), AndroidPermissionHandlers.tracking(PermissionKind.Tracking)))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosAdd, null))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded), platform.status(PermissionKind.PhotosPick, null))
        assertEquals(PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission), platform.status(PermissionKind.Tracking, null))
    }

    @Test
    fun notificationsGrantedButSwitchedOffReadDenied() = runBlocking(Dispatchers.Unconfined) {
        declare("android.permission.POST_NOTIFICATIONS")
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.notifications(context, PermissionKind.Notifications)))
        assertEquals(PermissionStatus.CanAsk, platform.status(PermissionKind.Notifications, null))
        shadowOf(app).grantPermissions("android.permission.POST_NOTIFICATIONS")
        assertEquals(PermissionStatus.Granted(), platform.status(PermissionKind.Notifications, null))
        shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationsEnabled(false)
        assertEquals(PermissionStatus.Denied, platform.status(PermissionKind.Notifications, null))
    }

    @Test
    @Config(sdk = [32])
    fun beforeAndroid13NotificationsAreTheSwitchAloneAndNeverPrompt() = runBlocking(Dispatchers.Unconfined) {
        declare()
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.notifications(context, PermissionKind.Notifications)))
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(PermissionStatus.Granted(), platform.request(PermissionKind.Notifications, null).status)
        assertEquals(0, promptsStarted(host))
        shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationsEnabled(false)
        assertEquals(PermissionStatus.Denied, platform.status(PermissionKind.Notifications, null), "switched off: only the settings help")
    }

    @Test
    fun bluetoothOnAndroid12AsksWhatTheAppDeclared() = runBlocking(Dispatchers.Unconfined) {
        declare("android.permission.BLUETOOTH_CONNECT")
        val platform = platformPermissions(context, listOf(AndroidPermissionHandlers.bluetooth(context, PermissionKind.Bluetooth)))
        assertEquals(PermissionStatus.CanAsk, platform.status(PermissionKind.Bluetooth, null))
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT")
        assertEquals(PermissionStatus.Granted(), platform.status(PermissionKind.Bluetooth, null), "every declared one granted")
    }

    @Test
    fun openSettingsStartsTheAppsPage() = runBlocking(Dispatchers.Unconfined) {
        val platform = platformPermissions(context, emptyList())
        assertTrue(platform.openSettings(PermissionKind.Camera))
        val details = assertNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, details.action)
        assertEquals("package:${app.packageName}", details.data.toString())
        assertTrue(platform.openSettings(PermissionKind.Notifications))
        val notifications = assertNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notifications.action)
        assertEquals(app.packageName, notifications.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }
}
