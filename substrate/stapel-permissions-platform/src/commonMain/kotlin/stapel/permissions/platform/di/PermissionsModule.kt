package stapel.permissions.platform.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionPromptStore
import stapel.permissions.Permissions
import stapel.permissions.SystemPermissions
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.platformPermissionStore
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.time.Clock
import kotlin.time.Duration

/**
 * Binds the permissions layer: [PermissionPromptStore] (the platform store), [PermissionPlatform]
 * (created at start: on Android it must see the first activity resume), [SystemPermissions] and
 * [Permissions]. Needs `runtimeModule()` (platform context, dispatchers, clock).
 *
 * The predefined kinds need no list: each answers through the artifact that declares it (an app that
 * names `PermissionKind.Microphone` depends on `stapel-permissions-microphone`).
 *
 * @param handlers the app's own kinds and overrides of a predefined kind's handler, e.g.
 *   `{ listOf(NfcHandler(it)) }`; none by default.
 */
public fun permissionsModule(handlers: (PlatformContext) -> List<PermissionHandler> = { emptyList() }): Module =
    permissionsModule(SystemPermissions.DEFAULT_STATUS_TIMEOUT, handlers)

/**
 * [permissionsModule] with a status limit of the app's own.
 *
 * @param statusTimeout how long a status query waits for the system ([SystemPermissions.statusTimeout]).
 * @param handlers the app's own kinds and overrides, as above.
 */
public fun permissionsModule(
    statusTimeout: Duration,
    handlers: (PlatformContext) -> List<PermissionHandler> = { emptyList() },
): Module = module {
    single<PermissionPromptStore> { platformPermissionStore(get<PlatformContext>(), get<StapelDispatchers>()) }
    single<PermissionPlatform>(createdAtStart = true) { platformPermissions(get<PlatformContext>(), handlers(get<PlatformContext>())) }
    single<SystemPermissions> { SystemPermissions(get<PermissionPlatform>(), get<PermissionPromptStore>(), statusTimeout) }
    single<Permissions> { Permissions(get<SystemPermissions>(), get<Clock>()) }
}
