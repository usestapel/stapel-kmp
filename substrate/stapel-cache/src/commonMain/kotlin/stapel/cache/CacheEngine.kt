package stapel.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Origin
import stapel.result.state.Resource
import stapel.result.transportFailureOrNull
import stapel.runtime.NetworkStatus
import stapel.wire.CacheKey
import stapel.wire.CacheScope
import stapel.wire.KeyPattern
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A value held in memory for one key. */
internal class Held(
    val value: Any?,
    val fetchedAt: Long,
    val invalidated: Boolean,
    val origin: Origin,
    val schemaHash: String,
    val persisted: Boolean,
) {
    fun invalidate(): Held = Held(value, fetchedAt, true, origin, schemaHash, persisted)
}

/** Observable state of one key in one partition. */
internal data class SlotState(
    val held: Held? = null,
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val refreshError: StapelError? = null,
    val failure: StapelError? = null,
    /** The store failed when it was asked for the entry: whether there is one, nobody knows. */
    val unreadable: Boolean = false,
    /** Number of fetches that finished (either way); gates CacheFirst/NetworkFirst observers. */
    val completedFetches: Long = 0,
)

internal class Slot(val key: CacheKey, val storageKey: String) {
    val state = MutableStateFlow(SlotState())
    val loadLock = Mutex()
    var inflight: Job? = null
    var observers = 0
    var fetcher: (suspend () -> StapelResult<Any?, StapelError>)? = null
    var spec: QuerySpec<*>? = null
}

/** One open partition (or the store-less "no account" partition when [stores] is null). */
internal class Runtime(val partition: PartitionId?, val stores: PartitionStores?, parent: CoroutineScope, val accountId: String? = null) {
    val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    val lock = Mutex()
    val slots = mutableMapOf<String, Slot>()
    val revisions = mutableMapOf<String, RevisionHolder>()

    /** Storage keys of the stored `local` entries, as [CacheEngine] keeps them under [LOCAL_INDEX]; null until read. */
    @Volatile
    var localKeys: Set<String>? = null

    /** Slots of `local` entries by storage key: readable while a write that does not end holds [lock]. */
    val locals = MutableStateFlow<Map<String, Slot>>(emptyMap())

    @Volatile
    var alive = true

    /** The `local` entries were copied for their account: a write that ends after this is in no copy. */
    @Volatile
    var copied = false

    /** Scope of the keys this partition holds. */
    val cacheScope: CacheScope get() = if (partition == PartitionId.App) CacheScope.App else CacheScope.User

    fun local(slot: Slot, spec: QuerySpec<*>) {
        slot.spec = slot.spec ?: spec
        locals.update { if (slot.storageKey in it) it else it + (slot.storageKey to slot) }
    }

    suspend fun slot(key: CacheKey): Slot {
        val storageKey = key.storageKey
        return lock.withLock { slots.getOrPut(storageKey) { Slot(key, storageKey) } }
    }
}

/** Where a scope's reads go right now. */
internal sealed interface Target {
    /** Account not known yet: user-scoped reads wait. */
    data object Waiting : Target

    data class Live(val runtime: Runtime) : Target
}

internal class CacheEngine(internal val config: StapelCacheConfig) : ManagedStapelCache {
    internal val json = config.json
    private val factory = config.storeFactory
    private val adminLock = Mutex()
    private val user = MutableStateFlow<Target>(Target.Waiting)
    private val app = MutableStateFlow<Target>(Target.Waiting)
    private var accountId: String? = null

    /** [accountId] works in memory only ([setAccountUnstored]). */
    private var unstored = false

    /** The account whose partition did not open and why, until it is reported ([setAccountUnstored]) or another one is set. */
    private var openFailure: Pair<String?, Throwable>? = null

    /** Where workspace data goes: a workspace's own runtime ([ownWorkspace]) or, signed out, [user]'s. */
    private val workspace = MutableStateFlow<Target>(Target.Waiting)
    private var ownWorkspace: Runtime? = null
    private var ownScope: Pair<String?, WorkspaceScope>? = null

    /** The last [setWorkspace]: the account it speaks for and the scope. */
    private var wantedWorkspace: Pair<String?, WorkspaceScope>? = null
    private val hooks = mutableListOf<WipeHook>()
    private val hooksLock = Mutex()

    /** What a wipe has not deleted yet, and the wipes whose partitions could not be listed: finished before anything opens. */
    private val owed = mutableSetOf<PartitionId>()
    private val unlisted = mutableSetOf<WipeTarget>()

    /** Data was deleted and a wipe hook did not finish: the next wipe runs the hooks even if it deletes nothing. */
    @Volatile
    private var hooksOwed = false

    override val capabilities: CacheCapabilities = CacheCapabilities(durable = factory.durable, offlineQueue = false)

    init {
        if (!factory.durable) {
            config.observer.onEvent(
                CacheEvent.Degraded("storage is not durable: entries live for the process only, no offline queue"),
            )
        }
    }

    /** Refetches observed keys when the network returns after `Offline`. */
    private val reconnect: Job? = config.connectivity?.let { connectivity ->
        config.scope.launch {
            var offline = false
            connectivity.status.collect { status ->
                when (status) {
                    NetworkStatus.Offline -> offline = true
                    is NetworkStatus.Online -> if (offline) {
                        offline = false
                        refetchObserved(includeFailed = true)
                    }
                    NetworkStatus.Unknown -> Unit
                }
            }
        }
    }

    internal fun now(): Long = config.clock.now().toEpochMilliseconds()

    // ---------------------------------------------------------------- partitions

