package stapel.cache

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import stapel.runtime.Connectivity
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.wire.CacheKey
import stapel.wire.KeyPattern
import kotlin.time.Clock

/**
 * The cache every repository reads through. One instance per app, built by [StapelCache] in the
 * composition root; bricks receive it as this interface and never see storage.
 */
public interface StapelCache {
    /** What the configured storage can do. */
    public val capabilities: CacheCapabilities

    /**
     * The value of [spec] as a cold flow of [Resource]s, honouring the read policy. Collecting it is
     * what makes the key "active" (refetched on invalidation, polling, [ManagedStapelCache.onForeground]).
     * Concurrent collectors of one key share one in-flight [fetch] (single-flight).
     *
     * User-scoped keys emit `Loading` until the account is known ([ManagedStapelCache.setAccount]).
     */
    public fun <T, E : StapelError> observe(
        spec: QuerySpec<T>,
        options: ReadOptions = ReadOptions.Default,
        fetch: suspend () -> StapelResult<T, E>,
    ): Flow<Resource<T>>

    /** One settled answer honouring the policy: the first non-refreshing value, or the failure. */
    public suspend fun <T, E : StapelError> get(
        spec: QuerySpec<T>,
        options: ReadOptions = ReadOptions.Default,
        fetch: suspend () -> StapelResult<T, E>,
    ): StapelResult<T, StapelError>

    /**
     * What is held now (memory or store) within the policy's retention, with no request; null when the partition
     * closes while this reads.
     */
    public suspend fun <T> peek(spec: QuerySpec<T>): Resource.Ready<T>?

    /**
     * Store a server value obtained elsewhere (a mutation response, a realtime frame), in the partition open
     * at this moment. A value that took time to get belongs to the partition open when it was asked for:
     * take it with [bind] before the request and write through that.
     */
    public suspend fun <T> write(spec: QuerySpec<T>, value: T)

    /**
     * The entry of [spec] in the partition open now. What is written through it lands there or, once another
     * account or workspace took over, nowhere. With no partition open yet the handle holds nothing and
     * writes nothing; for a `local` [spec] the call waits for the account.
     */
    public suspend fun <T> bind(spec: QuerySpec<T>): BoundEntry<T>

    /** Transform the held value; `false` when nothing is held (a signal never seeds an entry). */
    public suspend fun <T> update(spec: QuerySpec<T>, transform: (T) -> T): Boolean

    /**
     * Mark every entry matching [pattern] stale (both scopes); observed ones refetch per [refetch].
     * Returns the number of entries matched.
     */
    public suspend fun invalidate(pattern: KeyPattern, refetch: Refetch = Refetch.Active): Int

    /** Delete every entry matching [pattern] from memory and store. Returns the number deleted. */
    public suspend fun remove(pattern: KeyPattern): Int

    /**
     * The revision-synced collection of [spec], whose pages come from [fetch] (see
     * [RevisionCollection]). Stored as a list plus a revision cursor in the key's partition;
     * [invalidate] marks it stale (an observed one syncs a delta), [remove] drops it with its
     * revision (the next sync is a full one).
     */
    public fun <T, E : StapelError> revisioned(
        spec: RevisionSpec<T>,
        fetch: suspend (RevisionRequest) -> StapelResult<RevisionPage<T>, E>,
    ): RevisionCollection<T>
}

/** One entry in the partition it was taken from ([StapelCache.bind]). */
public interface BoundEntry<T> {
    /**
     * The account whose partition this is; null when the session named none (or the entry is not user-scoped).
     * The maker of a `DeferredWrite` stored here.
     */
    public val accountId: String?

    /** Whether that partition is open: false once another account or workspace took over, or the data was wiped. */
    public val isOpen: Boolean

    /** What is held there now, as [StapelCache.peek]; null once it is closed. */
    public suspend fun peek(): Resource.Ready<T>?

    /** Stores [value]; false when nothing was written because the partition is closed. */
    public suspend fun write(value: T): Boolean

    /** Transforms the held value; false when nothing is held or the partition is closed. */
    public suspend fun update(transform: (T) -> T): Boolean
}

