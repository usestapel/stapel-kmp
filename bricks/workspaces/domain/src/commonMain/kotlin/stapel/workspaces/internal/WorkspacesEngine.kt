package stapel.workspaces.internal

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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.cache.BoundEntry
import stapel.cache.ManagedStapelCache
import stapel.cache.WipeTarget
import stapel.cache.WorkspaceScope
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.runtime.StapelLogger
import stapel.runtime.warn
import stapel.session.LogoutHook
import stapel.session.SessionState
import stapel.wire.CallAccount
import stapel.wire.KeyPattern
import stapel.workspaces.MEMBERSHIP_SUSPENDED
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.WORKSPACE_NOT_FOUND
import stapel.workspaces.WorkspaceLeaveHook
import stapel.workspaces.api.WorkspacesApi
import stapel.workspaces.api.WorkspacesInvalidation
import stapel.workspaces.api.WorkspacesKeys
import stapel.workspaces.api.WorkspacesOperations
import stapel.workspaces.api.error.RetrieveError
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
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext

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

    /** A link's workspace and its place among what the person [asked] for. */
    private class Awaited(val id: String, val turn: Long)

    /** The server's last list, the number of [edits] it was asked after and the session [asker] it was given to. */
    private class Answer(val list: WorkspaceListResponse, val edits: Int, val asker: Account?)

    private val state = Mutex()
    private val operations = Mutex()

    /** Set under [state]; read without it only to see whether a session is another one. */
    @Volatile
    private var account: Account? = null

    /** The wire's number of [account]'s session: only its moves reach the wire. */
    private var wireSession = 0
    private var listJob: Job? = null
    private var held: WorkspaceList? = null
    private var freshness: Freshness = Freshness.network(0)

    /** The workspace a link opened in this window. */
    private var linked: String? = null

    /** The workspace a link asked for while no list is held; entered when one that has it comes. */
    private var awaited: Awaited? = null

    /** How many times the person asked to be somewhere, and which of these the app followed last: a slower, earlier one never undoes a later one. */
    private var asked = 0L
    private var followed = 0L

    /** Changes of the list the server accepted from this device. An answer asked for before the last one is out of date. */
    @Volatile
    private var edits = 0
    @Volatile
    private var answered: Answer? = null
    private val refused = mutableMapOf<String, WorkspaceRefusal>()

    /** Workspaces that suspended the person and left the server's list for it: still shown, with the reason. */
    private val suspended = linkedMapOf<String, Workspace>()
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
    private val sessionJob = scope.launch { session.collect { guarded("following the session") { follow(it) } } }
    private val refusalJob = scope.launch { for (refusal in wire.refusals) guarded("leaving a workspace that refused") { onRefused(refusal) } }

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
        // Another session took this one's place: nothing of it goes out under the old workspace while a move is still under way.
        if (account != this.account) wire.end()
        exclusively {
            if (account == this.account) return@exclusively
            if (this.account != null) forget()
            this.account = account
            wireSession = wire.end()
            activeState.value = ActiveWorkspaceState.Loading
            guarded("closing the last workspace's data") { cache.setWorkspace(account.id, WorkspaceScope.Pending) }
            readList(account)
        }
    }

    private suspend fun endSession() {
        wire.end()
        exclusively {
            wire.end()
            if (account != null) forget()
            guarded("closing the workspace's data") { cache.setWorkspace(null, null) }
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
        awaited = null
        edits = 0
        answered = null
        refused.clear()
        suspended.clear()
        val left = current?.id.takeIf { open }
        current = null
        open = false
        confirmed = false
        listState.value = Resource.Loading
        accessState.value = null
        if (left != null) changeEvents.tryEmit(WorkspaceChange(left, null, WorkspaceChangeReason.SessionEnded))
    }

    // ---------------------------------------------------------------- list

    private fun readList(account: Account) {
        listJob?.cancel()
        listJob = scope.launch {
            cache.observe(listSpec(account.id)) { ask() }.collect { guarded("taking the list") { onList(account, it) } }
        }
    }

    /**
     * The server's list as it is after every change made here: one asked for before the last change, or by the session
     * before this one, is asked for again.
     */
    private suspend fun ask(): StapelResult<WorkspaceListResponse, RetrieveError> {
        while (true) {
            val asker = account
            val after = edits
            val read = api.retrieve()
            if (account.let { it != null && it != asker }) continue
            if (read is StapelResult.Ok) {
                if (after != edits) continue
                answered = Answer(read.value, after, asker)
            }
            return read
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
                val answer = answered?.takeIf { it.list === read.data }
                // What is held has the changes made here; an older answer, or the cache's copy, has nothing to add.
                if (held != null && edits > 0 && answer?.edits != edits) {
                    freshness = seen
                    return@exclusively publishList()
                }
                val fresh = !seen.stale && !seen.refreshing && seen.refreshError == null
                // Given to another session, however lately: a guest who registers keeps the account id and gets another list.
                val foreign = fresh && answered?.asker != from
                hold(read.data.toDomain(), seen, settled = fresh && !foreign)
                if (foreign) cache.invalidate(LIST)
            }
        }
    }

    /** Takes [list] as the person's workspaces; [settled] when it is the server's word and not the device's memory of it. */
    private suspend fun hold(list: WorkspaceList, seen: Freshness, settled: Boolean) {
        val before = held
        held = list
        freshness = seen
        if (settled) {
            // One that left the list and comes back starts clean.
            for (back in list.items) if (suspended.remove(back.id) != null) refused.remove(back.id)
            // The server does not list a suspended membership; without this the reason would be gone at once.
            before?.items?.filter { refused[it.id] is WorkspaceRefusal.Suspended && list.find(it.id) == null }?.forEach { suspended[it.id] = it }
            refused.keys.retainAll(list.items.mapTo(HashSet()) { it.id } + suspended.keys)
            if (linked != null && list.find(linked.orEmpty()) == null) linked = null
        }
        awaited?.let { link ->
            val known = list.find(link.id) != null
            if (known) {
                linked = link.id
                followed = link.turn
            }
            if (known || settled) awaited = null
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
        listState.value = held?.let { Resource.Ready(it.copy(items = it.items + suspended.values, unavailable = refused.toMap()), freshness) } ?: return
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
     * Makes [target] the active workspace. The order is the guarantee: old reads are cut off, the host closes
     * what was open while requests still name the old workspace, then requests name the new one, the old
     * workspace's data is deleted, and only then the new one's cache opens and observers read into it.
     *
     * A step that fails never leaves the app in two workspaces at once: a hook and a wipe that fail are logged
     * (every move and start wipes again), a workspace whose storage does not open is worked in without it, and
     * when the cache cannot be moved at all the app is in no workspace and says so.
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
        guarded("closing the workspace's data") { cache.setWorkspace(accountId, WorkspaceScope.Pending) }
        if (left != null) hooks.value.forEach { hook -> guarded("a leave hook") { hook.onLeave(change) } }
        wire.enter(target?.id, wireSession)
        if (accountId != null) {
            guarded("deleting the other workspaces' data") { cache.wipe(WipeTarget.Workspaces(accountId, except = change.to)) }
        }
        val moved = when {
            target == null -> openCache(accountId, WorkspaceScope.None)
            opens -> openCache(accountId, WorkspaceScope.Of(target.id)) || openCache(accountId, WorkspaceScope.None)
            else -> openCache(accountId, WorkspaceScope.Pending)
        }
        current = target.takeIf { moved }
        open = opens && moved
        if (moved) {
            publish()
        } else {
            wire.enter(null, wireSession)
            confirmed = false
            publishList()
            accessState.value = null
            activeState.value = ActiveWorkspaceState.Failed(WorkspacesError.of(TransportFailure.Unexpected("the cache cannot be moved to a workspace")))
        }
        val arrived = change.copy(to = change.to.takeIf { moved })
        if (arrived.from != arrived.to) changeEvents.tryEmit(arrived)
    }

    private suspend fun openCache(accountId: String?, scope: WorkspaceScope): Boolean = guarded("opening the workspace's data") { cache.setWorkspace(accountId, scope) }

    /** Runs [step]; whatever it throws is logged and answered with false, and what comes after it is still done. */
    private suspend fun guarded(what: String, step: suspend () -> Unit): Boolean = try {
        step()
        true
    } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
        // Only this library's own end stops it: a step may throw a cancellation of its own.
        currentCoroutineContext().ensureActive()
        logger.warn(TAG, e) { "$what failed" }
        false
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
        val again = exclusively {
            val here = current
            // Said about a stay that is over (another workspace, a session before, a refresh since): it changes nothing.
            if (refusal.visit !== wire.visit || here == null || !open) return@exclusively false
            // The refused request may have carried another workspace than the active one, or been about another.
            if (refusal.workspaceId != here.id) return@exclusively false
            if (held?.items.orEmpty().any { it.id != here.id && names(refusal.address, it.id) }) return@exclusively false
            // A person who is let in may be refused an action by the same key: the server's list tells which it was.
            if (!refusal.certain) return@exclusively true
            refused[here.id] = refusal.kind
            if (refusal.kind == WorkspaceRefusal.SecondFactorRequired) {
                confirmed = true
                enter(here, WorkspaceChangeReason.SecondFactorRequired)
                return@exclusively false
            }
            if (linked == here.id) linked = null
            resolve(WorkspaceChangeReason.AccessLost)
            true
        }
        if (again) cache.invalidate(LIST)
    }

    // ---------------------------------------------------------------- what a person does

    /** [act], every request of it as the account that asked, also when another one is signed in by its turn. */
    private suspend fun <T> asAsker(act: suspend () -> T): T =
        withContext(exclusively { account }?.let { CallAccount(it.id) } ?: EmptyCoroutineContext) { operations.withLock { act() } }

    override suspend fun select(id: String): StapelResult<Workspace, WorkspacesError> = detached {
        val turn = exclusively { ++asked }
        asAsker {
            val (asker, chosen, preferred) = exclusively { Triple(account, held?.find(id) ?: suspended[id], held?.preferredId) }
            if (asker == null || chosen == null) return@asAsker StapelResult.Err(notFound(id))
            val listed = exclusively { held?.find(id) != null }
            val stored = cache.bind(listSpec(asker.id))
            // Sent even when the choice held here is the same: another device may have changed it since.
            val written = api.updateMePreferredWorkspace(PreferredWorkspaceRequest(id))
            if (written is StapelResult.Err) {
                val error = WorkspacesError.of(written.error)
                if (error.code.value != WORKSPACE_NOT_FOUND) return@asAsker StapelResult.Err(error)
                cache.invalidate(LIST)
                // The server answers "not found" here for a suspended membership too; the reason is known from before.
                val known = exclusively { refused[id] as? WorkspaceRefusal.Suspended }
                return@asAsker StapelResult.Err(if (known != null) suspended(known) else error)
            }
            remember(asker, stored) { it.copy(preferredWorkspaceId = id) }
            if (!settleOn(asker, chosen, turn) { it.copy(items = if (listed) it.items else it.items + chosen, preferredId = id) }) return@asAsker StapelResult.Err(notFound(id))
            if (preferred != id || !listed) WorkspacesInvalidation.after(WorkspacesOperations.updateMePreferredWorkspace.id).forEach { cache.invalidate(it) }
            (active.value as? ActiveWorkspaceState.Failed)?.let { return@asAsker StapelResult.Err(it.error) }
            StapelResult.Ok(chosen)
        }
    }

    override suspend fun create(name: String): StapelResult<Workspace, WorkspacesError> = detached {
        val turn = exclusively { ++asked }
        asAsker {
            val asker = exclusively { account }
            val stored = asker?.let { cache.bind(listSpec(it.id)) }
            val row = when (val created = api.create(WorkspaceCreateRequest(name.trim()))) {
                is StapelResult.Err -> return@asAsker StapelResult.Err(WorkspacesError.of(created.error))
                is StapelResult.Ok -> created.value
            }
            val made = row.toDomain()
            // The workspace exists whatever becomes of the preference, so the person is taken there either way.
            val kept = api.updateMePreferredWorkspace(PreferredWorkspaceRequest(made.id)) is StapelResult.Ok
            if (asker != null && stored != null) {
                remember(asker, stored) { list ->
                    list.copy(
                        workspaces = list.workspaces.orEmpty().filter { it.id != row.id } + row,
                        preferredWorkspaceId = if (kept) row.id else list.preferredWorkspaceId,
                    )
                }
                settleOn(asker, made, turn) { list ->
                    list.copy(items = list.items.filter { it.id != made.id } + made, preferredId = if (kept) made.id else list.preferredId)
                }
                WorkspacesInvalidation.after(WorkspacesOperations.create.id).forEach { cache.invalidate(it) }
            }
            StapelResult.Ok(made)
        }
    }

    /**
     * What the server accepted as the person's own pick: ends a link's override and an earlier refusal, and
     * the app goes there unless the person asked for another place after [turn]. False when the session is
     * another by now, or its list is not known.
     */
    private suspend fun settleOn(asker: Account, chosen: Workspace, turn: Long, edit: (WorkspaceList) -> WorkspaceList): Boolean = exclusively {
        if (account != asker) return@exclusively false
        held = edit(held ?: return@exclusively false)
        if (suspended.remove(chosen.id) != null) refused.remove(chosen.id)
        if (turn < followed) {
            publish()
            return@exclusively true
        }
        followed = turn
        linked = null
        awaited = null
        refused.remove(chosen.id)
        confirmed = true
        enter(chosen, WorkspaceChangeReason.Selected)
        true
    }

    /**
     * Brings the stored list to what the server just accepted, before the app moves: a process that dies on
     * the way starts where the server says. From here on an answer asked for earlier decides nothing.
     */
    private suspend fun remember(asker: Account, stored: BoundEntry<WorkspaceListResponse>, edit: (WorkspaceListResponse) -> WorkspaceListResponse) {
        exclusively { if (account == asker) edits += 1 }
        stored.update(edit)
    }

    override suspend fun openFromLink(id: String): LinkOutcome = detached {
        val turn = exclusively {
            ++asked
            // Until a list says who may be where; one already held is asked below.
            if (held == null) awaited = Awaited(id, asked)
            asked
        }
        when (val known = active.first { it !is ActiveWorkspaceState.Loading }) {
            // Remembered for the next sign-in.
            ActiveWorkspaceState.SignedOut -> LinkOutcome.SignedOut
            is ActiveWorkspaceState.Failed -> {
                giveUp(turn)
                LinkOutcome.Failed(known.error)
            }
            else -> exclusively { goTo(id, turn) } ?: lookUp(id, turn)
        }
    }

    /** The caller hears that the link failed, so a later list does not follow it on its own. */
    private suspend fun giveUp(turn: Long) = exclusively { if (awaited?.turn == turn) awaited = null }

    /** Goes to [id] for this window when it is listed; null when it is not. */
    private suspend fun goTo(id: String, turn: Long): LinkOutcome? {
        val target = held?.find(id) ?: return null
        if (turn < followed) return if (open && current?.id == id) LinkOutcome.Opened(target) else LinkOutcome.Superseded
        followed = turn
        refused.remove(id)
        linked = id.takeIf { it != held?.preferredId }
        confirmed = true
        enter(target, WorkspaceChangeReason.Link)
        return if (current?.id == id) LinkOutcome.Opened(target) else LinkOutcome.Failed((activeState.value as ActiveWorkspaceState.Failed).error)
    }

    /** The held list does not know [id]: asks the server once, and if it does not either, how the person stands with it. */
    private suspend fun lookUp(id: String, turn: Long): LinkOutcome = operations.withLock {
        val asker = exclusively { account } ?: return@withLock LinkOutcome.SignedOut
        val stored = cache.bind(listSpec(asker.id))
        val list = when (val read = api.retrieve()) {
            is StapelResult.Err -> {
                giveUp(turn)
                return@withLock LinkOutcome.Failed(WorkspacesError.of(read.error))
            }
            is StapelResult.Ok -> read.value
        }
        var foreign = false
        val outcome = exclusively {
            if (account != asker) {
                foreign = true
                return@exclusively null
            }
            // Newer than an answer still on its way, which is not to take the workspace away again.
            edits += 1
            hold(list.toDomain(), freshness, settled = true)
            goTo(id, turn)
        }
        if (foreign) return@withLock LinkOutcome.Superseded
        stored.write(list)
        if (outcome != null) return@withLock outcome
        val standing = (api.getMeAccess(id) as? StapelResult.Ok)?.value?.standingIn(id)
        LinkOutcome.NotAvailable(standing ?: WorkspaceStanding.Unknown)
    }

    override suspend fun refresh() {
        val again = exclusively {
            val here = account ?: return@exclusively false
            refused.clear()
            suspended.clear()
            wire.renew()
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

    private fun suspended(refusal: WorkspaceRefusal.Suspended): WorkspacesError = WorkspacesError.of(
        WorkspacesApiError.MembershipSuspended(ErrorEnvelope(ErrorCode(MEMBERSHIP_SUSPENDED), 403, ErrorParams(mapOf("reason" to refusal.reason.orEmpty())))),
    )

    private fun notFound(id: String): WorkspacesError = WorkspacesError.of(
        WorkspacesApiError.WorkspaceNotFound(ErrorEnvelope(ErrorCode(WORKSPACE_NOT_FOUND), 404, ErrorParams(mapOf("workspace_id" to id)))),
    )

    private companion object {
        const val TAG = "workspaces"
        val LIST: KeyPattern = WorkspacesKeys.retrieve().let { KeyPattern.of(it.namespace, *it.path.toTypedArray()) }
    }
}
