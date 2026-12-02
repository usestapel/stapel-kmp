package stapel.permissions.platform

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * The runtime permission prompts of one application: watches its activities (the prompt is started
 * from the one resumed), reads the manifest's declarations and asks through [StapelPermissionActivity],
 * one request at a time. One per application ([forApplication]); create it before the first activity
 * resumes (the Koin factory creates the platform at start).
 */
internal class AndroidPermissionRequests private constructor(val app: Application) {
    @Volatile
    private var resumed: Activity? = null
    private val lock = Mutex()

    init {
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    if (activity !is StapelPermissionActivity) resumed = activity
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

    val sdk: Int get() = Build.VERSION.SDK_INT

    /** The permissions the app's merged manifest declares. */
    fun declared(): Set<String> {
        val info = try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            return emptySet()
        }
        return info.requestedPermissions?.toSet().orEmpty()
    }

    fun granted(permission: String): Boolean = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Whether the system would show its prompt again for any of [permissions]; null with no activity on screen. */
    fun rationale(permissions: List<String>): Boolean? {
        val host = resumed ?: return null
        return permissions.any { host.shouldShowRequestPermissionRationale(it) }
    }

    /**
     * Shows the system prompt for [permissions] over the resumed activity and answers, per permission,
     * whether the system would ask again (`shouldShowRequestPermissionRationale` right after the answer).
     * Null when no activity is on screen: nothing was shown.
     */
    suspend fun request(permissions: List<String>): Map<String, Boolean>? = lock.withLock {
        val host = resumed ?: return null
        val answer = CompletableDeferred<Map<String, Boolean>>()
        relay = { answer.complete(it) }
        try {
            host.startActivity(Intent(host, StapelPermissionActivity::class.java).putExtra(EXTRA_PERMISSIONS, permissions.toTypedArray()))
            answer.await()
        } finally {
            relay = null
        }
    }

    companion object {
        internal const val EXTRA_PERMISSIONS = "stapel.permissions.requested"

        /** The prompt activity's answer. */
        @Volatile
        internal var relay: ((Map<String, Boolean>) -> Unit)? = null

        private var instance: AndroidPermissionRequests? = null

        @Synchronized
        fun forApplication(app: Application): AndroidPermissionRequests =
            instance?.takeIf { it.app === app } ?: AndroidPermissionRequests(app).also { instance = it }
    }
}

/**
 * A transparent activity that shows the system's runtime permission prompt and finishes. Started only by
 * a request of the permissions layer (a deliberate act), never at launch. Declared in this artifact's
 * manifest; the permissions it asks for are the app's to declare.
 */
internal class StapelPermissionActivity : Activity() {
    private var answered = false

    /** Asks once; the answer comes to [onRequestPermissionsResult]. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val asked = intent.getStringArrayExtra(AndroidPermissionRequests.EXTRA_PERMISSIONS).orEmpty()
        if (asked.isEmpty()) {
            reply(emptyMap())
        } else {
            requestPermissions(asked, REQUEST)
        }
    }

    /** Reports, per permission, whether the system would ask again, and closes. */
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        reply(permissions.associateWith { shouldShowRequestPermissionRationale(it) })
    }

    /** Closed without an answer (the system killed the prompt): the request ends as "no rationale". */
    override fun onDestroy() {
        if (isFinishing && !answered) {
            answered = true
            AndroidPermissionRequests.relay?.invoke(emptyMap())
        }
        super.onDestroy()
    }

    private fun reply(answer: Map<String, Boolean>) {
        answered = true
        AndroidPermissionRequests.relay?.invoke(answer)
        finish()
    }

    private companion object {
        const val REQUEST = 0x5350
    }
}
