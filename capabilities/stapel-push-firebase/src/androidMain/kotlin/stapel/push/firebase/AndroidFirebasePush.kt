package stapel.push.firebase

import android.content.Intent
import stapel.push.DevicePlatform
import stapel.permissions.SystemPermissions
import stapel.permissions.platform.PermissionHandlers
import stapel.permissions.platform.platformPermissionStore
import stapel.permissions.platform.platformPermissions
import stapel.push.PushProvider
import stapel.push.withPermissions
import stapel.runtime.NoopLogger
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.StapelLogger
import stapel.runtime.application

/**
 * The Firebase push provider on Android, over FCM, its notification permission asked through
 * `stapel-permissions-platform` (one prompt mechanism for every permission). Without
 * `google-services.json` (the google-services Gradle plugin then generates no default app) it reports
 * unconfigured and answers every call without throwing. Create it once per process, on the main thread.
 */
public fun androidFirebasePushProvider(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    logger: StapelLogger = NoopLogger,
): PushProvider = androidFirebasePushProvider(platform, dispatchers, notificationPermissions(platform, dispatchers), logger)

/**
 * The Firebase push provider on Android whose notification permission is the app's permissions layer
 * ([permissions], `stapel-permissions`): the prompt is the layer's activity, the refusal memory the
 * layer's store. The overload without it builds the notification kinds alone over the same store.
 */
public fun androidFirebasePushProvider(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    permissions: SystemPermissions,
    logger: StapelLogger = NoopLogger,
): PushProvider = firebasePushProvider(
    FirebasePushRelay.bridge ?: AndroidFirebasePushBridge(platform.application),
    DevicePlatform.Android,
    dispatchers,
    logger,
).withPermissions(permissions)

/** The notification kinds over the platform's permissions and store. */
internal fun notificationPermissions(platform: PlatformContext, dispatchers: StapelDispatchers): SystemPermissions = SystemPermissions(
    platformPermissions(platform, listOf(PermissionHandlers.notifications(platform), PermissionHandlers.notificationsProvisional(platform))),
    platformPermissionStore(platform, dispatchers),
)

/**
 * Hands a tapped notification to the provider: call it from the activity's `onNewIntent` (a tap
 * while the app runs). The launch intent is read on its own. Returns whether [intent] was a tap.
 */
public fun handleFirebasePushIntent(intent: Intent?): Boolean = FirebasePushRelay.bridge?.handleIntent(intent) ?: false
