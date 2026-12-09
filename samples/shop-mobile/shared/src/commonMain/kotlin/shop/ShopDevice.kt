package shop

import androidx.compose.runtime.Composable
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp

/*
 * What only the device builds have (Android, iOS, desktop; src/deviceMain): voice messages
 * (stapel-audio-platform) and push (stapel-push with the notifications brick). Neither library has a browser
 * target yet, so the web build installs neither and its home screen has no notifications control.
 */

/** The recorder and players (bearer only to [authHosts]) and, with [pushProvider], push and its rationale. */
internal expect fun deviceModules(authHosts: Set<String>, chatBaseUrl: String, pushProvider: Module?): List<Module>

/** Push taps open their deep link; push's opportunistic prompt once per sign-in. */
internal expect fun bindDevice(app: StapelApp)

/** The home screen's notifications line and button, when push is installed. */
@Composable
internal expect fun PushControls(context: BrickContext)
