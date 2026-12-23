package shop

import androidx.compose.runtime.Composable
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp

/*
 * What only the device builds have (Android, iOS, desktop; src/deviceMain): push (stapel-push with the
 * notifications brick). The web build has none: web push needs the app's Firebase web project and VAPID
 * key (webFirebasePushProvider), which this sample does not carry.
 */

/** With [pushProvider], push and its rationale. */
internal expect fun deviceModules(pushProvider: Module?): List<Module>

/** Push taps open their deep link; push's opportunistic prompt once per sign-in. */
internal expect fun bindDevice(app: StapelApp)

/** The home screen's notifications line and button, when push is installed. */
@Composable
internal expect fun PushControls(context: BrickContext)
