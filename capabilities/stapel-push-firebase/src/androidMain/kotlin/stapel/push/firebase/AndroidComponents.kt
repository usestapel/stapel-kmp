package stapel.push.firebase

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Declared in this artifact's manifest: FCM delivers tokens and foreground/data messages here.
 * Internal (a public class in bytecode, as the manifest needs): not API, and its vendor supertype's
 * members are not documented as ours.
 */
internal class StapelFirebaseMessagingService : FirebaseMessagingService() {
    /** Forwards a new registration token to the provider (the token path; see AndroidFirebasePushBridge.token). */
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        FirebasePushRelay.bridge?.onNewToken(token)
    }

    /** Forwards a message to the provider (and shows it when the app is on screen and asks the system banner). */
    override fun onMessageReceived(message: RemoteMessage) {
        FirebasePushRelay.bridge?.onMessageReceived(message)
    }
}
