package stapel.permissions.platform.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionPromptStore
import stapel.permissions.Permissions
import stapel.permissions.SystemPermissions
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PermissionHandlers
import stapel.permissions.platform.platformPermissionStore
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.time.Clock

/**
 * Binds the permissions layer: [PermissionPromptStore] (the platform store), [PermissionPlatform]
 * over [handlers] (created at start: on Android it must see the first activity resume), [SystemPermissions]
 * and [Permissions]. Needs `runtimeModule()` (platform context, dispatchers, clock).
 *
 * @param handlers the kinds this app asks for, e.g. `{ listOf(PermissionHandlers.microphone(it), PermissionHandlers.notifications(it)) }`;
 *   the default is every predefined kind (on iOS that links every kind's framework — see MODULE.md).
 */
public fun permissionsModule(
    handlers: (PlatformContext) -> List<PermissionHandler> = { PermissionHandlers.all(it) },
): Module = module {
    single<PermissionPromptStore> { platformPermissionStore(get<PlatformContext>(), get<StapelDispatchers>()) }
    single<PermissionPlatform>(createdAtStart = true) { platformPermissions(get<PlatformContext>(), handlers(get<PlatformContext>())) }
    single<SystemPermissions> { SystemPermissions(get<PermissionPlatform>(), get<PermissionPromptStore>()) }
    single<Permissions> { Permissions(get<SystemPermissions>(), get<Clock>()) }
}
