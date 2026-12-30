package stapel.workspaces

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import stapel.cache.CacheStoreFactory
import stapel.cache.ManagedStapelCache
import stapel.cache.MemoryCacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.PartitionStores
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WipeTarget
import stapel.cache.WorkspacePartitions
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.runtime.NoopLogger
import stapel.session.LogoutHook
import stapel.session.SessionEnd
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.CacheKey
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.wire.WireJson
import stapel.workspaces.api.WorkspacesApiClient
import stapel.workspaces.api.WorkspacesOperations
import stapel.workspaces.api.model.AccessResponse
import stapel.workspaces.api.model.AccessStateResponse
import stapel.workspaces.api.model.PreferredWorkspaceRequest
import stapel.workspaces.api.model.PreferredWorkspaceResponse
import stapel.workspaces.api.model.WorkspaceCreateRequest
import stapel.workspaces.api.model.WorkspaceListResponse
import stapel.workspaces.api.model.WorkspaceResponse
import stapel.workspaces.internal.Refused
import stapel.workspaces.internal.Visit
import stapel.workspaces.internal.WorkspaceWire
import stapel.workspaces.internal.WorkspacesEngine
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.WorkspaceChange
import stapel.workspaces.model.WorkspaceRefusal
import kotlinx.coroutines.currentCoroutineContext
import stapel.wire.CallAccount

/** Operation ids used by the tests. */
internal object Ops {
    val LIST: String = WorkspacesOperations.retrieve.id
    val PREFER: String = WorkspacesOperations.updateMePreferredWorkspace.id
    val CREATE: String = WorkspacesOperations.create.id
    val ACCESS: String = WorkspacesOperations.getMeAccess.id
}

internal fun row(id: String, created: String = "2026-01-01T00:00:00Z", role: String? = "member", capabilities: List<String> = emptyList()): WorkspaceResponse =
    WorkspaceResponse(
        id = id, name = "Space $id", slug = id, type = "team", ownerId = "owner", settings = JsonObject(emptyMap()), storageUsedBytes = 0,
        storageLimitBytes = 0, memberCount = 2, myRole = role, createdAt = created, updatedAt = created, myCapabilities = capabilities,
    )

internal fun refusal(code: String, status: Int, params: Map<String, String> = emptyMap()): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(params), serverText = code))

/** The library over a scripted server, a memory cache and a session the test moves. */
internal class Fixture(private val scope: TestScope, val cache: ManagedStapelCache = memoryCache(scope)) {
    /** The server: whose workspaces, and the choice kept there. */
    var rows: List<WorkspaceResponse> = listOf(row("a"), row("b"), row("c"))
    var preferred: String? = null
    var default: String? = null
    var canCreate = false
    var guest = false

    val transport = FakeApiTransport().apply {
        on(Ops.LIST) { FakeAnswer.Value(answer()) }
        on(Ops.PREFER) { call ->
            preferred = (call.body as PreferredWorkspaceRequest).workspaceId
            FakeAnswer.Value(PreferredWorkspaceResponse(preferred))
        }
        on(Ops.CREATE) { call ->
            val made = row("new").copy(name = (call.body as WorkspaceCreateRequest).name)
            rows = rows + made
            FakeAnswer.Value(made)
        }
        on(Ops.ACCESS) { FakeAnswer.Value(AccessResponse(isGuest = false, workspaces = listOf(AccessStateResponse("x", "Space x", "suspended")))) }
    }
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

    /** From now on the server does what [operation] asks at once, and its answers arrive when the returned gate opens. */
    fun hold(operation: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates[operation] = it }

    /** New calls of [operation] are answered at once again. */
    fun letThrough(operation: String) {
        gates.remove(operation)
    }

    /** Every call and the account it is bound to; null = whoever is signed in. */
    val sentAs = mutableListOf<Pair<String, String?>>()

