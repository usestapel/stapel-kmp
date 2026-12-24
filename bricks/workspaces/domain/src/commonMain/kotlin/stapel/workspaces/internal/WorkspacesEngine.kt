package stapel.workspaces.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.cache.ManagedStapelCache
import stapel.cache.WipeTarget
import stapel.cache.WorkspaceScope
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelResult
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.runtime.StapelLogger
import stapel.runtime.warn
import stapel.session.LogoutHook
import stapel.session.SessionState
import stapel.wire.KeyPattern
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.WorkspaceLeaveHook
import stapel.workspaces.api.WorkspacesApi
import stapel.workspaces.api.WorkspacesInvalidation
import stapel.workspaces.api.WorkspacesKeys
import stapel.workspaces.api.WorkspacesOperations
import stapel.workspaces.api.error.WorkspacesApiError
import stapel.workspaces.api.model.PreferredWorkspaceRequest
import stapel.workspaces.api.model.WorkspaceCreateRequest
import stapel.workspaces.api.model.WorkspaceListResponse
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.LinkOutcome
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceAccess
import stapel.workspaces.model.WorkspaceChange
import stapel.workspaces.model.WorkspaceChangeReason
import stapel.workspaces.model.WorkspaceList
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.model.WorkspaceStanding

/**
 * [StapelWorkspaces] over the app's session and cache. Every field below is read and written under [state];
 * no request is made while it is held. [operations] keeps a person's own actions in their order.
 */
