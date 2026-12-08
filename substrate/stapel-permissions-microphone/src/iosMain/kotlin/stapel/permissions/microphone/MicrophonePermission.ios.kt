@file:OptIn(InternalStapelApi::class)

package stapel.permissions.microphone

import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// AVAudioSession's record permission: iOS 8 API, deprecated from 17 in favour of AVAudioApplication, a
// class iOS 15 and 16 do not have (Kotlin/Native imports a class as a strong symbol: it would stop the
// app loading there).
@Suppress("DEPRECATION")
internal actual fun microphoneHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
    usageKeys = { listOf("NSMicrophoneUsageDescription") },
    read = { _ ->
        when (AVAudioSession.sharedInstance().recordPermission) {
            AVAudioSessionRecordPermissionGranted -> PermissionStatus.Granted()
            AVAudioSessionRecordPermissionDenied -> PermissionStatus.Denied
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitSystemCallback { done -> AVAudioSession.sharedInstance().requestRecordPermission { _ -> done() } } },
)
