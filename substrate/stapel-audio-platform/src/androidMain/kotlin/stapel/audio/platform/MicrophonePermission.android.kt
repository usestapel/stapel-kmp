package stapel.audio.platform

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import stapel.audio.MicPermission
import stapel.audio.engine.MicrophoneAccess

/**
 * The `RECORD_AUDIO` runtime permission as data. Android only tells "don't ask again" apart from "ask
 * again" through `shouldShowRequestPermissionRationale` right after a refusal, so the last answer is kept
 * in private preferences: never asked → [MicPermission.CanAsk]; refused with a rationale →
 * [MicPermission.CanAsk]; refused without one → [MicPermission.DeniedPermanently]; granted then revoked
 * in the settings → [MicPermission.CanAsk] (the system lets the app ask again).
 *
 * [request] shows the system prompt through a transparent activity in this artifact's manifest,
 * started from the activity on screen; with no activity resumed it answers [status] without a prompt.
 */
internal class AndroidMicrophoneAccess private constructor(private val app: Application) : MicrophoneAccess {
    private val prefs: SharedPreferences = app.getSharedPreferences(PREFS, Application.MODE_PRIVATE)
    @Volatile
    private var resumed: Activity? = null
    private var waiting: CompletableDeferred<Boolean>? = null

    init {
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    if (activity !is StapelMicPermissionActivity) resumed = activity
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumed === activity) resumed = null
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    private fun granted(): Boolean = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override suspend fun status(): MicPermission {
        if (granted()) {
            prefs.edit().putString(LAST, GRANTED).apply()
            return MicPermission.Granted
        }
        return when (prefs.getString(LAST, null)) {
            null, GRANTED, CAN_ASK -> MicPermission.CanAsk
            else -> MicPermission.DeniedPermanently
        }
    }

    override suspend fun request(): MicPermission {
        if (granted()) return status()
        val host = resumed ?: return status()
        val answer = waiting ?: CompletableDeferred<Boolean>().also { deferred ->
            waiting = deferred
            relay = { rationale ->
                waiting = null
                relay = null
                deferred.complete(rationale)
            }
            host.startActivity(Intent(host, StapelMicPermissionActivity::class.java))
        }
        val rationale = answer.await()
        val last = when {
            granted() -> GRANTED
            rationale -> CAN_ASK
            else -> DENIED
        }
        prefs.edit().putString(LAST, last).apply()
        return status()
    }

    internal companion object {
        private const val PREFS = "stapel.audio.permission"
        private const val LAST = "record_audio.last"
        private const val GRANTED = "granted"
        private const val CAN_ASK = "can_ask"
        private const val DENIED = "denied"

        /** The prompt activity's answer: whether a rationale should be shown (= the app may ask again). */
        @Volatile
        internal var relay: ((rationale: Boolean) -> Unit)? = null

        private var instance: AndroidMicrophoneAccess? = null

        /** One per application: it watches the application's activities. */
        @Synchronized
        fun forApplication(app: Application): AndroidMicrophoneAccess =
            instance?.takeIf { it.app === app } ?: AndroidMicrophoneAccess(app).also { instance = it }
    }
}

/**
 * A transparent activity that shows the `RECORD_AUDIO` prompt and finishes. Started only by
 * `AudioRecorder.requestPermission()` (a deliberate act from the app's UI).
 */
internal class StapelMicPermissionActivity : Activity() {
    /** Asks once; the answer comes to [onRequestPermissionsResult]. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST)
    }

    /** Reports whether the app may ask again, and closes. */
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        AndroidMicrophoneAccess.relay?.invoke(shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
        finish()
    }

    private companion object {
        const val REQUEST = 0x5341
    }
}