internal class WorkspacesEngine(
    override val api: WorkspacesApi,
    private val cache: ManagedStapelCache,
    private val wire: WorkspaceWire,
    private val session: StateFlow<SessionState>,
    registerLogoutHook: (LogoutHook) -> AutoCloseable,
    private val scope: CoroutineScope,
    private val logger: StapelLogger,
) : StapelWorkspaces, AutoCloseable {
    /** One session: a new sign-in is a new one even for the same account. */
    private data class Account(val generation: Long, val id: String?)

    private val state = Mutex()
    private val operations = Mutex()
    private var account: Account? = null
    private var listJob: Job? = null
    private var held: WorkspaceList? = null
    private var freshness: Freshness = Freshness.network(0)

    /** The workspace a link opened, or will once the list is known. */
    private var linked: String? = null
    private val refused = mutableMapOf<String, WorkspaceRefusal>()
    private var current: Workspace? = null

    /** Whether the cache is open for [current] (not while it asks for a second factor). */
    private var open = false

    /** Whether [current] was confirmed (by the server's list or by the person), so a later list does not move it. */
    private var confirmed = false

    private val activeState = MutableStateFlow<ActiveWorkspaceState>(ActiveWorkspaceState.Loading)
    private val listState = MutableStateFlow<Resource<WorkspaceList>>(Resource.Loading)
    private val accessState = MutableStateFlow<WorkspaceAccess?>(null)
    private val changeEvents = MutableSharedFlow<WorkspaceChange>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val hooks = MutableStateFlow<List<WorkspaceLeaveHook>>(emptyList())

    override val active: StateFlow<ActiveWorkspaceState> = activeState.asStateFlow()
    override val list: StateFlow<Resource<WorkspaceList>> = listState.asStateFlow()
    override val access: StateFlow<WorkspaceAccess?> = accessState.asStateFlow()
    override val changes: SharedFlow<WorkspaceChange> = changeEvents.asSharedFlow()

    private val logoutHook = registerLogoutHook(LogoutHook { endSession() })
    private val sessionJob = scope.launch { session.collect { follow(it) } }
    private val refusalJob = scope.launch { for (refusal in wire.refusals) onRefused(refusal) }

    // ---------------------------------------------------------------- session

    private suspend fun follow(next: SessionState) {
        val account = when (next) {
            // No verdict: a session may exist, and what is held stays.
            SessionState.Initializing, SessionState.Undetermined -> return
            is SessionState.Authenticated -> Account(next.generation, next.accountId)
            is SessionState.Anonymous -> Account(next.generation, next.accountId)
            is SessionState.Unauthenticated -> null
        }
        if (account == null) return endSession()
        exclusively {
            if (account == this.account) return@exclusively
            if (this.account != null) forget()
            this.account = account
            activeState.value = ActiveWorkspaceState.Loading
            cache.setWorkspace(account.id, WorkspaceScope.Pending)
            readList(account)
        }
    }

    private suspend fun endSession() {
        wire.id = null
        exclusively {
            if (account != null) forget()
            cache.setWorkspace(null, null)
            activeState.value = ActiveWorkspaceState.SignedOut
        }
    }

    /** Drops everything of the session that ended. The account's cache is the session binding's to wipe. */
    private fun forget() {
        listJob?.cancel()
        listJob = null
        account = null
        held = null
        linked = null
        refused.clear()
        val left = current?.id.takeIf { open }
        current = null
        open = false
        confirmed = false
        wire.id = null
        listState.value = Resource.Loading
        accessState.value = null
        if (left != null) changeEvents.tryEmit(WorkspaceChange(left, null, WorkspaceChangeReason.SessionEnded))
    }

    // ---------------------------------------------------------------- list

    private fun readList(account: Account) {
        listJob?.cancel()
        listJob = scope.launch {
            cache.observe(listSpec(account.id)) { api.retrieve() }.collect { onList(account, it) }
        }
    }

    private suspend fun onList(from: Account, read: Resource<WorkspaceListResponse>): Unit = exclusively {
        if (from != account) return@exclusively
        when (read) {
            Resource.Loading -> Unit
            is Resource.Failed -> if (held == null) {
                val error = WorkspacesError.of(read.error)
                listState.value = Resource.Failed(error)
                activeState.value = ActiveWorkspaceState.Failed(error)
            }
            is Resource.Ready -> {
                val seen = read.freshness
                hold(read.data.toDomain(), seen, settled = !seen.stale && !seen.refreshing && seen.refreshError == null)
            }
        }
    }

    /** Takes [list] as the person's workspaces; [settled] when it is the server's word and not the device's memory of it. */
    private suspend fun hold(list: WorkspaceList, seen: Freshness, settled: Boolean) {
        held = list
        freshness = seen
        if (settled) {
            // One that left the list and comes back starts clean.
            refused.keys.retainAll(list.items.mapTo(HashSet()) { it.id })
            if (linked != null && list.find(linked.orEmpty()) == null) linked = null
        }
        val here = current
        resolve(
            when {
                here == null -> WorkspaceChangeReason.Started
                list.find(here.id) == null -> WorkspaceChangeReason.AccessLost
                else -> WorkspaceChangeReason.ServerChoice
            },
        )
        if (settled) confirmed = true
    }

    private fun publishList() {
        listState.value = held?.let { Resource.Ready(it.copy(unavailable = refused.toMap()), freshness) } ?: return
    }

    // ---------------------------------------------------------------- the active workspace

    /** Moves to the workspace the rules name; stays when they name the current one. */
    private suspend fun resolve(reason: WorkspaceChangeReason) {
        val list = held ?: return
        val possible = list.items.filter { refused[it.id].let { r -> r == null || r == WorkspaceRefusal.SecondFactorRequired } }
        val link = possible.firstOrNull { it.id == linked }
        val target = link
            ?: possible.firstOrNull { confirmed && it.id == current?.id }
            ?: choose(list, possible.filter { it.id !in refused })
            ?: choose(list, possible)
        enter(target, if (link != null && link.id != current?.id) WorkspaceChangeReason.Link else reason)
    }

    private fun choose(list: WorkspaceList, from: List<Workspace>): Workspace? =
        from.firstOrNull { it.id == list.preferredId }
            ?: from.firstOrNull { it.id == list.defaultId }
            ?: from.minWithOrNull(compareBy({ it.createdAt }, { it.id }))

    /**
     * Makes [target] the active workspace. The order is the guarantee: old reads are cut off, requests name the
     * new workspace, the host closes what was open, the old workspace's data is deleted, and only then the new
     * one's cache opens and observers read into it.
     */
    private suspend fun enter(target: Workspace?, reason: WorkspaceChangeReason) {
        val opens = target != null && target.id !in refused
        val settledBefore = activeState.value.let { it !is ActiveWorkspaceState.Loading && it !is ActiveWorkspaceState.Failed }
        if (settledBefore && target?.id == current?.id && opens == open) {
            current = target
            publish()
            return
        }
        val accountId = account?.id
        val left = current?.id.takeIf { open }
        val change = WorkspaceChange(left, target?.id.takeIf { opens }, reason)
        cache.setWorkspace(accountId, WorkspaceScope.Pending)
        wire.id = target?.id
        if (left != null) leave(change)
        if (accountId != null) cache.wipe(WipeTarget.Workspaces(accountId, except = change.to))
        cache.setWorkspace(
            accountId,
            when {
                target == null -> WorkspaceScope.None
                opens -> WorkspaceScope.Of(target.id)
                else -> WorkspaceScope.Pending
            },
        )
        current = target
        open = opens
        publish()
        if (change.from != change.to) changeEvents.tryEmit(change)
    }

    private fun leave(change: WorkspaceChange) {
        for (hook in hooks.value) {
            try {
                hook.onLeave(change)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // A host's hook never keeps the person in a workspace they left.
                logger.warn(TAG, e) { "a leave hook failed" }
            }
        }
    }

    private fun publish() {
        val here = current
        publishList()
        accessState.value = here?.let { WorkspaceAccess(it.id, it.role, if (open) it.capabilities else emptySet(), admitted = open) }
        activeState.value = when {
            here == null -> ActiveWorkspaceState.None(held?.canCreate == true, held?.isGuest == true)
            open -> ActiveWorkspaceState.Active(here, fromLink = linked == here.id)
            else -> ActiveWorkspaceState.SecondFactorRequired(here)
        }
    }

    private suspend fun onRefused(refusal: Refused) {
        val accountId = exclusively {
            val here = current
            // A late answer about a workspace already left changes nothing.
            if (here == null || here.id != refusal.workspaceId || !open) return@exclusively null
            refused[here.id] = refusal.kind
            if (refusal.kind == WorkspaceRefusal.SecondFactorRequired) {
                confirmed = true
                enter(here, WorkspaceChangeReason.SecondFactorRequired)
                return@exclusively null
            }
            if (linked == here.id) linked = null
            resolve(WorkspaceChangeReason.AccessLost)
            account
        }
        if (accountId != null) cache.invalidate(LIST)
    }

    // ---------------------------------------------------------------- what a person does

    override suspend fun select(id: String): StapelResult<Workspace, WorkspacesError> = detached {
        operations.withLock {
            val (asker, chosen, preferred) = exclusively { Triple(account, held?.find(id), held?.preferredId) }
            if (asker == null || chosen == null) return@withLock StapelResult.Err(notFound(id))
            if (preferred != id) {
                val written = api.updateMePreferredWorkspace(PreferredWorkspaceRequest(id))
                if (written is StapelResult.Err) {
                    val error = WorkspacesError.of(written.error)
                    if (error.code.value == WorkspaceAccessPlugin.NOT_FOUND) cache.invalidate(LIST)
                    return@withLock StapelResult.Err(error)
                }
            }
            if (!settleOn(asker, chosen) { it.copy(preferredId = id) }) return@withLock StapelResult.Err(notFound(id))
            if (preferred != id) remember(asker, WorkspacesOperations.updateMePreferredWorkspace.id) { it.copy(preferredWorkspaceId = id) }
            StapelResult.Ok(chosen)
        }
    }

    override suspend fun create(name: String): StapelResult<Workspace, WorkspacesError> = detached {
        operations.withLock {
            val asker = exclusively { account }
            val row = when (val created = api.create(WorkspaceCreateRequest(name.trim()))) {
                is StapelResult.Err -> return@withLock StapelResult.Err(WorkspacesError.of(created.error))
                is StapelResult.Ok -> created.value
            }
            val made = row.toDomain()
            // The workspace exists whatever becomes of the preference, so the person is taken there either way.
            val kept = api.updateMePreferredWorkspace(PreferredWorkspaceRequest(made.id)) is StapelResult.Ok
            if (asker != null) {
                settleOn(asker, made) { list ->
                    list.copy(items = list.items.filter { it.id != made.id } + made, preferredId = if (kept) made.id else list.preferredId)
                }
                remember(asker, WorkspacesOperations.create.id) { list ->
                    list.copy(
                        workspaces = list.workspaces.orEmpty().filter { it.id != row.id } + row,
                        preferredWorkspaceId = if (kept) row.id else list.preferredWorkspaceId,
                    )
                }
            }
            StapelResult.Ok(made)
        }
    }

    /** The person's own pick: ends a link's override and an earlier refusal. False when the session is another by now. */
    private suspend fun settleOn(asker: Account, chosen: Workspace, edit: (WorkspaceList) -> WorkspaceList): Boolean = exclusively {
        val list = held
        if (account != asker || list == null) return@exclusively false
        linked = null
        refused.remove(chosen.id)
        held = edit(list)
        confirmed = true
        enter(chosen, WorkspaceChangeReason.Selected)
        true
    }

    /** Brings the held list to what the server just accepted, then reads it again as the cache plan says. */
    private suspend fun remember(asker: Account, operationId: String, edit: (WorkspaceListResponse) -> WorkspaceListResponse) {
        cache.update(listSpec(asker.id), edit)
        WorkspacesInvalidation.after(operationId).forEach { cache.invalidate(it) }
    }

    override suspend fun openFromLink(id: String): LinkOutcome = detached {
        exclusively { goTo(id) ?: run { linked = id; null } }?.let { return@detached LinkOutcome.Opened(it) }
        when (val known = active.first { it !is ActiveWorkspaceState.Loading }) {
            ActiveWorkspaceState.SignedOut -> LinkOutcome.SignedOut
            is ActiveWorkspaceState.Failed -> LinkOutcome.Failed(known.error)
            else -> exclusively { goTo(id) }?.let { LinkOutcome.Opened(it) } ?: lookUp(id)
        }
    }

    /** Goes to [id] for this window when it is listed. */
    private suspend fun goTo(id: String): Workspace? {
        val target = held?.find(id) ?: return null
        refused.remove(id)
        linked = id.takeIf { it != held?.preferredId }
        confirmed = true
        enter(target, WorkspaceChangeReason.Link)
        return target
    }

    /** The held list does not know [id]: asks the server once, and if it does not either, how the person stands with it. */
    private suspend fun lookUp(id: String): LinkOutcome = operations.withLock {
        val asker = exclusively { account } ?: return@withLock LinkOutcome.SignedOut
        val list = when (val read = api.retrieve()) {
            is StapelResult.Err -> return@withLock LinkOutcome.Failed(WorkspacesError.of(read.error))
            is StapelResult.Ok -> read.value
        }
        cache.write(listSpec(asker.id), list)
        val target = exclusively {
            if (account != asker) return@exclusively null
            linked = null
            hold(list.toDomain(), freshness, settled = true)
            goTo(id)
        }
        if (target != null) return@withLock LinkOutcome.Opened(target)
        val standing = (api.getMeAccess(id) as? StapelResult.Ok)?.value?.standingIn(id)
        LinkOutcome.NotAvailable(standing ?: WorkspaceStanding.Unknown)
    }

    override suspend fun refresh() {
        val again = exclusively {
            val here = account ?: return@exclusively false
            refused.clear()
            if (activeState.value is ActiveWorkspaceState.Failed) {
                activeState.value = ActiveWorkspaceState.Loading
                listState.value = Resource.Loading
            }
            resolve(WorkspaceChangeReason.Refreshed)
            // Nothing is kept for an account without an id, so there is nothing to mark stale.
            val restart = held == null || here.id == null
            if (restart) readList(here)
            !restart
        }
        if (again) cache.invalidate(LIST)
    }

    override fun onLeave(hook: WorkspaceLeaveHook): AutoCloseable {
        hooks.update { it + hook }
        return AutoCloseable { hooks.update { it - hook } }
    }

    /** Stops following the session. */
    override fun close() {
        logoutHook.close()
        sessionJob.cancel()
        refusalJob.cancel()
        listJob?.cancel()
    }

    /** A step begun is finished: a cancelled caller never leaves the app between two workspaces. */
    private suspend fun <T> exclusively(block: suspend () -> T): T = withContext(NonCancellable) { state.withLock { block() } }

    /** Runs [block] in the app's scope: closing the sheet that asked does not undo what was asked. */
    private suspend fun <T> detached(block: suspend () -> T): T = scope.async { block() }.await()

    private fun notFound(id: String): WorkspacesError = WorkspacesError.of(
        WorkspacesApiError.WorkspaceNotFound(ErrorEnvelope(ErrorCode(WorkspaceAccessPlugin.NOT_FOUND), 404, ErrorParams(mapOf("workspace_id" to id)))),
    )

    private companion object {
        const val TAG = "workspaces"
        val LIST: KeyPattern = WorkspacesKeys.retrieve().let { KeyPattern.of(it.namespace, *it.path.toTypedArray()) }
    }
}
