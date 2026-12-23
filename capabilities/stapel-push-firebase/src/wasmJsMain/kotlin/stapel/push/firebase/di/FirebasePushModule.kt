package stapel.push.firebase.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.push.PushProvider
import stapel.push.firebase.FirebaseWebConfig
import stapel.push.firebase.FirebaseWebSdk
import stapel.push.firebase.webFirebasePushProvider

/**
 * Binds the browser's Firebase [PushProvider] ([webFirebasePushProvider]): the app's Firebase web
 * [config], the project's public [vapidKey] and where the SDK comes from (bundled with the app by
 * default). A null [config] or [vapidKey] reports unconfigured.
 */
public fun firebasePushModule(config: FirebaseWebConfig?, vapidKey: String?, sdk: FirebaseWebSdk = FirebaseWebSdk.Bundled): Module = module {
    single<PushProvider> { webFirebasePushProvider(config, vapidKey, sdk, get(), get()) }
}