/**
 * The composition root's handle: partitions, wipe and lifecycle on top of [StapelCache]. The
 * session binding (`stapel-cache-session`) drives [setAccount] and [wipe].
 */
public interface ManagedStapelCache : StapelCache {
    /**
     * Open the partition of [accountId] (closing the previous account's, which keeps its files), or
     * none for `null` (anonymous: user-scoped reads go to the network and are not kept).
     * Until the first call, user-scoped reads wait in `Loading`. The `local` entries held for [accountId]
     * ([WipeTarget.Account.keepLocal]) are back in its partition before anything reads it.
     */
    public suspend fun setAccount(accountId: String?)

    /**
     * A session is about to be named: closes what is open for an account and lets user-scoped reads and `local` writes wait,
     * as before the first [setAccount], until [setAccount] says whose it is. Deletes nothing.
     */
    public suspend fun expectAccount() {}

    /**
     * [accountId] works without a stored cache, when its partition does not open ([setAccount] threw): reads go to the
     * network, what is written lives in memory, and [BoundEntry.accountId] still names the account. It stays so until
     * another account, or none, is set.
     */
    public suspend fun setAccountUnstored(accountId: String): Unit = setAccount(null)

    /**
     * In an app with [WorkspacePartitions]: where the workspace data of [accountId] is read from now on.
     * [WorkspaceScope.Of] opens that workspace's partition (closing the previous one's, which keeps its
     * files: [wipe] with [WipeTarget.Workspaces] drops them); every observed key moves to it and refetches.
     * Remembered until the account's partition is open, so the order of this call and [setAccount] does not
     * matter; it says nothing about any other account, whose workspace data waits until it is told.
     *
     * @param accountId the account as given to [setAccount] (null: a session that names no account).
     * @param scope null forgets the last call (signed out).
     * @throws IllegalStateException when the cache was built without [StapelCacheConfig.workspaces].
     */
    public suspend fun setWorkspace(accountId: String?, scope: WorkspaceScope?): Unit =
        error("this cache has no workspace partitions")

    /**
     * Delete the targeted partitions physically, cancel their in-flight fetches, run wipe hooks. When this throws,
     * the data is closed already, and what is left of it is deleted before any partition opens again; a partition
     * that still cannot be deleted does not open ([setAccount] and [setWorkspace] throw).
     */
    public suspend fun wipe(target: WipeTarget): WipeReport

    /**
     * Whether `local` entries of an account that is not signed in are set aside ([WipeTarget.Account.keepLocal]). Null when
     * that cannot be said: the storage does not answer, or the open account works without a stored cache. Whoever deletes
     * files such entries may name does it only on false.
     */
    public suspend fun holdsOthers(): Boolean? = null

    /** Register [hook] to run after every wipe (image caches, typed stores). Close the handle to remove. */
    public fun addWipeHook(hook: WipeHook): AutoCloseable

    /** The app came to the foreground: observed keys that are stale refetch. */
    public fun onForeground()

    /** Close every open partition and cancel in-flight work. The instance is unusable afterwards. */
    public suspend fun close()
}

/**
 * What the configured storage can do.
 *
 * @property durable entries survive process death (`false` with the memory store).
 * @property offlineQueue writes can be queued for later delivery. Always `false` until the outbox
 *   ships; a write never claims "will be sent later" without it.
 */
public class CacheCapabilities(
    public val durable: Boolean,
    public val offlineQueue: Boolean,
) {
    /** Debug form. */
    override fun toString(): String = "CacheCapabilities(durable=$durable, offlineQueue=$offlineQueue)"
}

/**
 * An app whose data lives in workspaces: every user-scoped key is kept per workspace, in the partition
 * [ManagedStapelCache.setWorkspace] names, so nothing read in one workspace is ever shown in another.
 *
 * @property accountWide namespaces (brick keys, the first element of a [CacheKey]) whose data belongs to the
 *   account whatever the workspace: they stay in the account's partition and survive a switch. So does every
 *   `local` entry ([QuerySpec.local]), whatever its namespace.
 */
public class WorkspacePartitions(public val accountWide: Set<String> = emptySet())

