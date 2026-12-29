package stapel.audio.platform

import stapel.audio.MicPermission
import stapel.audio.engine.MicrophoneAccess
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemPermissions
import stapel.permissions.microphone.Microphone
import stapel.permissions.platform.platformPermissionStore
import stapel.permissions.platform.platformPermissions
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * The recorder's microphone permission answered by the permissions layer ([SystemPermissions], kind
 * `PermissionKind.Microphone`): one prompt mechanism for the whole app, and the layer's memory of past
 * refusals tells Android's "never asked" from "refused for good".
 */
public class PermissionsMicrophoneAccess(private val system: SystemPermissions) : MicrophoneAccess {
    /** The layer's microphone status, without prompting. */
    override suspend fun status(): MicPermission = system.status(PermissionKind.Microphone).toMic()

    /** The bare system prompt through the layer (no own prompt: features ask through `Permissions.request`). */
    override suspend fun request(): MicPermission = system.request(PermissionKind.Microphone).toMic()
}

/**
 * The layer's status as the recorder's: anything that allows use is granted (the desktop's
 * undetectable OS gate included); a refusal the system will not ask again after, or a restriction, is
 * permanent; a kind the app is not set up for (iOS without `NSMicrophoneUsageDescription`) is
 * unsupported — the voice button should not be offered. A status the system did not give reads "can ask": the
 * recorder's request, made on the person's tap, is what settles it (a microphone already allowed or refused
 * answers it without a prompt), and it is no refusal.
 */
internal fun PermissionStatus.toMic(): MicPermission = when (this) {
    is PermissionStatus.Granted, is PermissionStatus.Unsupported -> MicPermission.Granted
    PermissionStatus.CanAsk, PermissionStatus.Unknown -> MicPermission.CanAsk
    PermissionStatus.Denied, PermissionStatus.Restricted -> MicPermission.DeniedPermanently
    is PermissionStatus.Misconfigured -> MicPermission.Unsupported
}

/** The platform's permissions (the microphone answers through its own artifact) and its store: what [PlatformAudio] uses when not given a layer. */
internal fun microphonePermissions(platform: PlatformContext, dispatchers: StapelDispatchers): SystemPermissions =
    SystemPermissions(platformPermissions(platform), platformPermissionStore(platform, dispatchers))
