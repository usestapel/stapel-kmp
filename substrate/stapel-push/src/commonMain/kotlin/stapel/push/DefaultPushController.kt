package stapel.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import stapel.result.StapelResult
import stapel.runtime.AppPhase
import stapel.runtime.info
import stapel.runtime.warn
import stapel.session.SessionState
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Bound of the provider-token deletion in the logout hook: a hung SDK call never holds a sign-out. */
private val DELETE_BUDGET = 5.seconds

/** What made the controller send a device report. Only [Foreground] honours the freshness window. */
internal enum class Trigger { Start, SignIn, Foreground, Permission, Rotation, Context, Enable, Retry }

internal class DefaultPushController(
    private val deps: PushDependencies,
    private val options: PushOptions,
) : PushController {
    private val provider = deps.provider
    private val availability: ProviderAvailability =
        provider?.availability ?: ProviderAvailability.Unsupported("no push provider installed")
    private val ready get() = availability == ProviderAvailability.Ready

    private val mutableState = MutableStateFlow(
        PushState(
            availability = availability,
            permission = if (ready) PushPermission.NotDetermined else PushPermission.Unsupported,
            registration = Registration.Off,
            enabled = false,
        ),
    )
    override val state: StateFlow<PushState> = mutableState.asStateFlow()

    private val mutableEvents = MutableSharedFlow<PushEvent>(extraBufferCapacity = 64)
    override val events: Flow<PushEvent> = mutableEvents.asSharedFlow()

    /** Serializes every registry/provider operation of the lifecycle. Never held across the rationale or a backoff wait. */
    private val ops = Mutex()
    private var record = PushRecord()
    private val loaded = MutableStateFlow(false)

    /** The provider token was already deleted for the session end in progress (by the farewell). */
    private var deletedForEnd = false

    /** A farewell is running: no report may start (one in flight is waited for). */
    private var leaving = false

    /** The last report the registry acknowledged in this process: its key and when. Never persisted. */
    private var acknowledged: Pair<String, Instant>? = null

    private var retryJob: Job? = null
    private var retryAttempt = 0

    /** [AskPolicy.AfterSignIn] is offering right now: a second session emission does not offer again. */
    private var offering = false

    private val opener = MutableStateFlow<PushLinkOpener?>(null)
    private val opens = Channel<PushEvent.Opened>(Channel.UNLIMITED)

    fun start() {
        deps.sessions.registerFarewellHook { farewell() }
        deps.sessions.registerLogoutHook { onSessionEnd() }
        deps.scope.launch {
            ops.withLock {
                record = deps.store.load()
                publishEnabled()
            }
            loaded.value = true
            val p = provider
            if (p == null || !ready) {
                log("unavailable ${availability.marker()}")
                return@launch
            }
            p.setForegroundPresentation(options.foreground)
            p.ensureChannels(options.routing.channels)
            refreshPermission()
            launch { p.events.collect { onEvent(it) } }
            launch { p.tokens.collect { onRotated(it) } }
            launch { routeOpens() }
            launch {
                var first = true
                deps.sessions.state.collect { session ->
                    onSession(session, if (first) Trigger.Start else Trigger.SignIn)
                    if (session !is SessionState.Initializing) first = false
                }
            }
            deps.lifecycle?.let { lifecycle ->
                launch { lifecycle.phase.drop(1).collect { if (it == AppPhase.Foreground) onForeground() } }
            }
            deps.timeZone?.let { zone -> launch { zone.timeZoneId.drop(1).collect { trigger(Trigger.Context) } } }
            deps.locale?.let { locale -> launch { locale.locale.drop(1).collect { trigger(Trigger.Context) } } }
        }
    }

    // --- person's choice -----------------------------------------------------------------------

    override suspend fun enable(): PushState {
        loaded.first { it }
        val p = provider
        if (p == null || !ready) {
            log("unavailable ${availability.marker()}")
            return state.value
        }
        ops.withLock {
            val account = currentAccount()
            record = record.copy(enabled = true, optedOut = if (account != null) record.optedOut - account else record.optedOut)
            save()
            publishEnabled()
        }
        // Rationale and OS prompt outside the lock: a person may take minutes.
        val permission = ask(p, provisional = false)
        ops.withLock {
            setPermission(permission)
            // Granted through the rationale: the new token is reported now, not at the next foreground.
            reportLocked(Trigger.Enable)
        }
        return state.value
    }

    override suspend fun disable(): PushState {
        loaded.first { it }
        ops.withLock {
            cancelRetry()
            val account = currentAccount()
            if (account == null) {
                // Signed out: nothing is registered for anyone; the installation's choice is off.
                record = record.copy(enabled = false)
                save()
                publishEnabled()
                setRegistration(Registration.Off)
                return@withLock
            }
            val registry = deps.registry
            if (ready && registry != null) {
                when (val r = registry.unregister(deps.identity.deviceId())) {
                    is StapelResult.Ok -> log("unregistered")
                    is StapelResult.Err -> {
                        // The server may still send: the switch stays on, so the person can try again.
                        log("unregister failed ${r.error.code.value}")
                        setRegistration(Registration.Failed)
                        return@withLock
                    }
                }
                deleteTokenLocked()
            }
            acknowledged = null
            record = record.copy(optedOut = record.optedOut + account, registeredFingerprint = null, registeredAccount = null)
            save()
            publishEnabled()
            setRegistration(Registration.Off)
        }
        return state.value
    }

    /** NotDetermined → rationale → OS prompt; anything else is answered as it is. */
    private suspend fun ask(p: PushProvider, provisional: Boolean): PushPermission {
        val current = p.permission()
        if (current != PushPermission.NotDetermined) return current
        if (provisional) return p.requestPermission(provisional = true)
        val proceed = deps.rationale?.let { rationale ->
            try {
                rationale.explain()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logger.warn(PUSH_LOG_TAG, e) { "push rationale failed" }
                false
            }
        } ?: true
        return if (proceed) p.requestPermission(provisional = false) else current
    }

    // --- triggers --------------------------------------------------------------------------------

    private suspend fun onSession(session: SessionState, trigger: Trigger) {
        when (session) {
            is SessionState.Authenticated -> {
                offerAfterSignIn(session.accountId)
                trigger(trigger)
            }
            is SessionState.Anonymous, is SessionState.Unauthenticated, SessionState.Initializing ->
                ops.withLock {
                    publishEnabled()
                    if (state.value.registration != Registration.Blocked) setRegistration(Registration.Off)
                }
        }
    }

    /**
     * [AskPolicy.AfterSignIn]: once per account (persisted before anything is shown), never while
     * another offer runs, never to an account that turned push off. iOS asks for provisional
     * authorization (no prompt); elsewhere the rationale comes first, and without one nothing is asked.
     */
    private suspend fun offerAfterSignIn(account: String?) {
        if (options.ask != AskPolicy.AfterSignIn || account == null) return
        val p = provider ?: return
        val provisional = p.platform == DevicePlatform.Ios
        val go = ops.withLock {
            val due = !offering && account !in record.offered && account !in record.optedOut && !wanted(account)
            if (due) {
                offering = true
                record = record.copy(offered = record.offered + account)
                save()
            }
            due
        }
        if (!go) return
        try {
            if (!provisional && deps.rationale == null && p.permission() == PushPermission.NotDetermined) {
                log("after sign-in: no rationale bound, not asking")
                return
            }
            val permission = ask(p, provisional)
            ops.withLock {
                setPermission(permission)
                if (permission.allowsDelivery) {
                    record = record.copy(enabled = true)
                    save()
                    publishEnabled()
                }
            }
        } finally {
            offering = false
        }
    }

    /** Explicit sign-out, bearer still valid: wait for a report in flight, unregister by installation id, delete the token. */
    private suspend fun farewell() {
        if (!ready) return
        leaving = true
        try {
            cancelRetry()
            ops.withLock {
                if (currentAccount() != null) unregisterLocked()
                deletedForEnd = deleteTokenLocked()
                acknowledged = null
            }
        } finally {
            // A sign-out that does not go on (the caller stopped after the farewell) leaves a working controller.
            leaving = false
        }
    }

    /** Every session end, after the tokens are gone: the next account must get a fresh token. */
    private suspend fun onSessionEnd() {
        if (!ready) return
        cancelRetry()
        ops.withLock {
            if (!deletedForEnd) withTimeoutOrNull(DELETE_BUDGET) { deleteTokenLocked() }
            deletedForEnd = false
            acknowledged = null
            record = record.copy(registeredFingerprint = null, registeredAccount = null)
            save()
            if (state.value.registration != Registration.Blocked) setRegistration(Registration.Off)
        }
    }

    private suspend fun onRotated(token: PushToken) {
        if (token.fingerprint == record.registeredFingerprint) return
        trigger(Trigger.Rotation)
    }

    private suspend fun onForeground() {
        val p = provider ?: return
        val before = state.value.permission
        val permission = p.permission()
        // Back from the system settings with another answer: a permission change, never deduplicated.
        trigger(if (permission != before) Trigger.Permission else Trigger.Foreground)
    }

    private suspend fun refreshPermission() {
        val p = provider ?: return
        val permission = p.permission()
        ops.withLock { setPermission(permission) }
    }

    private suspend fun trigger(trigger: Trigger) {
        if (trigger != Trigger.Retry) cancelRetry()
        ops.withLock { reportLocked(trigger) }
    }

    // --- the device report (callers hold [ops]) ------------------------------------------------------

    /** True when push is wanted for [account]: turned on here and not turned off by that account. */
    private fun wanted(account: String?): Boolean = record.enabled && (account == null || account !in record.optedOut)

    /** Sends the device report when everything allows it; schedules a retry when it was not acknowledged. */
    private suspend fun reportLocked(trigger: Trigger) {
        if (leaving) return
        val p = provider ?: return
        if (!ready) return
        val session = deps.sessions.state.value as? SessionState.Authenticated ?: return
        publishEnabled()
        val registry = deps.registry ?: return
        val platform = p.platform ?: return
        val account = session.accountId
        if (account != null && account in record.optedOut) return
        val permission = p.permission()
        setPermission(permission)
        when {
            permission.allowsDelivery && wanted(account) -> reportTokenLocked(p, registry, platform, session, permission, trigger)
            permission == PushPermission.Denied -> reportDeniedLocked(registry, platform, session, trigger)
            else -> setRegistration(if (wanted(account)) Registration.Blocked else Registration.Off)
        }
    }

    private suspend fun reportTokenLocked(
        p: PushProvider,
        registry: PushDeviceRegistry,
        platform: DevicePlatform,
        session: SessionState.Authenticated,
        permission: PushPermission,
        trigger: Trigger,
    ) {
        val account = session.accountId
        // A previous account's registration that was never cleared (process died mid-sign-out):
        // its token is not this account's to reuse.
        if (record.registeredAccount != null && record.registeredAccount != account) {
            deleteTokenLocked()
            record = record.copy(registeredFingerprint = null, registeredAccount = null)
        }
        var token = when (val t = p.token()) {
            is StapelResult.Ok -> t.value
            is StapelResult.Err -> return notAcknowledged(trigger, "token ${t.error.code.value}")
        }
        val deviceId = deps.identity.deviceId()
        var device = deviceOf(token, platform, deviceId, permission)
        val key = keyOf(session, device)
        if (trigger == Trigger.Foreground && fresh(key)) return
        if (state.value.registration != Registration.Registered) setRegistration(Registration.Registering)
        // The registry's view of a token it holds is read when a session comes up, not on every report.
        if ((trigger == Trigger.Start || trigger == Trigger.SignIn) && token.fingerprint == record.registeredFingerprint) {
            val status = registry.status(token)
            if (status is StapelResult.Ok && status.value == DeviceStatus.Inactive) {
                log("token inactive; minting a new one")
                token = freshTokenLocked(p) ?: return notAcknowledged(trigger, "token after inactive")
                device = device.copy(token = token)
            }
        }
        var result = registry.register(device)
        if (result is StapelResult.Err && result.error is RegistryError.HeldByAnotherAccount) {
            // One new token and one retry; a second 409 is not acknowledged, never a loop.
            token = freshTokenLocked(p) ?: return notAcknowledged(trigger, "token after conflict")
            device = device.copy(token = token)
            result = registry.register(device)
        }
        when (result) {
            is StapelResult.Ok -> {
                acknowledgedNow(keyOf(session, device))
                record = record.copy(registeredFingerprint = token.fingerprint, registeredAccount = account)
                save()
                setRegistration(Registration.Registered)
            }
            is StapelResult.Err -> when (result.error) {
                is RegistryError.NotAllowed -> setRegistration(Registration.Off)
                // The registry refuses this token as it is: sending it again changes nothing.
                is RegistryError.Rejected -> {
                    log("rejected ${result.error.code.value}")
                    setRegistration(Registration.Failed)
                }
                else -> notAcknowledged(trigger, "register ${result.error.code.value}")
            }
        }
    }

    /** No token can be shown here: the installation reports itself denied, so the server stops sending to it. */
    private suspend fun reportDeniedLocked(
        registry: PushDeviceRegistry,
        platform: DevicePlatform,
        session: SessionState.Authenticated,
        trigger: Trigger,
    ) {
        val device = deviceOf(null, platform, deps.identity.deviceId(), PushPermission.Denied)
        val key = keyOf(session, device)
        val blocked = if (wanted(session.accountId)) Registration.Blocked else Registration.Off
        if (trigger == Trigger.Foreground && fresh(key)) return setRegistration(blocked)
        when (val result = registry.register(device)) {
            is StapelResult.Ok -> {
                acknowledgedNow(key)
                setRegistration(blocked)
            }
            is StapelResult.Err -> when (result.error) {
                is RegistryError.NotAllowed -> setRegistration(Registration.Off)
                is RegistryError.Rejected -> {
                    // A registry without the device report refuses a report without a token: settled. The
                    // row it still holds would keep being sent to, so it goes.
                    acknowledgedNow(key)
                    if (record.registeredFingerprint != null) {
                        unregisterLocked()
                        record = record.copy(registeredFingerprint = null, registeredAccount = null)
                        save()
                    }
                    setRegistration(blocked)
                }
                else -> notAcknowledged(trigger, "report ${result.error.code.value}")
            }
        }
    }

    private fun deviceOf(token: PushToken?, platform: DevicePlatform, deviceId: String, permission: PushPermission) = PushDevice(
        token = token,
        platform = platform,
        installationId = deviceId,
        permission = permission.takeIf { it != PushPermission.Unsupported },
        timeZone = deps.timeZone?.timeZoneId?.value?.let(::reportableTimeZone),
        locale = deps.locale?.locale?.value?.value?.let(::reportableLocale),
        appVersion = options.appVersion?.trim()?.takeIf { it.isNotEmpty() }?.take(APP_VERSION_MAX),
    )

    /** The acknowledged-report key: account, installation and session, then everything the report says. */
    private fun keyOf(session: SessionState.Authenticated, device: PushDevice): String = listOf(
        session.accountId.orEmpty(),
        device.installationId,
        session.generation.toString(),
        device.token?.fingerprint.orEmpty(),
        device.platform.wire,
        device.permission?.name.orEmpty(),
        device.timeZone.orEmpty(),
        device.locale.orEmpty(),
        device.appVersion.orEmpty(),
    ).joinToString("\u0000")

    private fun fresh(key: String): Boolean {
        val (last, at) = acknowledged ?: return false
        return last == key && deps.clock.now() - at < options.foregroundRefresh
    }

    private fun acknowledgedNow(key: String) {
        acknowledged = key to deps.clock.now()
        retryAttempt = 0
    }

    /** Not acknowledged: [Registration.Failed] and the next backoff step, if one is left. */
    private fun notAcknowledged(trigger: Trigger, what: String) {
        log("failed $what")
        setRegistration(Registration.Failed)
        if (trigger != Trigger.Retry) retryAttempt = 0
        val wait = options.retryBackoff.getOrNull(retryAttempt) ?: return
        retryAttempt++
        retryJob?.cancel()
        retryJob = deps.scope.launch {
            delay(wait)
            ops.withLock { reportLocked(Trigger.Retry) }
        }
    }

    private fun cancelRetry() {
        retryJob?.cancel()
        retryJob = null
    }

    private suspend fun freshTokenLocked(p: PushProvider): PushToken? {
        deleteTokenLocked()
        return (p.token() as? StapelResult.Ok)?.value
    }

    /** Removes this installation's rows of the caller by installation id: token rows and the tokenless one alike. */
    private suspend fun unregisterLocked() {
        val registry = deps.registry ?: return
        when (val r = registry.unregister(deps.identity.deviceId())) {
            is StapelResult.Ok -> log("unregistered")
            is StapelResult.Err -> log("unregister failed ${r.error.code.value}")
        }
    }

    /** True when the provider confirmed the deletion. */
    private suspend fun deleteTokenLocked(): Boolean {
        val p = provider ?: return false
        return when (val r = p.deleteToken()) {
            is StapelResult.Ok -> true
            is StapelResult.Err -> {
                log("token delete failed ${r.error.code.value}")
                false
            }
        }
    }

    // --- events and taps -------------------------------------------------------------------------

    private suspend fun onEvent(event: PushEvent) {
        when (event) {
            is PushEvent.Received -> {
                log("received ${event.message.type} fg=${event.foreground}")
                mutableEvents.emit(event)
            }
            is PushEvent.Opened -> {
                mutableEvents.emit(event)
                opens.send(event)
            }
        }
    }

    override fun attach(opener: PushLinkOpener): AutoCloseable {
        this.opener.value = opener
        return AutoCloseable { this.opener.compareAndSet(opener, null) }
    }

    private suspend fun routeOpens() {
        for (event in opens) {
            val target = opener.filterNotNull().first()
            route(event, target)
        }
    }

    private suspend fun route(event: PushEvent.Opened, target: PushLinkOpener) {
        val message = event.message
        val link = options.routing.linkKeys.firstNotNullOfOrNull { key -> message.data[key]?.takeIf { it.isNotBlank() } }
        val outcome = when {
            link != null && target.open(link) -> "opened"
            link != null -> {
                options.routing.fallbackUri?.let { target.open(it) }
                "refused"
            }
            else -> {
                options.routing.fallbackUri?.let { target.open(it) }
                "none"
            }
        }
        log("opened ${message.type} link=$outcome")
        for (listener in deps.openListeners) {
            try {
                listener.onOpened(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logger.warn(PUSH_LOG_TAG, e) { "push open listener failed" }
            }
        }
    }

    // --- helpers ------------------------------------------------------------------------------

    private fun currentAccount(): String? = (deps.sessions.state.value as? SessionState.Authenticated)?.accountId

    private fun publishEnabled() {
        mutableState.update { it.copy(enabled = wanted(currentAccount())) }
    }

    private suspend fun save() {
        try {
            deps.store.save(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deps.logger.warn(PUSH_LOG_TAG, e) { "push store write failed" }
        }
    }

    private fun setPermission(permission: PushPermission) {
        mutableState.update { it.copy(permission = permission) }
    }

    private fun setRegistration(registration: Registration) {
        val before = mutableState.value.registration
        mutableState.update { it.copy(registration = registration) }
        if (before != registration) log("state ${registration.name.lowercase()}")
    }

    private fun log(text: String) {
        deps.logger.info(PUSH_LOG_TAG) { "stapel.push $text" }
    }
}

private const val APP_VERSION_MAX = 64
private const val TIME_ZONE_MAX = 64
private const val LOCALE_MAX = 35

/**
 * [id] when it names a place in the IANA database (`Europe/Berlin`); null for what a platform answers
 * when it does not know (`Etc/Unknown`, an `Etc/` or `GMT+03:00` offset, the browser's `UTC` fallback,
 * a blank), so the server keeps the zone it had instead of storing a wrong one.
 */
internal fun reportableTimeZone(id: String): String? {
    val zone = id.trim()
    if (zone.isEmpty() || zone.length > TIME_ZONE_MAX || zone.any { it.isWhitespace() }) return null
    if ('/' !in zone || zone.startsWith("Etc/") || zone.startsWith("SystemV/")) return null
    return zone
}

/** [tag] when it is a usable BCP 47 language tag; null for the undetermined `und` and blanks. */
internal fun reportableLocale(tag: String): String? {
    val locale = tag.trim().replace('_', '-')
    if (locale.isEmpty() || locale.length > LOCALE_MAX || locale.equals("und", ignoreCase = true) || locale.startsWith("und-")) return null
    if (!locale.all { it.isLetterOrDigit() || it == '-' }) return null
    return locale
}

private fun ProviderAvailability.marker(): String = when (this) {
    ProviderAvailability.Ready -> "ready"
    is ProviderAvailability.Unconfigured -> "unconfigured ($reason)"
    is ProviderAvailability.Unsupported -> "unsupported ($reason)"
}
