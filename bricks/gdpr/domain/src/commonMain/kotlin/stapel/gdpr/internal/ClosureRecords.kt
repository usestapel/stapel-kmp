package stapel.gdpr.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import stapel.cache.PartitionId
import stapel.runtime.StapelLogger
import stapel.runtime.warn
import stapel.session.SessionKind
import stapel.session.SignInIdentifier
import stapel.session.TokenPair
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import kotlin.time.Instant

/**
 * One closure asked for on this device. Found by its account or by a name that account signs in with, and by
 * nothing else; both are kept as digests.
 */
@Serializable
internal data class ClosureRecord(
    @SerialName("account") val account: String,
    @SerialName("names") val names: Set<String>,
    @SerialName("asked_ms") val askedMs: Long,
    /** False while the request's outcome is not known. */
    @SerialName("accepted") val accepted: Boolean = false,
    @SerialName("token") val token: String? = null,
    @SerialName("grace_ends_ms") val graceEndsMs: Long? = null,
) {
    val graceEndsAt: Instant? get() = graceEndsMs?.let(Instant::fromEpochMilliseconds)

    override fun toString(): String = "ClosureRecord(accepted=$accepted, token=${if (token == null) "none" else "***"})"
}

@Serializable
private class RecordsV1(@SerialName("closures") val closures: List<ClosureRecord>)

/**
 * The closures asked for on this device, in a [vault] of their own: a sign-out empties the session's vault and the
 * account's cache partition, not this one.
 */
internal class ClosureRecords(private val vault: TokenVault, private val logger: StapelLogger) {
    private val lock = Mutex()
    private var known: List<ClosureRecord>? = null

    suspend fun of(accountId: String): ClosureRecord? = lock.withLock { load()?.firstOrNull { it.account == digest(accountId) } }

    suspend fun named(identifier: SignInIdentifier): ClosureRecord? {
        val names = nameDigests(identifier)
        return lock.withLock { load()?.filter { record -> names.any { it in record.names } }?.maxByOrNull { it.askedMs } }
    }

    /**
     * Replaces the record of the same account. False when it is not on the device: writing failed, or what is there could
     * not be read, and then nothing is written, since that would drop another account's record.
     */
    suspend fun put(record: ClosureRecord): Boolean = lock.withLock { load()?.let { all -> save(all.filter { it.account != record.account } + record) } ?: false }

    suspend fun remove(account: String) {
        lock.withLock { load()?.let { all -> if (all.any { it.account == account }) save(all.filter { it.account != account }) } }
    }

    /** Null while it cannot be read; asked for again next time: a device may still be locked. */
    private suspend fun load(): List<ClosureRecord>? = known ?: read()?.also { known = it }

    private suspend fun read(): List<ClosureRecord>? = try {
        when (val stored = vault.read()) {
            is VaultRead.Present -> json.decodeFromString(RecordsV1.serializer(), stored.session.tokens.accessToken).closures
            VaultRead.Empty -> emptyList()
            is VaultRead.Unreadable -> null.also { logger.warn(TAG) { "the kept closures cannot be read" } }
        }
    } catch (_: SerializationException) {
        // The parser quotes what it read: its message stays here.
        logger.warn(TAG) { "the kept closures cannot be read" }
        emptyList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG) { "the kept closures cannot be read: ${e::class.simpleName}" }
        null
    }

    private suspend fun save(all: List<ClosureRecord>): Boolean {
        known = all
        return try {
            // The vault keeps one record of two strings; the first holds the list.
            if (all.isEmpty()) vault.clear() else vault.write(StoredSession(TokenPair(json.encodeToString(RecordsV1.serializer(), RecordsV1(all)), ""), SessionKind.Authenticated))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG) { "a closure cannot be kept on this device: ${e::class.simpleName}" }
            false
        }
    }

    companion object {
        private const val TAG = "stapel.gdpr"
        private val json = Json { ignoreUnknownKeys = true }

        fun digest(accountId: String): String = PartitionId.account(accountId.lowercase()).name

        /**
         * The names [identifier] can be, each with its kind. The letter case of an e-mail and the punctuation of a phone
         * number tell no accounts apart; the case of a username may.
         */
        fun nameDigests(identifier: SignInIdentifier): Set<String> {
            val value = identifier.value.trim()
            val email = "email:" + value.lowercase()
            val username = "username:$value"
            val names = when (identifier.kind) {
                SignInIdentifier.Kind.Email -> setOf(email)
                SignInIdentifier.Kind.Phone -> setOf("phone:" + value.filter { it in '0'..'9' })
                SignInIdentifier.Kind.Username -> setOf(username)
                SignInIdentifier.Kind.EmailOrUsername -> setOf(email, username)
            }
            return names.filterNot { it.endsWith(":") }.map { PartitionId.account(it).name }.toSet()
        }
    }
}
