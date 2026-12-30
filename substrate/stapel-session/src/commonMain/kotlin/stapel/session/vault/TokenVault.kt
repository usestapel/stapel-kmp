package stapel.session.vault

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import stapel.session.SessionKind
import stapel.session.TokenPair
import kotlin.time.Instant

/** The persisted session record: written as one unit. */
public class StoredSession(
    /** The token pair. */
    public val tokens: TokenPair,
    /** Principal kind. */
    public val kind: SessionKind,
    /**
     * Set just before a refresh call and cleared when its outcome is persisted. Found on start, it
     * means a process died mid-rotation (see `SessionConfig.rotationHandoffWindow`).
     */
    public val rotationStartedAt: Instant? = null,
) {
    /** Kind and marker only: tokens are never printed. */
    override fun toString(): String = "StoredSession($kind, rotating=${rotationStartedAt != null})"
}

/**
 * Secure storage of one [StoredSession]. Implementations do blocking work on their own I/O
 * dispatcher (main-safe) and never fall back to plaintext.
 */
public interface TokenVault {
    /** Reads the record. */
    public suspend fun read(): VaultRead

    /** Replaces the record atomically. Throws when the record could not be written. */
    public suspend fun write(session: StoredSession)

    /**
     * Deletes the record; absent is fine. Throws when the record may still be there: returning means it is gone, and the
     * sign-out is reported as complete. After a failure the person is signed out all the same, the record is marked as signed out
     * of where the session has a mark store, and the next start clears again (rule 18 of `SessionManager`).
     */
    public suspend fun clear()
}

/** Result of [TokenVault.read]. */
public sealed interface VaultRead {
    /** Nothing stored. */
    public data object Empty : VaultRead

    /** A record. */
    public class Present(
        /** The record. */
        public val session: StoredSession,
    ) : VaultRead

    /** Something is stored and cannot be read. */
    public class Unreadable(
        /** Diagnostic text (never contains token material). */
        public val reason: String,
        /**
         * True only when it can never be read again: its key is gone, or it is not a record, while the store itself answers. The
         * session then deletes it. False, also when that cannot be told: a later read may succeed (a device that is locked, a
         * store that is not available), and the record is kept. A [TokenVault.read] that throws counts as false.
         */
        public val lost: Boolean = false,
    ) : VaultRead
}

/** Platform vault options. */
public data class TokenVaultConfig(
    /** Name of the record (file name, Keychain service suffix, Keystore alias). */
    val namespace: String = "stapel.session",
    /** iOS only: Keychain access group for sharing with app extensions. */
    val iosAccessGroup: String? = null,
)

/** A vault in memory: for tests, and the honest choice for a kiosk that must forget on exit. */
public class InMemoryTokenVault(initial: StoredSession? = null) : TokenVault {
    private val lock = Mutex()
    private var record: StoredSession? = initial

    override suspend fun read(): VaultRead = lock.withLock { record?.let { VaultRead.Present(it) } ?: VaultRead.Empty }

    override suspend fun write(session: StoredSession) {
        lock.withLock { record = session }
    }

    override suspend fun clear() {
        lock.withLock { record = null }
    }
}