/** Where an account's workspace data is read from ([ManagedStapelCache.setWorkspace]). */
public sealed interface WorkspaceScope {
    /** Not known yet: reads wait in `Loading`. */
    public data object Pending : WorkspaceScope

    /** The account acts in no workspace: reads go to the network and are not kept. */
    public data object None : WorkspaceScope

    /**
     * One workspace.
     *
     * @property workspaceId its id.
     */
    public data class Of(val workspaceId: String) : WorkspaceScope
}

/** Which partitions a wipe deletes. */
public sealed interface WipeTarget {
    /**
     * One account's partition and its workspaces' (logout, session revoked or expired).
     *
     * @property accountId the account whose data goes.
     * @property keepLocal the account's `local` entries ([QuerySpec.local]: what it has not sent yet) are set
     *   aside instead of deleted. Nobody reads them until [ManagedStapelCache.setAccount] names that account
     *   again; [AllAccounts] and [AllAccountsExcept] leave them, a wipe of the account without this flag and
     *   [Everything] delete them.
     */
    public data class Account(val accountId: String, val keepLocal: Boolean = false) : WipeTarget

    /** Every account partition except held `local` entries; the app partition is kept. */
    public data object AllAccounts : WipeTarget

    /**
     * Every account partition except [accountId]'s (orphans of sessions that ended without a
     * completed wipe, e.g. a process killed during logout). Held `local` entries stay.
     *
     * @property accountId the account whose partition stays.
     * @property keepLocal the `local` entries of the others are set aside, as [Account.keepLocal] does.
     */
    public data class AllAccountsExcept(val accountId: String, val keepLocal: Boolean = false) : WipeTarget

    /**
     * The partitions of one account's workspaces, not the account's own. Wiping the open one leaves
     * workspace data waiting until the next [ManagedStapelCache.setWorkspace]. Wipe hooks run only when
     * something was deleted.
     *
     * @property accountId the account.
     * @property except the workspace whose partition stays; null for none.
     */
    public data class Workspaces(val accountId: String, val except: String? = null) : WipeTarget

    /** Everything, the app partition included (erasure, "reset app"). */
    public data object Everything : WipeTarget
}

/**
 * Result of a wipe.
 *
 * @property partitions how many partitions were deleted.
 */
public class WipeReport(public val partitions: Int) {
    /** Debug form. */
    override fun toString(): String = "WipeReport(partitions=$partitions)"
}

/** Runs after a wipe (e.g. clears an image cache). */
public fun interface WipeHook {
    /** Called once per wipe with its [target]. */
    public suspend fun onWipe(target: WipeTarget)
}

/**
 * Construction of the cache.
 *
 * @property json the shared JSON instance (unknown keys ignored) used to encode stored values.
 * @property scope application scope; in-flight fetches run in children of it.
 * @property clock time source for ages and staleness (injected, never read from the system here).
 * @property storeFactory storage, chosen explicitly: [MemoryCacheStoreFactory] by default, a durable
 *   factory (e.g. `RoomCacheStoreFactory`) when the app opts in. Never discovered from the classpath.
 * @property observer receives [CacheEvent]s (bridge it to logs or analytics).
 * @property maxEntryBytes an encoded value above this size is kept in memory only.
 * @property connectivity when present, coming back online after `Offline` refetches every observed
 *   key that is stale, missing or whose last refresh failed (the same as [ManagedStapelCache.onForeground]
 *   plus the failed ones).
 * @property workspaces when present, user-scoped data is kept per workspace ([ManagedStapelCache.setWorkspace]
 *   names it, and reads wait until it does); null (default): per account.
 */
public class StapelCacheConfig(
    public val json: Json,
    public val scope: CoroutineScope,
    public val clock: Clock,
    public val storeFactory: CacheStoreFactory = MemoryCacheStoreFactory(),
    public val observer: CacheObserver = CacheObserver.None,
    public val maxEntryBytes: Long = 1L * 1024 * 1024,
    public val connectivity: Connectivity? = null,
    public val workspaces: WorkspacePartitions? = null,
)

