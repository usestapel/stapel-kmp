package stapel.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds

/**
 * Where [SessionDependencies.signOutMarks] lives on this platform, apart from the token vault and never in a device backup:
 * Android and iOS the device-only directory `stapel-session`, desktop a file in the vault's directory, a browser
 * `localStorage` (the mark is no secret). `sessionModule()` uses it.
 */
public expect fun platformSignOutMarks(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    namespace: String = "stapel.session",
): DeviceOnlyStore

/** What a mark names: salted fingerprints, one per line. */
internal class SignOutMark(val lines: List<String>) {
    val isEmpty: Boolean get() = lines.isEmpty()

    operator fun contains(credential: String): Boolean = lines.any { it.isFingerprintOf(credential) }
}

/**
 * The credentials that were signed out of here and may still be on the device (rule 18). A mark names a credential, not "the
 * session": whatever a later sign-in stores is not named by it, also when nobody got to remove the mark.
 *
 * It holds 64 bits per credential under a random salt: nothing of a token can be read from it, and only a short account id
 * (cookie sessions) could be guessed. No call throws or takes longer than [PATIENCE].
 *
 * @param shared other tabs write the same store: then nothing is remembered about it here.
 */
internal class SignOutMarks(
    private val store: DeviceOnlyStore?,
    private val key: String,
    private val shared: Boolean,
    private val ids: IdGenerator,
    private val failed: (Throwable) -> Unit,
) {
    /** False once the store is known to hold no mark: an ordinary sign-in then touches no storage for it. */
    @Volatile
    private var mayExist = store != null

    /** Whether there is a store for them at all. */
    val exist: Boolean get() = store != null

    /** The mark; empty when there is none, null when that cannot be said. */
    suspend fun read(): SignOutMark? {
        val from = store ?: return SignOutMark(emptyList())
        var text: String? = null
        if (!attempt { text = from.read(key) }) return null
        val lines = text?.lines()?.filter { it.isNotBlank() }.orEmpty()
        if (lines.isEmpty()) {
            mayExist = false
            return SignOutMark(emptyList())
        }
        return if (lines.first() == VERSION) SignOutMark(lines.drop(1)) else null
    }

    /** Whether all of [credentials] are named by the stored mark from now on; what it named before stays. */
    suspend fun add(credentials: List<String>): Boolean {
        val to = store ?: return false
        val before = read() ?: SignOutMark(emptyList())
        val missing = credentials.filter { it !in before }
        if (missing.isEmpty()) return true
        mayExist = true
        val lines = (before.lines + missing.map { fingerprint(ids.salt(), it) }).takeLast(MOST)
        return attempt { to.write(key, (listOf(VERSION) + lines).joinToString("\n")) }
    }

    /** Takes the mark away. One that stays names nothing that is stored now. */
    suspend fun remove() {
        val from = store ?: return
        if (!mayExist && !shared) return
        if (attempt { from.write(key, null) }) mayExist = false
    }

    /** Before [credential] is stored by a sign-in: it is a session again. */
    suspend fun forget(credential: String) {
        if (store != null && mayExist && read()?.contains(credential) == true) remove()
    }

    private suspend fun attempt(call: suspend () -> Unit): Boolean = try {
        withTimeout(PATIENCE) { call() }
        true
    } catch (e: Throwable) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        // What JavaScript throws is no Exception.
        if (e !is Exception && !inBrowser) throw e
        failed(e)
        false
    }

    private companion object {
        const val VERSION = "1"

        /** More than stay behind in any real case; a mark that cannot be removed does not grow for ever. */
        const val MOST = 16
        val PATIENCE = 3.seconds
    }
}

/** `<salt>:<64-bit FNV-1a of salt and [credential]>`. */
internal fun fingerprint(salt: String, credential: String): String {
    var hash = 0xcbf29ce484222325uL
    for (byte in "$salt:$credential".encodeToByteArray()) {
        hash = (hash xor byte.toUByte().toULong()) * 0x100000001b3uL
    }
    return "$salt:${hash.toString(16)}"
}

internal fun String.isFingerprintOf(credential: String): Boolean = this == fingerprint(substringBefore(':'), credential)
