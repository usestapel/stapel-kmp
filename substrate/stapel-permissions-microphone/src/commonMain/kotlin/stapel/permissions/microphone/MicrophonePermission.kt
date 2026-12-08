package stapel.permissions.microphone

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object MicrophoneKind : PlatformPermissionKind("microphone") {
    override fun handler(context: PlatformContext): PermissionHandler = microphoneHandler(context, this)
}

/**
 * The microphone. Android `RECORD_AUDIO`; iOS `AVAudioSession` record permission; desktop
 * undetectable (macOS, Windows) or not needed.
 */
public val PermissionKind.Companion.Microphone: PlatformPermissionKind get() = MicrophoneKind

internal expect fun microphoneHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
