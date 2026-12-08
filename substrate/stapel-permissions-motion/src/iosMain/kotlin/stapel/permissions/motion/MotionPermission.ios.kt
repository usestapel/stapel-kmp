@file:OptIn(InternalStapelApi::class)

package stapel.permissions.motion

import platform.CoreMotion.CMAuthorizationStatusAuthorized
import platform.CoreMotion.CMAuthorizationStatusDenied
import platform.CoreMotion.CMAuthorizationStatusRestricted
import platform.CoreMotion.CMMotionActivityManager
import platform.Foundation.NSDate
import platform.Foundation.NSOperationQueue
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.UnsupportedReason
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// CoreMotion: CMMotionActivityManager (iOS 7, authorizationStatus iOS 11).
internal actual fun motionHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
    usageKeys = { listOf("NSMotionUsageDescription") },
    read = { _ ->
        if (!CMMotionActivityManager.isActivityAvailable()) {
            PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)
        } else {
            when (CMMotionActivityManager.authorizationStatus()) {
                CMAuthorizationStatusAuthorized -> PermissionStatus.Granted()
                CMAuthorizationStatusDenied -> PermissionStatus.Denied
                CMAuthorizationStatusRestricted -> PermissionStatus.Restricted
                else -> PermissionStatus.CanAsk
            }
        }
    },
    // A query is what shows the prompt; its handler follows the answer.
    ask = {
        val manager = CMMotionActivityManager()
        val now = NSDate()
        awaitSystemCallback { done -> manager.queryActivityStartingFromDate(now, now, NSOperationQueue.mainQueue) { _, _ -> done() } }
    },
)