    /** The target holding [key]'s user-scoped data; [local]: see [QuerySpec.local]. */
    private fun userTarget(key: CacheKey, local: Boolean): MutableStateFlow<Target> =
        if (config.workspaces == null || local || key.namespace in config.workspaces.accountWide) user else workspace

    internal fun targetFlow(key: CacheKey, local: Boolean = false): Flow<Target> = when (key.scope) {
        CacheScope.User -> userTarget(key, local)
        CacheScope.App -> flow {
            ensureApp()
            emitAll(app)
        }
    }

    /** The app partition; when it does not open, reads and writes of this process stay in memory: none of them throws. */
    private suspend fun ensureApp(): Runtime = adminLock.withLock {
        (app.value as? Target.Live)?.runtime ?: try {
            openRuntime(PartitionId.App)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            config.observer.onEvent(CacheEvent.StorageFailed("opening ${PartitionId.App.name}", e))
            Runtime(PartitionId.App, null, config.scope)
        }.also { app.value = Target.Live(it) }
    }

    private suspend fun openRuntime(partition: PartitionId?, account: String? = null): Runtime {
        finishWipes(partition)
        return Runtime(partition, partition?.let { factory.open(it) }, config.scope, account)
    }

    /** Tries again what earlier wipes left; fails only when [opening] itself is still to be deleted. Under [adminLock]. */
    private suspend fun finishWipes(opening: PartitionId?) {
        for (target in unlisted.toList()) {
            try {
                list(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (opening != null && target.covers(opening)) throw e
                config.observer.onEvent(CacheEvent.StorageFailed("listing wiped partitions", e))
            }
        }
        deleteOwed { it == opening }
    }

    /** The partitions of [target] that hold data; they are [owed] from here on. */
    private suspend fun list(target: WipeTarget): Set<PartitionId> {
        unlisted += target
        val found = factory.listPartitions().filter { target.covers(it) }.toSet()
        owed += found
        unlisted -= target
        return found
    }

    /** Deletes every partition [owed]. One that fails stays owed and does not keep the others; throws when it is [needed]. */
    private suspend fun deleteOwed(needed: (PartitionId) -> Boolean) {
        // All at once: one that waits for a running call does not keep the store from recording the others.
        val outcomes = coroutineScope {
            owed.toList().map { partition ->
                async {
                    try {
                        factory.destroy(partition)
                        partition to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        partition to e
                    }
                }
            }.awaitAll()
        }
        owed -= outcomes.filter { it.second == null }.map { it.first }.toSet()
        outcomes.firstNotNullOfOrNull { it.second }?.let {
            if (owed.any(needed)) throw it
            config.observer.onEvent(CacheEvent.StorageFailed("deleting wiped partitions", it))
        }
    }

    /** Held partitions this process filled: a store that forgets on close is kept open until its account is back. */
    private val heldStores = mutableMapOf<PartitionId, PartitionStores>()

    /**
     * Sets the `local` entries of the account partition [own] aside before it is deleted. [runtime] is what was open of it,
     * already retired: the partition itself, or an account without a stored cache, whose entries are in memory only. What
     * else the storage has of [own] is opened here, past the wipes [owed]; a partition that is owed itself was given up by
     * a sign-out, and nothing is read from it. Every wait is bounded, and a failure is reported, a cancellation the storage
     * made up included (nothing cancels a wipe): what was not copied is lost, the wipe is not. Under [adminLock].
     */
    private suspend fun hold(own: PartitionId, runtime: Runtime?) {
        try {
            if (runtime != null) {
                // A write that is running ends first and is copied; one that does not end holds the lock, and is not waited for.
                withTimeoutOrNull(WRITE_PATIENCE) { runtime.lock.withLock { } }
                runtime.copied = true
            }
            withTimeoutOrNull(COPY_PATIENCE) { copyLocal(own, runtime) }
                ?: config.observer.onEvent(CacheEvent.StorageFailed("keeping unsent entries", IllegalStateException("not done within $COPY_PATIENCE")))
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            config.observer.onEvent(CacheEvent.StorageFailed("keeping unsent entries", e))
        }
    }

    /**
     * Of each entry the newest is kept: another process on the same storage (a second tab) may have written after this one
     * read, and may have set its own copy aside already. Not under [Runtime.lock]: a write that does not end holds it.
     */
    private suspend fun copyLocal(own: PartitionId, runtime: Runtime?) {
        val partition = PartitionId.heldOf(own)
        if (partition in owed) {
            // Given back already: its old copy must not come back with the new one.
            factory.destroy(partition)
            owed -= partition
        }
        suspend fun keep(entry: StoredEntry, overEqual: Boolean) {
            val target = heldStores[partition] ?: factory.open(partition).also { heldStores[partition] = it }
            val there = runCatchingStore { target.entries.get(entry.storageKey) }?.fetchedAtMillis
            if (there == null || entry.fetchedAtMillis > there || (overEqual && entry.fetchedAtMillis == there)) target.entries.put(entry)
        }
        // Memory first: the partition's store may have been wiped by another process, or may not answer.
        runtime?.locals?.value?.values?.forEach { slot ->
            val spec = slot.spec ?: return@forEach
            slot.state.value.held?.takeIf { it.schemaHash == spec.schemaHash }?.let { keep(encode(slot.storageKey, spec, it), overEqual = true) }
        }
        val stored = when {
            runtime?.stores != null -> runtime
            own in owed || own !in factory.listPartitions() -> null
            else -> Runtime(own, factory.open(own), config.scope).also { retire(it) }
        }
        if (stored != null) {
            for (key in localKeysOf(stored) + storedLocalKeys(stored)) {
                runCatchingStore { stored.stores?.entries?.get(key) }?.let { keep(it, overEqual = false) }
            }
        }
        if (factory.durable) heldStores.remove(partition)?.close?.invoke()
    }

    /** Puts what was held for [account] back into its partition, then drops the held copy. Under [adminLock]. */
    private suspend fun release(account: String, runtime: Runtime) {
        val own = runtime.stores ?: return
        val partition = PartitionId.held(account)
        // Given back or given up already, and only not deleted yet.
        if (partition in owed) return
        if (partition !in heldStores && runCatchingStore { partition in factory.listPartitions() } != true) return
        val done = runCatchingStore {
            val from = heldStores[partition] ?: factory.open(partition).also { heldStores[partition] = it }
            val entries = from.entries.keys("").mapNotNull { from.entries.get(it) }
            // The partition's own entry stays unless it is older: a release cut off half way is finished, never repeated over
            // what was written since.
            for (entry in entries) {
                val there = own.entries.get(entry.storageKey)
                if (there == null || there.fetchedAtMillis < entry.fetchedAtMillis) own.entries.put(entry)
            }
            runtime.lock.withLock { rememberLocal(runtime, entries.mapTo(mutableSetOf()) { it.storageKey }) }
        } != null
        if (!done) return
        // Owed from here on: a copy that outlived its deletion would bring back what is sent by then.
        owed += partition
        heldStores.remove(partition)?.let { runCatchingStore { it.close() } }
        deleteOwed { false }
    }

    private fun encode(storageKey: String, spec: QuerySpec<*>, held: Held): StoredEntry {
        @Suppress("UNCHECKED_CAST")
        val bytes = json.encodeToString(spec.serializer as KSerializer<Any?>, held.value).encodeToByteArray()
        return StoredEntry(storageKey, spec.key.namespace, bytes, spec.schemaHash, held.fetchedAt, held.invalidated)
    }

    /** The stored `local` keys of [runtime]. */
    private suspend fun localKeysOf(runtime: Runtime): Set<String> =
        runtime.localKeys ?: storedLocalKeys(runtime).also { runtime.localKeys = it }

    /** The index as the store has it now: another process on the same storage adds to it too. */
    private suspend fun storedLocalKeys(runtime: Runtime): Set<String> =
        runCatchingStore { runtime.stores?.entries?.get(LOCAL_INDEX) }?.let { decode(LOCAL_KEYS, it.payload) }?.value.orEmpty()

    /** Adds [keys] to the stored index of `local` entries. Under the runtime's lock. */
    private suspend fun rememberLocal(runtime: Runtime, keys: Set<String>) {
        val known = localKeysOf(runtime)
        if (known.containsAll(keys)) return
        val all = known + storedLocalKeys(runtime) + keys
        val payload = json.encodeToString(LOCAL_KEYS, all).encodeToByteArray()
        runtime.stores?.entries?.put(StoredEntry(LOCAL_INDEX, INDEX_NAMESPACE, payload, "", now(), false))
        runtime.localKeys = all
    }

    /** The runtime holding [spec]'s entry now, or null while none is open; a local entry waits for its account. */
    private suspend fun runtimeFor(spec: QuerySpec<*>, wait: Boolean = false): Runtime? = when (spec.key.scope) {
        CacheScope.App -> ensureApp()
        CacheScope.User ->
            if (wait && spec.local) awaitRuntime(spec.key, local = true) else (userTarget(spec.key, spec.local).value as? Target.Live)?.runtime
    }

    private fun liveRuntimes(): List<Runtime> =
        listOf(user.value, workspace.value, app.value).mapNotNull { (it as? Target.Live)?.runtime }.distinct()

    /**
     * No new work, then the store closes under no running call ([PartitionStores.close]). Not under [Runtime.lock]: a
     * write that does not end holds it. A store that does not close in time is reported and left to itself.
     */
    private suspend fun shutDown(runtime: Runtime) {
        retire(runtime)
        try {
            runtime.stores?.close?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            config.observer.onEvent(CacheEvent.StorageFailed("closing ${runtime.partition?.name}", e))
        }
    }

    /** Ends the work of [runtime]; what still runs in it answers nothing and is not kept. */
    private fun retire(runtime: Runtime) {
        runtime.alive = false
        runtime.scope.cancel()
    }

    override suspend fun setAccount(accountId: String?): Unit = adminLock.withLock {
        val current = user.value
        if (current is Target.Live && this.accountId == accountId) {
            // Signed out nothing opens for long: a deletion that failed is tried again here.
            if (accountId == null) finishWipes(null)
            return@withLock
        }
        // Left before anything that can wait or fail, as in [followWorkspace].
        user.value = Target.Waiting
        try {
            if (current is Target.Live) shutDown(current.runtime)
            unstored = false
            this.accountId = accountId
            openFailure = null
            val opened = try {
                openRuntime(accountId?.let { PartitionId.account(it) }, accountId)
            } catch (e: Throwable) {
                if (e !is CancellationException) openFailure = accountId to e
                throw e
            }
            if (accountId != null) {
                try {
                    release(accountId, opened)
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { shutDown(opened) }
                    throw e
                }
            }
            user.value = Target.Live(opened)
        } finally {
            followWorkspace()
        }
    }

    override suspend fun holdsOthers(): Boolean? = adminLock.withLock {
        if (unstored || openFailure != null) return@withLock null
        if (heldStores.isNotEmpty()) return@withLock true
        try {
            factory.listPartitions().any { it.isHeld }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun expectAccount(): Unit = adminLock.withLock {
        val current = user.value
        user.value = Target.Waiting
        try {
            unstored = false
            accountId = null
            if (current is Target.Live) shutDown(current.runtime)
        } finally {
            followWorkspace()
        }
    }

    override suspend fun setAccountUnstored(accountId: String): Unit = adminLock.withLock {
        val current = user.value
        if (current is Target.Live && this.accountId == accountId) return@withLock
        user.value = Target.Waiting
        try {
            if (current is Target.Live) shutDown(current.runtime)
            unstored = true
            this.accountId = accountId
            user.value = Target.Live(Runtime(null, null, config.scope, accountId))
        } finally {
            followWorkspace()
        }
        openFailure?.takeIf { it.first == accountId }?.let { (_, cause) ->
            config.observer.onEvent(CacheEvent.StorageFailed("opening ${PartitionId.account(accountId).name}", cause))
        }
        openFailure = null
    }

    override suspend fun setWorkspace(accountId: String?, scope: WorkspaceScope?): Unit = adminLock.withLock {
        checkNotNull(config.workspaces) { "this cache has no workspace partitions (StapelCacheConfig.workspaces)" }
        wantedWorkspace = scope?.let { accountId to it }
        followWorkspace()
    }

    /** Brings [workspace] to what [wantedWorkspace] and the open account ask for. Under [adminLock]. */
    private suspend fun followWorkspace() {
        if (config.workspaces == null) return
        val wanted = wantedWorkspace?.takeIf { user.value is Target.Live && it.first == accountId && it.second != WorkspaceScope.Pending }
        if (wanted != null && wanted == ownScope) return
        // Closed before anything that can fail: a store that does not open leaves reads waiting, never in the old workspace.
        val left = ownWorkspace
        ownWorkspace = null
        ownScope = null
        workspace.value = Target.Waiting
        left?.let { shutDown(it) }
        workspace.value = when {
            wanted != null -> {
                val account = wanted.first
                val scope = wanted.second as? WorkspaceScope.Of
                val opened = openRuntime(if (account != null && scope != null && !unstored) PartitionId.workspace(account, scope.workspaceId) else null, account)
                ownWorkspace = opened
                ownScope = wanted
                Target.Live(opened)
            }
            // Signed out: as without workspaces, reads go to the network and are not kept.
            accountId == null && (wantedWorkspace == null || wantedWorkspace?.first != null) -> user.value
            else -> Target.Waiting
        }
    }

    override suspend fun wipe(target: WipeTarget): WipeReport {
        var failure: Throwable? = null
        // Not cancellable, the wait for the lock included: a sign-out gives its hooks a few seconds, and one cut off here
        // would leave the data with nobody asked to delete it. Every wait inside is bounded; the hooks stay cancellable.
        val count = withContext(NonCancellable) {
            adminLock.withLock {
                try {
                    delete(target)
                } catch (e: Throwable) {
                    // A cancellation too: nothing cancels this block, so the storage made it up.
                    currentCoroutineContext().ensureActive()
                    failure = e
                    hooksOwed = true
                    0
                }
            }
        } ?: return WipeReport(0)
        // Also when the partitions could not be deleted: what the hooks clear must not outlive the session either.
        hooksLock.withLock { hooks.toList() }.forEach { it.onWipe(target) }
        hooksOwed = false
        failure?.let { throw it }
        config.observer.onEvent(CacheEvent.Wiped(target, count))
        return WipeReport(count)
    }

    /** Closes and deletes the partitions of [target]; how many held data, null when there was nothing to do. Under [adminLock]. */
    private suspend fun delete(target: WipeTarget): Int? {
        // Nothing reads what is open from here on: a store that fails to list or delete never leaves a wiped session readable.
        // Its stores are closed by the deletion itself, which records what it is about to delete before it waits.
        val own = (user.value as? Target.Live)?.runtime
        val shared = (app.value as? Target.Live)?.runtime
        val open = listOfNotNull(own, ownWorkspace, shared).distinct().filter { runtime ->
            (runtime.partition ?: runtime.accountId?.let { PartitionId.account(it) })?.let { target.covers(it) } == true
        }
        open.forEach { retire(it) }
        if (own in open) {
            user.value = Target.Live(Runtime(null, null, config.scope))
            accountId = null
            unstored = false
        }
        if (ownWorkspace in open) {
            wantedWorkspace = null
            ownWorkspace = null
            ownScope = null
            workspace.value = Target.Waiting
        }
        if (shared in open) app.value = Target.Waiting
        try {
            // Before anything is owed: from then on whatever opens a partition deletes this one first.
            holdFor(target, own?.takeIf { it in open })
        } catch (e: Throwable) {
            // Not listed below any more. Only then: whatever opens first would delete them, and this wipe would find nothing.
            unlisted += target
            throw e
        } finally {
            owed += open.mapNotNull { it.partition }
            if (target is WipeTarget.Account) owed += PartitionId.account(target.accountId)
        }
        heldStores.keys.filter { target.covers(it) }.forEach { held ->
            owed += held
            heldStores -= held
        }
        followWorkspace()
        val existing = try {
            list(target)
        } catch (e: Throwable) {
            deleteOwed { false }
            throw e
        }
        if (target is WipeTarget.Workspaces && owed.isEmpty() && !hooksOwed) return null
        hooksOwed = true
        deleteOwed { target.covers(it) }
        return existing.size
    }

    /** [hold] for every account whose `local` entries [target] keeps; [own] is the open one among them. */
    private suspend fun holdFor(target: WipeTarget, own: Runtime?) {
        val open = own?.accountId?.let { PartitionId.account(it) }
        when {
            target is WipeTarget.Account && target.keepLocal -> hold(PartitionId.account(target.accountId), own)
            target is WipeTarget.AllAccountsExcept && target.keepLocal -> {
                val stored = try {
                    factory.listPartitions().filter { target.covers(it) && !it.isWorkspace }
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    config.observer.onEvent(CacheEvent.StorageFailed("keeping unsent entries", e))
                    emptyList()
                }
                for (partition in (stored + listOfNotNull(open)).distinct()) hold(partition, own?.takeIf { partition == open })
            }
        }
    }

    /** The partitions this wipe is about. */
    private fun WipeTarget.covers(partition: PartitionId): Boolean = when (this) {
        is WipeTarget.Account -> partition.belongsTo(accountId) && !(keepLocal && partition.isHeld)
        WipeTarget.AllAccounts -> partition.isAccount && !partition.isHeld
        is WipeTarget.AllAccountsExcept -> partition.isAccount && !partition.isHeld && !partition.belongsTo(accountId)
        is WipeTarget.Workspaces ->
            partition.isWorkspace && partition.belongsTo(accountId) && partition != except?.let { PartitionId.workspace(accountId, it) }
        WipeTarget.Everything -> true
    }

    override fun addWipeHook(hook: WipeHook): AutoCloseable {
        config.scope.launch { hooksLock.withLock { hooks += hook } }
        return AutoCloseable { config.scope.launch { hooksLock.withLock { hooks -= hook } } }
    }

    override fun onForeground() {
        config.scope.launch { refetchObserved(includeFailed = false) }
    }

    private suspend fun refetchObserved(includeFailed: Boolean) {
        for (runtime in liveRuntimes()) {
            val active = runtime.lock.withLock { runtime.slots.values.filter { it.observers > 0 } }
            for (slot in active) {
                val spec = slot.spec ?: continue
                val state = slot.state.value
                val held = state.held
                val due = held == null || isStale(held, policyOf(spec)) ||
                    (includeFailed && (state.refreshError != null || state.failure != null))
                if (due) startFetch(runtime, slot)
            }
        }
    }

    override suspend fun close(): Unit = adminLock.withLock {
        reconnect?.cancel()
        val open = liveRuntimes()
        user.value = Target.Waiting
        workspace.value = Target.Waiting
        ownWorkspace = null
        ownScope = null
        app.value = Target.Waiting
        open.forEach { shutDown(it) }
        heldStores.values.forEach { held -> runCatchingStore { held.close() } }
        heldStores.clear()
    }

    // ---------------------------------------------------------------- reads

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun <T, E : StapelError> observe(
        spec: QuerySpec<T>,
        options: ReadOptions,
        fetch: suspend () -> StapelResult<T, E>,
    ): Flow<Resource<T>> {
        val policy = options.policy ?: spec.policy
        if (policy == ReadPolicy.NetworkOnly) return networkOnly(fetch)
        return targetFlow(spec.key, spec.local).flatMapLatest { target ->
            when (target) {
                Target.Waiting -> flowOf(Resource.Loading)
                is Target.Live ->
                    if (target.runtime.stores == null && spec.key.scope == CacheScope.User) {
                        config.observer.onEvent(CacheEvent.Miss(spec.key, MissReason.NoPartition))
                        networkOnly(fetch)
                    } else {
                        observeIn(target.runtime, spec, policy, options, fetch)
                    }
            }
        }.distinctUntilChanged()
    }

    private fun <T, E : StapelError> networkOnly(fetch: suspend () -> StapelResult<T, E>): Flow<Resource<T>> = flow {
        emit(Resource.Loading)
        when (val result = fetch()) {
            is StapelResult.Ok -> emit(Resource.Ready(result.value, Freshness.network(now())))
            is StapelResult.Err -> emit(Resource.Failed(result.error))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T, E : StapelError> observeIn(
        runtime: Runtime,
        spec: QuerySpec<T>,
        policy: ReadPolicy,
        options: ReadOptions,
        fetch: suspend () -> StapelResult<T, E>,
    ): Flow<Resource<T>> = flow {
        val slot = runtime.slot(spec.key)
        load(runtime, slot, spec)
        val gate: Long?
        runtime.lock.withLock {
            slot.observers++
            slot.spec = spec
            slot.fetcher = fetch as suspend () -> StapelResult<Any?, StapelError>
        }
        try {
            val state = slot.state.value
            val held = state.held?.takeIf { it.schemaHash == spec.schemaHash }
            val usable = held != null && age(held) < retainOf(policy)
            val fresh = usable && !isStale(held, policy)
            val needFetch = policy is ReadPolicy.NetworkFirst || !fresh
            gate = if (needFetch && policy !is ReadPolicy.StaleWhileRevalidate) state.completedFetches + 1 else null
            if (usable) config.observer.onEvent(CacheEvent.Hit(spec.key, stale = !fresh))
            if (needFetch) startFetch(runtime, slot)
            coroutineScope {
                options.pollEvery?.let { every ->
                    launch {
                        while (true) {
                            delay(every)
                            startFetch(runtime, slot)
                        }
                    }
                }
                emitAll(slot.state.map { render(it, spec, policy, gate) }.distinctUntilChanged())
            }
        } finally {
            runtime.lock.withLock {
                slot.observers--
                if (slot.observers == 0 && spec.persistence == Persistence.Never) {
                    slot.state.update { it.copy(held = null) }
                }
            }
        }
    }

    private fun <T> render(state: SlotState, spec: QuerySpec<T>, policy: ReadPolicy, gate: Long?): Resource<T> {
        if (gate != null && state.completedFetches < gate) return Resource.Loading
        val held = state.held?.takeIf { it.schemaHash == spec.schemaHash }
        if (held != null && age(held) < retainOf(policy)) {
            @Suppress("UNCHECKED_CAST")
            return Resource.Ready(
                held.value as T,
                Freshness(
                    origin = held.origin,
                    fetchedAtMillis = held.fetchedAt,
                    stale = isStale(held, policy) || (policy is ReadPolicy.NetworkFirst && state.refreshError != null),
                    refreshing = state.refreshing,
                    refreshError = state.refreshError,
                ),
            )
        }
        return when {
            state.refreshing -> Resource.Loading
            state.unreadable && spec.local -> Resource.Failed(TransportFailure.Unexpected("the stored entry could not be read"))
            state.failure != null -> Resource.Failed(state.failure)
            state.refreshError != null -> Resource.Failed(state.refreshError)
            else -> Resource.Loading
        }
    }

    private fun age(held: Held): Duration = (now() - held.fetchedAt).coerceAtLeast(0).milliseconds

    private fun retainOf(policy: ReadPolicy): Duration = when (policy) {
        ReadPolicy.NetworkOnly -> Duration.ZERO
        is ReadPolicy.NetworkFirst -> policy.retainFor
        is ReadPolicy.CacheFirst -> policy.retainFor
        is ReadPolicy.StaleWhileRevalidate -> policy.retainFor
    }

    private fun isStale(held: Held, policy: ReadPolicy): Boolean = held.invalidated || when (policy) {
        ReadPolicy.NetworkOnly -> true
        is ReadPolicy.NetworkFirst -> false
        is ReadPolicy.CacheFirst -> age(held) >= policy.freshFor
        is ReadPolicy.StaleWhileRevalidate -> age(held) >= policy.freshFor
    }

    private fun policyOf(spec: QuerySpec<*>): ReadPolicy = spec.policy

    /** Reads the store once per slot: schema hash and decoding are checked; a bad entry is deleted. */
    private suspend fun <T> load(runtime: Runtime, slot: Slot, spec: QuerySpec<T>) {
        slot.loadLock.withLock {
            if (spec.local) runtime.local(slot, spec)
            if (slot.state.value.loaded) return
            val store = runtime.stores?.entries
            var held: Held? = null
            var unreadable = false
            if (store != null && spec.persistence == Persistence.Durable) {
                val entry = runCatchingStore { store.get(slot.storageKey) ?: ABSENT }
                    .also { unreadable = it == null }.takeUnless { it === ABSENT }
                when {
                    entry == null -> config.observer.onEvent(CacheEvent.Miss(spec.key, MissReason.Absent))
                    entry.schemaHash != spec.schemaHash -> {
                        runCatchingStore { store.delete(slot.storageKey) }
                        config.observer.onEvent(CacheEvent.Miss(spec.key, MissReason.SchemaMismatch))
                    }
                    else -> {
                        val value = decode(spec.serializer, entry.payload)
                        if (value == null) {
                            runCatchingStore { store.delete(slot.storageKey) }
                            config.observer.onEvent(CacheEvent.Miss(spec.key, MissReason.Undecodable))
                        } else {
                            held = Held(value.value, entry.fetchedAtMillis, entry.invalidated, Origin.Disk, spec.schemaHash, true)
                            if (spec.local) runtime.lock.withLock { runCatchingStore { rememberLocal(runtime, setOf(slot.storageKey)) } }
                        }
                    }
                }
            }
            slot.state.update { if (it.held == null) it.copy(held = held, loaded = true, unreadable = unreadable) else it.copy(loaded = true) }
        }
    }

    private class Decoded<T>(val value: T)

    private fun <T> decode(serializer: KSerializer<T>, payload: ByteArray): Decoded<T>? = try {
        Decoded(json.decodeFromString(serializer, payload.decodeToString()))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun <R> runCatchingStore(block: suspend () -> R): R? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Starts the slot's fetch unless one is in flight (single-flight). */
    private suspend fun startFetch(runtime: Runtime, slot: Slot) {
        runtime.lock.withLock {
            if (!runtime.alive || slot.inflight?.isActive == true) return
            val fetcher = slot.fetcher ?: return
            val spec = slot.spec ?: return
            slot.state.update { it.copy(refreshing = true) }
            slot.inflight = runtime.scope.launch { runFetch(runtime, slot, spec, fetcher) }
        }
    }

    private suspend fun runFetch(
        runtime: Runtime,
        slot: Slot,
        spec: QuerySpec<*>,
        fetcher: suspend () -> StapelResult<Any?, StapelError>,
    ) {
        val started = now()
        val person = user.value
        val result = try {
            fetcher().let { if (endedWithAnotherSession(it, runtime, person) && watched(runtime, slot)) (slot.fetcher ?: fetcher)() else it }
        } catch (e: CancellationException) {
            slot.state.update { it.copy(refreshing = false) }
            throw e
        } catch (e: Exception) {
            StapelResult.Err(TransportFailure.Unexpected(e.message ?: e::class.simpleName ?: "fetch threw"))
        }
        config.observer.onEvent(CacheEvent.Fetch(spec.key, now() - started, (result as? StapelResult.Err)?.error))
        if (!runtime.alive) return
        when (result) {
            is StapelResult.Ok -> {
                @Suppress("UNCHECKED_CAST")
                val persisted = persist(runtime, slot, spec as QuerySpec<Any?>, result.value, now())
                slot.state.update {
                    it.copy(
                        held = Held(result.value, now(), false, Origin.Network, spec.schemaHash, persisted),
                        refreshing = false,
                        refreshError = null,
                        failure = null,
                        completedFetches = it.completedFetches + 1,
                    )
                }
            }
            is StapelResult.Err -> slot.state.update {
                if (it.held != null) {
                    it.copy(refreshing = false, refreshError = result.error, completedFetches = it.completedFetches + 1)
                } else {
                    it.copy(refreshing = false, failure = result.error, completedFetches = it.completedFetches + 1)
                }
            }
        }
    }

    /**
     * Whether a read of what everybody shares ended only because the session it was begun under did: [person] was here then,
     * and somebody else, or nobody, is now. It is begun anew, once, for whoever watches; a person's own entry never is.
     */
    private fun endedWithAnotherSession(result: StapelResult<Any?, StapelError>, runtime: Runtime, person: Target): Boolean =
        runtime.partition == PartitionId.App && person is Target.Live && user.value !== person &&
            (result as? StapelResult.Err)?.error?.transportFailureOrNull() is TransportFailure.Unauthenticated

    private suspend fun watched(runtime: Runtime, slot: Slot): Boolean = runtime.lock.withLock { runtime.alive && slot.observers > 0 }

    /** Write-through to the partition's store; returns whether the value is stored. */
    private suspend fun <T> persist(runtime: Runtime, slot: Slot, spec: QuerySpec<T>, value: T, at: Long): Boolean {
        val store = runtime.stores?.entries ?: return false
        if (spec.persistence != Persistence.Durable) return false
        val bytes = json.encodeToString(spec.serializer, value).encodeToByteArray()
        if (bytes.size > config.maxEntryBytes) {
            runCatchingStore { store.delete(slot.storageKey) }
            config.observer.onEvent(CacheEvent.NotPersisted(spec.key, NotPersistedReason.TooLarge))
            return false
        }
        val entry = StoredEntry(slot.storageKey, spec.key.namespace, bytes, spec.schemaHash, at, invalidated = false)
        val ok = runtime.lock.withLock {
            runtime.alive && runCatchingStore {
                // Named first: an entry that is stored is always known as local.
                if (spec.local) rememberLocal(runtime, setOf(slot.storageKey))
                store.put(entry)
                if (spec.local) {
                    // Under the lock, so that a copy made after this write has it, and one made before says so.
                    slot.state.update { it.copy(held = Held(value, at, false, Origin.Network, spec.schemaHash, true), loaded = true) }
                    check(!runtime.copied) { "the partition was given up" }
                }
            } != null
        }
        if (!ok && runtime.alive) config.observer.onEvent(CacheEvent.NotPersisted(spec.key, NotPersistedReason.StoreError))
        return ok
    }

    override suspend fun <T, E : StapelError> get(
        spec: QuerySpec<T>,
        options: ReadOptions,
        fetch: suspend () -> StapelResult<T, E>,
    ): StapelResult<T, StapelError> = observe(spec, options, fetch).firstSettled()

    override suspend fun <T> peek(spec: QuerySpec<T>): Resource.Ready<T>? = runtimeFor(spec)?.let { peekIn(it, spec) }

    override suspend fun <T> write(spec: QuerySpec<T>, value: T) {
        runtimeFor(spec, wait = true)?.let { writeIn(it, spec, value) }
    }

    override suspend fun <T> update(spec: QuerySpec<T>, transform: (T) -> T): Boolean =
        runtimeFor(spec, wait = true)?.let { updateIn(it, spec, transform) } == true

    override suspend fun <T> bind(spec: QuerySpec<T>): BoundEntry<T> {
        val runtime = runtimeFor(spec, wait = true)
        return object : BoundEntry<T> {
            override val accountId: String? get() = runtime?.accountId

            override val isOpen: Boolean get() = runtime?.alive == true

            override suspend fun peek(): Resource.Ready<T>? = runtime?.takeIf { it.alive }?.let { peekIn(it, spec) }

            override suspend fun write(value: T): Boolean = runtime?.takeIf { it.alive }?.let { writeIn(it, spec, value) } == true

            override suspend fun update(transform: (T) -> T): Boolean =
                runtime?.takeIf { it.alive }?.let { updateIn(it, spec, transform) } == true
        }
    }

    private suspend fun <T> peekIn(runtime: Runtime, spec: QuerySpec<T>): Resource.Ready<T>? {
        val slot = runtime.slot(spec.key)
        load(runtime, slot, spec)
        if (!runtime.alive) return null
        @Suppress("UNCHECKED_CAST")
        return render(slot.state.value.copy(refreshing = false), spec, spec.policy, null) as? Resource.Ready<T>
    }

    /** Whether [runtime] was still open when the value was taken. */
    private suspend fun <T> writeIn(runtime: Runtime, spec: QuerySpec<T>, value: T): Boolean {
        val slot = runtime.slot(spec.key)
        if (spec.local) runtime.local(slot, spec)
        val at = now()
        val persisted = persist(runtime, slot, spec, value, at)
        // A write that was running when the partition closed is on disk.
        if (!runtime.alive) return persisted
        slot.state.update {
            it.copy(
                held = Held(value, at, false, Origin.Network, spec.schemaHash, persisted),
                loaded = true,
                refreshError = null,
                failure = null,
            )
        }
        return true
    }

    private suspend fun <T> updateIn(runtime: Runtime, spec: QuerySpec<T>, transform: (T) -> T): Boolean {
        val slot = runtime.slot(spec.key)
        load(runtime, slot, spec)
        val held = slot.state.value.held?.takeIf { it.schemaHash == spec.schemaHash } ?: return false
        @Suppress("UNCHECKED_CAST")
        return writeIn(runtime, spec, transform(held.value as T))
    }

    override suspend fun invalidate(pattern: KeyPattern, refetch: Refetch): Int {
        var matched = 0
        for (runtime in liveRuntimes()) {
            val slots = runtime.lock.withLock { runtime.slots.values.filter { pattern.matches(it.key) } }
            matched += runtime.stores?.entries?.let { store ->
                runCatchingStore { storeInvalidate(store, pattern) }
            } ?: 0
            for (slot in slots) {
                var memoryOnly = false
                slot.state.update { state ->
                    val held = state.held ?: return@update state
                    memoryOnly = !held.persisted
                    state.copy(held = held.invalidate())
                }
                if (memoryOnly) matched++
                if (refetch == Refetch.Active && slot.observers > 0) startFetch(runtime, slot)
            }
            matched += invalidateRevisions(runtime, pattern, refetch)
        }
        config.observer.onEvent(CacheEvent.Invalidated(pattern, matched))
        return matched
    }

    override suspend fun remove(pattern: KeyPattern): Int {
        var removed = 0
        for (runtime in liveRuntimes()) {
            val slots = runtime.lock.withLock { runtime.slots.values.filter { pattern.matches(it.key) } }
            removed += runtime.stores?.entries?.let { store ->
                runCatchingStore { storeDelete(store, pattern) }
            } ?: 0
            for (slot in slots) {
                var memoryOnly = false
                slot.state.update { state ->
                    memoryOnly = state.held?.persisted == false
                    state.copy(held = null)
                }
                if (memoryOnly) removed++
                if (slot.observers > 0) startFetch(runtime, slot)
            }
            removed += removeRevisions(runtime, pattern)
        }
        return removed
    }

    private suspend fun storeInvalidate(store: CacheStore, pattern: KeyPattern): Int {
        val exact = pattern.exactKey ?: return store.markInvalidated(pattern.storagePrefix)
        val entry = store.get(exact.storageKey) ?: return 0
        store.put(entry.withInvalidated(true))
        return 1
    }

    private suspend fun storeDelete(store: CacheStore, pattern: KeyPattern): Int {
        val exact = pattern.exactKey ?: return store.deletePrefix(pattern.storagePrefix)
        if (store.get(exact.storageKey) == null) return 0
        store.delete(exact.storageKey)
        return 1
    }

    // ---------------------------------------------------------------- revision collections

    override fun <T, E : StapelError> revisioned(
        spec: RevisionSpec<T>,
        fetch: suspend (RevisionRequest) -> StapelResult<RevisionPage<T>, E>,
    ): RevisionCollection<T> = RevisionCollectionImpl(this, spec, fetch)

    internal fun liveRuntimesForRevisions(): List<Runtime> = liveRuntimes()

    /** The runtime holding [key], waiting for the account (and its workspace) when user-scoped. */
    internal suspend fun awaitRuntime(key: CacheKey, local: Boolean = false): Runtime = when (key.scope) {
        CacheScope.App -> ensureApp()
        CacheScope.User -> (userTarget(key, local).first { it is Target.Live } as Target.Live).runtime
    }

    private suspend fun invalidateRevisions(runtime: Runtime, pattern: KeyPattern, refetch: Refetch): Int {
        val stored = runtime.stores?.lists?.let { lists ->
            runCatchingStore {
                val exact = pattern.exactKey
                if (exact == null) lists.markInvalidated(pattern.storagePrefix)
                else lists.head(exact.storageKey)?.let { lists.merge(it.withInvalidated(true), emptyList(), emptyList()); 1 } ?: 0
            }
        } ?: 0
        val holders = runtime.lock.withLock { runtime.revisions.values.filter { pattern.matches(it.key) } }
        var memoryOnly = 0
        for (holder in holders) {
            var had = false
            holder.state.update { if (it.rows == null) it else it.copy(invalidated = true).also { had = true } }
            if (had && runtime.stores?.lists == null) memoryOnly++
            if (refetch == Refetch.Active && holder.observers > 0) holder.launchSync(runtime)
        }
        return stored + memoryOnly
    }

    private suspend fun removeRevisions(runtime: Runtime, pattern: KeyPattern): Int {
        val stored = runtime.stores?.lists?.let { lists ->
            runCatchingStore {
                val exact = pattern.exactKey
                if (exact == null) lists.deletePrefix(pattern.storagePrefix)
                else (if (lists.head(exact.storageKey) != null) 1 else 0).also { lists.delete(exact.storageKey) }
            }
        } ?: 0
        val holders = runtime.lock.withLock { runtime.revisions.values.filter { pattern.matches(it.key) } }
        var memoryOnly = 0
        for (holder in holders) {
            var had = false
            holder.state.update { if (it.rows == null) it else RevisionState(loaded = true).also { had = true } }
            if (had && runtime.stores?.lists == null) memoryOnly++
            if (holder.observers > 0) holder.launchSync(runtime)
        }
        return stored + memoryOnly
    }

    internal suspend fun <R> storeCall(block: suspend () -> R): R? = runCatchingStore(block)
}

private const val INDEX_NAMESPACE = "stapel.cache"

/** What a store that has no entry answered, told apart from one that failed. */
private val ABSENT = StoredEntry("", "", byteArrayOf(), "", 0, false)

/** How long a wipe that keeps `local` entries waits for a write that is running, and then for the copy. */
private val WRITE_PATIENCE = 250.milliseconds
private val COPY_PATIENCE = 2.seconds

private val LOCAL_KEYS = SetSerializer(String.serializer())

/** The entry naming a partition's `local` entries by storage key. No brick has its namespace. */
private const val LOCAL_INDEX = "$INDEX_NAMESPACE${KEY_SEPARATOR}local$KEY_SEPARATOR"
