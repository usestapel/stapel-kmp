package stapel.workspaces

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import stapel.cache.ManagedStapelCache
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WipeTarget
import stapel.cache.WorkspacePartitions
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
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
import stapel.wire.CacheKey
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
import stapel.workspaces.internal.WorkspaceWire
import stapel.workspaces.internal.WorkspacesEngine
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.WorkspaceChange
import stapel.workspaces.model.WorkspaceRefusal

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
    val session = MutableStateFlow<SessionState>(SessionState.Initializing)
    private val logoutHooks = mutableListOf<LogoutHook>()
    val wire = WorkspaceWire()
    val workspaces: StapelWorkspaces = WorkspacesEngine(
        WorkspacesApiClient(transport), cache, wire, session,
        { hook -> logoutHooks += hook; AutoCloseable { logoutHooks -= hook } },
        scope.backgroundScope, NoopLogger,
    )
    val context = PresenterContext(scope.backgroundScope)
    val changes = mutableListOf<WorkspaceChange>().also { seen -> scope.backgroundScope.launch { workspaces.changes.collect { seen += it } } }

    fun answer() = WorkspaceListResponse(rows, isGuest = false, defaultWorkspaceId = default, preferredWorkspaceId = preferred.orEmpty(), canCreateWorkspace = canCreate)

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

    fun refuse(id: String, kind: WorkspaceRefusal) {
        wire.refusals.trySend(Refused(id, kind))
        settle()
    }

    /** The active workspace's id, or the name of the state. */
    val activeId: String
        get() = when (val s = workspaces.active.value) {
            is ActiveWorkspaceState.Active -> s.workspace.id
            else -> s.toString().substringBefore('(')
        }

    /** What another brick shows while it observes its own data: the answer names the workspace the request carried. */
    fun otherBrick(): List<String> {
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
        fun memoryCache(scope: TestScope): ManagedStapelCache = StapelCache(
            StapelCacheConfig(
                json = WireJson, scope = scope.backgroundScope, clock = scope.virtualTimeClock(), workspaces = WorkspacePartitions(setOf("workspaces")),
            ),
        )
    }
}
