package stapel.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Origin
import stapel.result.state.Resource
import stapel.runtime.NetworkStatus
import stapel.wire.CacheKey
import stapel.wire.CacheScope
import stapel.wire.KeyPattern
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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
    var localKeys: Set<String>? = null

    @Volatile
    var alive = true

    /** Scope of the keys this partition holds. */
    val cacheScope: CacheScope get() = if (partition == PartitionId.App) CacheScope.App else CacheScope.User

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

    /** Where workspace data goes: a workspace's own runtime ([ownWorkspace]) or, signed out, [user]'s. */
    private val workspace = MutableStateFlow<Target>(Target.Waiting)
    private var ownWorkspace: Runtime? = null
    private var ownScope: Pair<String?, WorkspaceScope>? = null

    /** The last [setWorkspace]: the account it speaks for and the scope. */
    private var wantedWorkspace: Pair<String?, WorkspaceScope>? = null
    private val hooks = mutableListOf<WipeHook>()
    private val hooksLock = Mutex()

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

    private suspend fun ensureApp(): Runtime = adminLock.withLock {
        (app.value as? Target.Live)?.runtime ?: openRuntime(PartitionId.App).also { app.value = Target.Live(it) }
    }

    private suspend fun openRuntime(partition: PartitionId?, account: String? = null): Runtime =
        Runtime(partition, partition?.let { factory.open(it) }, config.scope, account)

    /** Held partitions this process filled: a store that forgets on close is kept open until its account is back. */
    private val heldStores = mutableMapOf<PartitionId, PartitionStores>()

    /** Sets [runtime]'s `local` entries aside for [account]. [runtime] is closed to writes and its stores still open. */
    private suspend fun hold(account: String, runtime: Runtime) {
        val stores = runtime.stores ?: return
        // Memory first: it is newer than the store, which another process may have wiped meanwhile.
        val inMemory = runtime.lock.withLock { runtime.slots.values.toList() }.mapNotNull { slot ->
            val spec = slot.spec?.takeIf { it.local } ?: return@mapNotNull null
            slot.state.value.held?.takeIf { it.schemaHash == spec.schemaHash }?.let { encode(slot.storageKey, spec, it) }
        }.associateBy { it.storageKey }
        val stored = runtime.lock.withLock { localKeysOf(runtime) }.filter { it !in inMemory }
            .mapNotNull { key -> runCatchingStore { stores.entries.get(key) } }
        val entries = inMemory.values + stored
        if (entries.isEmpty()) return
        val partition = PartitionId.held(account)
        val target = heldStores[partition] ?: factory.open(partition).also { heldStores[partition] = it }
        entries.forEach { target.entries.put(it) }
        if (factory.durable) heldStores.remove(partition)?.close?.invoke()
    }

    /** Puts what was held for [account] back into its partition, then drops the held copy. */
    private suspend fun release(account: String, runtime: Runtime) {
        val own = runtime.stores ?: return
        val partition = PartitionId.held(account)
        if (partition !in heldStores && runCatchingStore { partition in factory.listPartitions() } != true) return
        val done = runCatchingStore {
            val from = heldStores[partition] ?: factory.open(partition).also { heldStores[partition] = it }
            val entries = from.entries.keys("").mapNotNull { from.entries.get(it) }
            // What the partition already has is newer: a release cut off half way is finished, never repeated over it.
            for (entry in entries) if (own.entries.get(entry.storageKey) == null) own.entries.put(entry)
            runtime.lock.withLock { rememberLocal(runtime, entries.mapTo(mutableSetOf()) { it.storageKey }) }
        } != null
        if (!done) return
        heldStores.remove(partition)?.let { runCatchingStore { it.close() } }
        runCatchingStore { factory.destroy(partition) }
    }

    private fun encode(storageKey: String, spec: QuerySpec<*>, held: Held): StoredEntry {
        @Suppress("UNCHECKED_CAST")
        val bytes = json.encodeToString(spec.serializer as KSerializer<Any?>, held.value).encodeToByteArray()
        return StoredEntry(storageKey, spec.key.namespace, bytes, spec.schemaHash, held.fetchedAt, held.invalidated)
    }

    /** The stored `local` keys of [runtime]. Under its lock. */
    private suspend fun localKeysOf(runtime: Runtime): Set<String> = runtime.localKeys ?: run {
        val index = runCatchingStore { runtime.stores?.entries?.get(LOCAL_INDEX) }
        index?.let { decode(LOCAL_KEYS, it.payload) }?.value.orEmpty().also { runtime.localKeys = it }
    }

    /** Adds [keys] to the stored index of `local` entries. Under the runtime's lock. */
    private suspend fun rememberLocal(runtime: Runtime, keys: Set<String>) {
        val known = localKeysOf(runtime)
        if (known.containsAll(keys)) return
        val all = known + keys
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

    private suspend fun shutDown(runtime: Runtime, holdFor: String? = null) {
        runtime.lock.withLock { runtime.alive = false }
        runtime.scope.cancel()
        if (holdFor != null) hold(holdFor, runtime)
        runtime.stores?.close?.invoke()
    }

    override suspend fun setAccount(accountId: String?): Unit = adminLock.withLock {
        val current = user.value
        if (current is Target.Live && this.accountId == accountId) return@withLock
        if (current is Target.Live) shutDown(current.runtime)
        this.accountId = accountId
        val opened = openRuntime(accountId?.let { PartitionId.account(it) }, accountId)
        if (accountId != null) release(accountId, opened)
        user.value = Target.Live(opened)
        followWorkspace()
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
                val opened = openRuntime(if (account != null && scope != null) PartitionId.workspace(account, scope.workspaceId) else null, account)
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
        val count = adminLock.withLock {
            // What is open closes first: a store that fails to list or delete never leaves a wiped session readable.
            val open = listOfNotNull((user.value as? Target.Live)?.runtime, ownWorkspace, (app.value as? Target.Live)?.runtime)
                .filter { runtime -> runtime.partition?.let { target.covers(it) } == true }
            for (runtime in open) {
                when (runtime) {
                    ownWorkspace -> wantedWorkspace = null
                    (user.value as? Target.Live)?.runtime -> {
                        user.value = Target.Live(openRuntime(null))
                        accountId = null
                        try {
                            shutDown(runtime, holdFor = (target as? WipeTarget.Account)?.takeIf { it.keepLocal }?.accountId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // The store refused the copy: what was unsent is lost, the wipe is not.
                            runCatchingStore { runtime.stores?.close?.invoke() }
                        }
                    }
                    else -> {
                        app.value = Target.Waiting
                        shutDown(runtime)
                    }
                }
            }
            if (target is WipeTarget.Account && target.keepLocal) {
                val own = PartitionId.account(target.accountId)
                // Not open here (left by another process): held all the same.
                if (open.none { it.partition == own }) {
                    runCatchingStore { if (own in factory.listPartitions()) shutDown(openRuntime(own, target.accountId), holdFor = target.accountId) }
                }
            }
            followWorkspace()
            val existing = factory.listPartitions().filter { target.covers(it) }.toSet()
            if (target !is WipeTarget.Account || !target.keepLocal) {
                heldStores.keys.filter { target.covers(it) }.forEach { held -> runCatchingStore { heldStores.remove(held)?.close?.invoke() } }
            }
            val named = if (target is WipeTarget.Account) listOf(PartitionId.account(target.accountId)) else emptyList()
            val partitions = existing + open.mapNotNull { it.partition } + named
            if (target is WipeTarget.Workspaces && partitions.isEmpty() && !hooksOwed) return WipeReport(0)
            partitions.forEach { factory.destroy(it) }
            hooksOwed = true
            existing.size
        }
        hooksLock.withLock { hooks.toList() }.forEach { it.onWipe(target) }
        hooksOwed = false
        config.observer.onEvent(CacheEvent.Wiped(target, count))
        return WipeReport(count)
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
        liveRuntimes().forEach { shutDown(it) }
        heldStores.values.forEach { it.close() }
        heldStores.clear()
        user.value = Target.Waiting
        workspace.value = Target.Waiting
        ownWorkspace = null
        ownScope = null
        app.value = Target.Waiting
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
            if (spec.local) slot.spec = slot.spec ?: spec
            if (slot.state.value.loaded) return
            val store = runtime.stores?.entries
            var held: Held? = null
            if (store != null && spec.persistence == Persistence.Durable) {
                val entry = runCatchingStore { store.get(slot.storageKey) }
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
            slot.state.update { if (it.held == null) it.copy(held = held, loaded = true) else it.copy(loaded = true) }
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
        val result = try {
            fetcher()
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
        @Suppress("UNCHECKED_CAST")
        return render(slot.state.value.copy(refreshing = false), spec, spec.policy, null) as? Resource.Ready<T>
    }

    /** Whether [runtime] was still open when the value was taken. */
    private suspend fun <T> writeIn(runtime: Runtime, spec: QuerySpec<T>, value: T): Boolean {
        val slot = runtime.slot(spec.key)
        if (spec.local) slot.spec = slot.spec ?: spec
        val at = now()
        val persisted = persist(runtime, slot, spec, value, at)
        if (!runtime.alive) return false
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

private val LOCAL_KEYS = SetSerializer(String.serializer())

/** The entry naming a partition's `local` entries by storage key. No brick has its namespace. */
private const val LOCAL_INDEX = "$INDEX_NAMESPACE${KEY_SEPARATOR}local$KEY_SEPARATOR"