/** Builds the app's cache from [config]. Emits [CacheEvent.Degraded] once when storage is not durable. */
public fun StapelCache(config: StapelCacheConfig): ManagedStapelCache = CacheEngine(config)

/**
 * The first settled answer: the first [Resource.Ready] that is not refreshing, or the first
 * [Resource.Failed].
 */
public suspend fun <T> Flow<Resource<T>>.firstSettled(): StapelResult<T, StapelError> {
    val settled = first { it is Resource.Failed || (it is Resource.Ready && !it.freshness.refreshing) }
    return when (settled) {
        is Resource.Ready -> StapelResult.Ok(settled.data)
        is Resource.Failed -> StapelResult.Err(settled.error)
        Resource.Loading -> error("unreachable")
    }
}

/** Receives cache events; the cache has no logging or analytics dependency. */
public fun interface CacheObserver {
    /** Called synchronously on the cache's coroutine; keep it cheap. */
    public fun onEvent(event: CacheEvent)

    /** The no-op observer. */
    public companion object {
        /** Ignores every event. */
        public val None: CacheObserver = CacheObserver { }
    }
}

/** Something the cache did, for metrics and debugging. */
public sealed interface CacheEvent {
    /**
     * A read was answered from held data.
     *
     * @property key the key read.
     * @property stale the data was older than the policy's freshness window.
     */
    public data class Hit(val key: CacheKey, val stale: Boolean) : CacheEvent

    /**
     * A read found nothing usable.
     *
     * @property key the key read.
     * @property reason why.
     */
    public data class Miss(val key: CacheKey, val reason: MissReason) : CacheEvent

    /**
     * A fetch finished (counted once per request, not per collector).
     *
     * @property key the key fetched.
     * @property durationMillis wall time of the fetch.
     * @property error the failure, or `null` on success.
     */
    public data class Fetch(val key: CacheKey, val durationMillis: Long, val error: StapelError?) : CacheEvent

    /**
     * An invalidation ran.
     *
     * @property pattern what was invalidated.
     * @property matched how many entries matched.
     */
    public data class Invalidated(val pattern: KeyPattern, val matched: Int) : CacheEvent

    /**
     * A value the policy wanted stored was not stored.
     *
     * @property key the key.
     * @property reason why.
     */
    public data class NotPersisted(val key: CacheKey, val reason: NotPersistedReason) : CacheEvent

    /**
     * A wipe ran.
     *
     * @property target what was wiped.
     * @property partitions how many partitions were deleted.
     */
    public data class Wiped(val target: WipeTarget, val partitions: Int) : CacheEvent

    /**
     * The storage did not do what the cache asked while a partition closed or opened: a call still ran when its
     * store had to close (the store closes when the call ends), a wiped partition could not be deleted yet (tried
     * again before the next one opens), a partition did not open and its reads and writes stay in memory (the app's,
     * or an account's: [ManagedStapelCache.setAccountUnstored]), or `local` entries could not be set aside.
     *
     * [cause] is the storage's own exception, and its message may name a file path of the device. Log it on the device;
     * send analytics no more than [operation] and the exception's class.
     *
     * @property operation what was asked, naming the partition by its hashed name.
     * @property cause the failure; its message is not for analytics.
     */
    public data class StorageFailed(val operation: String, val cause: Throwable) : CacheEvent

    /**
     * Emitted once at construction when the storage is not durable.
     *
     * @property reason human-readable explanation.
     */
    public data class Degraded(val reason: String) : CacheEvent
}

/** Why a read missed. */
public enum class MissReason {
    /** Nothing stored under the key. */
    Absent,

    /** Stored under another response-schema hash; the entry was deleted. */
    SchemaMismatch,

    /** Stored bytes did not decode; the entry was deleted. */
    Undecodable,

    /** A user-scoped key with no account partition: read from the network, not kept. */
    NoPartition,
}

/** Why a value was not stored. */
public enum class NotPersistedReason {
    /** The encoded value exceeds `maxEntryBytes`; it is kept in memory. */
    TooLarge,

    /** The store failed the write; the value is kept in memory. */
    StoreError,
}