    private val slow = object : ApiTransport by transport {
        override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
            sentAs += spec.id to currentCoroutineContext()[CallAccount]?.id
            val gate = gates[spec.id]
            return transport.execute(spec, call).also { gate?.await() }
        }
    }
    val session = MutableStateFlow<SessionState>(SessionState.Initializing)
    private val logoutHooks = mutableListOf<LogoutHook>()
    val wire = WorkspaceWire()
    val workspaces: StapelWorkspaces = WorkspacesEngine(
        WorkspacesApiClient(slow), cache, wire, session,
        { hook -> logoutHooks += hook; AutoCloseable { logoutHooks -= hook } },
        scope.backgroundScope, NoopLogger,
    )
    val context = PresenterContext(scope.backgroundScope)
    val changes = mutableListOf<WorkspaceChange>().also { seen -> scope.backgroundScope.launch { workspaces.changes.collect { seen += it } } }

    fun answer() = WorkspaceListResponse(rows, isGuest = guest, defaultWorkspaceId = default, preferredWorkspaceId = preferred.orEmpty(), canCreateWorkspace = canCreate)

    fun count(operationId: String): Int = transport.calls.count { it.first == operationId }

    fun settle() = scope.testScheduler.runCurrent()

    /** A sign-in as the app sees it: the session publishes, the cache follows. */
    suspend fun signIn(account: String = "me", generation: Long = 1) {
        session.value = SessionState.Authenticated(generation, account)
        cache.setAccount(account)
        settle()
    }

    /** A session's end: the hooks and the cache's wipe, then the state. */
    suspend fun signOut(account: String = "me", cause: SessionEnd = SessionEnd.Logout) {
        logoutHooks.toList().forEach { it.onSessionEnd(cause) }
        cache.wipe(WipeTarget.Account(account))
        cache.setAccount(null)
        session.value = SessionState.Unauthenticated(cause)
        settle()
    }

    /** An answer refusing [id] to a request made in [visit], at [address]. */
    fun refuse(id: String, kind: WorkspaceRefusal, visit: Visit = wire.visit, address: String = "", certain: Boolean = true) {
        wire.refusals.trySend(Refused(id, kind, visit, address, certain))
        settle()
    }

    /** The active workspace's id, or the name of the state. */
    val activeId: String
        get() = when (val s = workspaces.active.value) {
            is ActiveWorkspaceState.Active -> s.workspace.id
            else -> s.toString().substringBefore('(')
        }

    /** What another brick shows while it observes its own data: the answer names the workspace the request carried. */
    fun otherBrick(): MutableList<String> {
        val shown = mutableListOf<String>()
        val spec = QuerySpec(CacheKey.of("tasks", "list"), String.serializer(), "h1")
        scope.backgroundScope.launch {
            cache.observe(spec) { StapelResult.Ok("tasks-of-${wire.current()}") as StapelResult<String, TransportFailure> }.collect {
                shown += when (it) {
                    Resource.Loading -> "loading"
                    is Resource.Ready -> it.data
                    is Resource.Failed -> "failed"
                }
            }
        }
        settle()
        return shown
    }

    companion object {
        fun memoryCache(scope: TestScope, stores: CacheStoreFactory = MemoryCacheStoreFactory()): ManagedStapelCache = StapelCache(
            StapelCacheConfig(
                json = WireJson, scope = scope.backgroundScope, clock = scope.virtualTimeClock(), storeFactory = stores,
                workspaces = WorkspacePartitions(setOf("workspaces")),
            ),
        )
    }
}

/** Storage that outlives its cache, as files do a restart, and does what a test says before each step. */
internal class KeptStores : CacheStoreFactory {
    private val inner = MemoryCacheStoreFactory()
    private val kept = mutableMapOf<PartitionId, PartitionStores>()

    var onOpen: suspend (PartitionId) -> Unit = {}
    var onDestroy: suspend (PartitionId) -> Unit = {}

    override val durable: Boolean get() = true

    override suspend fun open(partition: PartitionId): PartitionStores {
        onOpen(partition)
        val stores = kept.getOrPut(partition) { inner.open(partition) }
        return PartitionStores(stores.entries, stores.lists) {}
    }

    override suspend fun destroy(partition: PartitionId) {
        onDestroy(partition)
        kept.remove(partition)
        inner.destroy(partition)
    }

    override suspend fun listPartitions(): List<PartitionId> = kept.keys.toList()

    /** Which of the workspaces [ids] of "me" have data here. */
    fun workspaces(vararg ids: String = arrayOf("a", "b", "c", "new")): List<String> = ids.filter { PartitionId.workspace("me", it) in kept }
}
