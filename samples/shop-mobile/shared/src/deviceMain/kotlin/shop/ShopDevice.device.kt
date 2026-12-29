package shop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp
import stapel.auth.StapelAuth
import stapel.auth.session.AuthState
import stapel.di.StapelQualifiers
import stapel.notifications.push.di.notificationsPushModule
import stapel.notifications.push.notificationsPushRouting
import stapel.permissions.Permissions
import stapel.permissions.granted
import stapel.push.ProviderAvailability
import stapel.push.PushController
import stapel.push.PushOptions
import stapel.push.PushPermission
import stapel.push.PushRationale
import stapel.push.di.pushModule
import stapel.push.permissionsPushRationale
import stapel.runtime.StapelLogger
import stapel.runtime.info
import stapel.ui.StapelButton
import stapel.ui.StapelText
import stapel.ui.stapelString

// Compiled into androidMain, iosMain and jvmMain (shared/build.gradle.kts): the device builds' half of ShopDevice.kt.

internal actual fun deviceModules(pushProvider: Module?): List<Module> =
    if (pushProvider == null) {
        emptyList()
    } else {
        listOf(pushModule(PushOptions(routing = notificationsPushRouting())), notificationsPushModule(), pushProvider, shopPushRationaleModule())
    }

/** Push's rationale = the layer's prompt for [ShopPushOnTap] (bound only when push is installed). */
internal fun shopPushRationaleModule(): Module = module {
    single<PushRationale> { permissionsPushRationale(get<Permissions>(), ShopPushOnTap) }
}

internal actual fun bindDevice(app: StapelApp) {
    val push = app.koin.getOrNull<PushController>() ?: return
    push.attach { app.openUrl(it) }
    val permissions = app.koin.getOrNull<Permissions>() ?: return
    val auth = app.koin.getOrNull<StapelAuth>() ?: return
    val scope = app.koin.get<CoroutineScope>(StapelQualifiers.AppScope)
    val logger = app.koin.get<StapelLogger>()
    scope.launch {
        auth.session.state.map { it is AuthState.SignedIn }.distinctUntilChanged().collectLatest { signedIn ->
            if (!signedIn) return@collectLatest
            // Nothing is asked until the system has said where the permission stands (a silent one may answer late).
            val state = push.state.first { it.permissionKnown }
            if (state.availability != ProviderAvailability.Ready || state.enabled || state.permission != PushPermission.NotDetermined) return@collectLatest
            val outcome = permissions.nudge(ShopPushAfterSignIn)
            logger.info("shop.permissions") { "shop.permissions nudge ${ShopPushAfterSignIn.id} $outcome" }
            if (outcome.granted) push.enable()
        }
    }
}

@Composable
internal actual fun PushControls(context: BrickContext) {
    // Push is switched on by a deliberate act, never at launch (the button is its own rationale).
    val push = context.koin.getOrNull<PushController>() ?: return
    val scope = rememberCoroutineScope()
    val state by push.state.collectAsState()
    StapelText(
        stapelString(ShopText.PushState, "permission" to state.permission, "registration" to state.registration),
        Modifier.testTag("shop.home.push.state"),
    )
    // The button's own scenario (essential): the layer's ask step, the system's prompt, or its refusal step.
    if (!state.enabled) {
        StapelButton(
            stapelString(ShopText.PushEnable), { scope.launch { push.enable() } }, testTag = "shop.home.push",
            event = ShopEvents.PushRequested,
        )
    }
}
