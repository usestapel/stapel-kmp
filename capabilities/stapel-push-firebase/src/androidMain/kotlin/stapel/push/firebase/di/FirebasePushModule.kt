package stapel.push.firebase.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.permissions.SystemPermissions
import stapel.push.PushProvider
import stapel.push.firebase.androidFirebasePushProvider
import stapel.runtime.StapelLogger

/**
 * Binds the Firebase [PushProvider] over FCM. Needs `runtimeModule()` (platform, dispatchers, logger).
 * Its notification permission is the bound `SystemPermissions` (`permissionsModule()`) when there is one.
 */
public fun firebasePushModule(): Module = module {
    single<PushProvider> {
        val permissions = getOrNull<SystemPermissions>()
        if (permissions != null) {
            androidFirebasePushProvider(get(), get(), permissions, get())
        } else {
            androidFirebasePushProvider(get(), get(), get<StapelLogger>())
        }
    }
}
