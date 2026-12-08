@file:OptIn(InternalStapelApi::class)

package stapel.permissions.tracking

import platform.AppTrackingTransparency.ATTrackingManager
import platform.AppTrackingTransparency.ATTrackingManagerAuthorizationStatusAuthorized
import platform.AppTrackingTransparency.ATTrackingManagerAuthorizationStatusDenied
import platform.AppTrackingTransparency.ATTrackingManagerAuthorizationStatusRestricted
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// AppTrackingTransparency: ATTrackingManager (iOS 14).
internal actual fun trackingHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
    usageKeys = { listOf("NSUserTrackingUsageDescription") },
    read = { _ ->
        when (ATTrackingManager.trackingAuthorizationStatus) {
            ATTrackingManagerAuthorizationStatusAuthorized -> PermissionStatus.Granted()
            ATTrackingManagerAuthorizationStatusDenied -> PermissionStatus.Denied
            ATTrackingManagerAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitSystemCallback { done -> ATTrackingManager.requestTrackingAuthorizationWithCompletionHandler { _ -> done() } } },
)
