package shop

import androidx.compose.runtime.Composable
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp

/** The web build: no push yet (no browser target in stapel-push). */
internal actual fun deviceModules(pushProvider: Module?): List<Module> = emptyList()

internal actual fun bindDevice(app: StapelApp) = Unit

@Composable
internal actual fun PushControls(context: BrickContext) = Unit
