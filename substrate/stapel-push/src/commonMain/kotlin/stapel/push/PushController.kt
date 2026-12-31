package stapel.push

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import stapel.runtime.AppLifecycle
import stapel.runtime.Connectivity
import stapel.runtime.LocaleProvider
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.TimeZoneProvider
import stapel.runtime.systemClock
import stapel.session.InstallationIdentity
import stapel.session.SessionManager
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Where this installation stands with the backend's device registry. */
public enum class Registration {
    /** Not registered: push off, no session, a guest session, or no registry. */
    Off,

    /** A registration is in flight. */
    Registering,

    /** The current token is registered to the signed-in account. */
    Registered,

    /** Push is wanted but the OS permission does not allow it (the installation reports itself denied). */
    Blocked,

    /**
     * The last report was not acknowledged, or could not be made because the OS did not say what it allows; it
     * is retried with backoff, then at the next trigger.
     */
    Failed,
}

/**
 * What the push toggle and diagnostics show.
 *
 * @property availability whether the provider can work here.
 * @property permission the OS permission as last read; [PushPermission.NotDetermined] before the first answer.
 * @property registration the registry state.
 * @property enabled the person's choice: per account while signed in ([PushController.disable] turns push
 *   off for that account only), the installation's while signed out; survives sign-out.
 * @property permissionKnown false while the OS has not answered the last permission query: [permission] is then an
 *   older answer or none at all, so show no prompt and no refusal on it. A late answer turns it true.
 */
public data class PushState(
    val availability: ProviderAvailability,
    val permission: PushPermission,
    val registration: Registration,
    val enabled: Boolean,
    val permissionKnown: Boolean = true,
)

/**
 * Opens a deep link; the app passes `stapelApp::openUrl`. Returns false when the link was refused. Called for
 * every tap; `StapelNavigator.open` changes nothing when the link's screen is already on top.
 */
public fun interface PushLinkOpener {
    /** Opens [uri]. */
    public fun open(uri: String): Boolean
}

/**
 * The step before the OS prompt (ruling K5): the app explains why it asks. Returning false keeps
 * the OS prompt unshown — it can be shown only once, so it is never spent on a person who just said no.
 */
public fun interface PushRationale {
    /** Shows the explanation; true when the person wants to continue to the OS prompt. */
    public suspend fun explain(): Boolean
}

/** Called after a tap was routed (the brick adapter marks the feed row read). Failures are logged, never thrown. */
public fun interface PushOpenListener {
    /** [message] was opened. */
    public suspend fun onOpened(message: PushMessage)
}

/**
 * Message → link and message → Android channel. Data, so a brick adapter can supply it.
 *
 * @property linkKeys `data` keys holding the link, first present wins.
 * @property fallbackUri what a tap opens when the message has no link or its link was refused; null = just bring the app forward.
 * @property channels the Android channels to create.
 */
public class PushRouting(
    public val linkKeys: List<String> = listOf("url"),
    public val fallbackUri: String? = null,
    public val channels: List<PushChannelSpec> = listOf(PushChannelSpec("default", "Notifications")),
)

/** When the OS permission is asked. Never at launch. */
public enum class AskPolicy {
    /** Only when the app calls [PushController.enable] (a toggle, an onboarding step). */
    OnDemand,

    /**
     * After the first sign-in of an installation: iOS asks for provisional authorization (no
     * prompt, quiet delivery until the person chooses); Android shows the rationale and the prompt.
     */
    AfterSignIn,
}

/**
 * Options of [PushController].
 *
 * @property ask when the OS permission is asked.
 * @property foreground what the OS shows for a notification while the app is on screen.
 * @property routing link keys, fallback and channels.
 * @property appVersion the app's version string sent in the device report (`app_version`, at most 64
 *   characters); null = `pushModule` reads it from the bound `StapelEnvironment`'s client info, or none.
 * @property retryBackoff the waits before retrying a report that was not acknowledged; after the last one
 *   the next trigger (start, sign-in, foreground, permission change, rotation) tries again.
 * @property foregroundRefresh a return to the foreground re-sends an unchanged report only when the last
 *   acknowledged one is older than this; every other trigger (a process start included) always sends.
 */
public class PushOptions(
    public val ask: AskPolicy = AskPolicy.OnDemand,
    public val foreground: ForegroundPresentation = ForegroundPresentation.System,
    public val routing: PushRouting = PushRouting(),
    public val appVersion: String? = null,
    public val retryBackoff: List<Duration> = listOf(10.seconds, 30.seconds, 2.minutes),
    public val foregroundRefresh: Duration = 5.minutes,
)

/**
 * What apps and brick presenters use.
 *
 * Lifecycle it keeps (each row has a test in `PushControllerTest`):
 * - sends the device report ([PushDevice]: token, permission, time zone, locale, app version) on
 *   sign-in, on every start while signed in, on every return to the foreground, on every permission,
 *   time-zone or locale change and on every token rotation; a report that is not acknowledged is
 *   retried with [PushOptions.retryBackoff], then at the next trigger;
 * - an installation whose OS permission is denied reports itself denied without a token;
 * - on an explicit sign-out, while the bearer is valid, waits for a report in flight, unregisters this
 *   installation by its id (a `stapel-session` farewell hook), then deletes the token at the provider;
 *   from then on nothing is reported until the session ends, a new session starts, or the app calls
 *   [resume] because the sign-out did not go on;
 * - deletes the provider token on every session end (expired, revoked, storage lost too), so the
 *   next account on this installation gets a fresh token;
 * - a guest session never registers; a 409 for the token is answered by one new token and one retry;
 * - a token the registry reports inactive is replaced;
 * - the OS permission is never asked at launch; [enable] runs the rationale first, and
 *   [AskPolicy.AfterSignIn] is offered once per account and never prompts without a rationale.
 */
public interface PushController {
    /** Current state. */
    public val state: StateFlow<PushState>

    /**
     * A deliberate act of the person: records the choice, asks permission when it was never asked
     * (rationale first), mints a token and registers it when signed in. Returns the resulting state. An OS that
     * does not say what it allows ends it with [PushState.permissionKnown] false: the choice is kept, nothing
     * is asked, and the report is retried ([PushOptions.retryBackoff]).
     */
    public suspend fun enable(): PushState

    /**
     * Turns push off for the signed-in account (for the installation while signed out): unregisters this
     * installation, and only when the registry confirmed records the choice and deletes the token. When
     * the registry could not be reached nothing changes and the state says [Registration.Failed]. The OS
     * permission stays the OS's; [enable] turns push on again.
     */
    public suspend fun disable(): PushState

    /**
     * Cancels a sign-out that did not go on. The farewell (`SessionManager.farewell()`) unregisters this
     * installation and stops every report until the session ends; an app that called it and then kept the
     * session (the server revoke failed and the person stays signed in) calls this, and the controller
     * reports again at once. Does nothing when no farewell is pending. Returns the resulting state.
     */
    public suspend fun resume(): PushState

    /**
     * The OS / browser permission as it is now: [state] refreshes it only at start and on return to the
     * foreground, while a person may allow notifications in the browser's site settings (or another tab) at
     * any time. Updates [state]. When the OS does not answer, the last one known, with
     * [PushState.permissionKnown] false. By default, [state]'s.
     */
    public suspend fun currentPermission(): PushPermission = state.value.permission

    /** Every notification event of the transactional provider. */
    public val events: Flow<PushEvent>

    /**
     * Connects taps to navigation. Taps that came before (the launch notification) are kept and
     * opened now; each is opened once. Close the handle to detach.
     */
    public fun attach(opener: PushLinkOpener): AutoCloseable
}

/**
 * The persisted half of the controller: the person's choice and what was last registered.
 *
 * @property enabled push was turned on on this installation.
 * @property optedOut the accounts that turned push off ([PushController.disable]); nothing is reported for
 *   them and [AskPolicy.AfterSignIn] does not ask them again.
 * @property offered the accounts [AskPolicy.AfterSignIn] already offered push to (once per account).
 * @property registeredFingerprint fingerprint of the token last registered, null when none.
 * @property registeredAccount the account it was registered for.
 * @property installationOptedOut push was turned off on this installation before the choice was kept per
 *   account (an earlier store format), or on the device this one was restored from ([PushStore.rememberTurnedOff]): nothing is reported and nothing is offered until the first account
 *   that signs in takes it over as its own opt-out, or [PushController.enable] turns push on.
 * @property refusedTimeZone the time zone the registry last refused as malformed; left out of reports while
 *   it is fresh (seven days, the same app version).
 * @property refusedLocale the locale the registry last refused as malformed; the same rule.
 * @property sessionAccount the session evidence every process sharing the record writes: the account signed in
 *   on this installation now (a sign-in writes it, its sign-out clears it), null when signed out or unknown (a
 *   record of an earlier build). A process whose account it no longer names stops: the session ended or
 *   changed in another process (a browser tab).
 * @property tokenDeletionOwed a session ended and the provider has not confirmed that this device's token is deleted (no
 *   network, or the process ended first): the former person's pushes may still come. The controller asks again, and before the
 *   next person is registered; a registration that succeeds ends it. False in a record of an earlier build.
 */
public data class PushRecord(
    val enabled: Boolean = false,
    val optedOut: Set<String> = emptySet(),
    val offered: Set<String> = emptySet(),
    val registeredFingerprint: String? = null,
    val registeredAccount: String? = null,
    val installationOptedOut: Boolean = false,
    val refusedTimeZone: RefusedValue? = null,
    val refusedLocale: RefusedValue? = null,
    val sessionAccount: String? = null,
    val tokenDeletionOwed: Boolean = false,
)

/**
 * A report field value the registry refused ([RegistryError.InvalidField]).
 *
 * @property value the refused value.
 * @property at when it was refused.
 * @property appVersion the app version that sent it; another version sends the value again.
 */
public data class RefusedValue(
    val value: String,
    val at: Instant,
    val appVersion: String?,
)

/** Where [PushRecord] lives: one small record per installation, outside the token vault (it survives sign-out). */
public interface PushStore {
    /** The stored record, or the default when there is none. */
    public suspend fun load(): PushRecord

    /** Replaces the record. */
    public suspend fun save(record: PushRecord)

    /**
     * Reads the record, saves what [change] makes of it and returns that, as one step for every process
     * sharing the store where the platform can lock it (a browser's Web Lock): a tab's read-change-write
     * never interleaves with another's. By default a plain [load] then [save]: one process owns the store.
     */
    public suspend fun update(change: (PushRecord) -> PushRecord): PushRecord {
        val next = change(load())
        save(next)
        return next
    }

    /**
     * Remembers where a device backup carries it that push was turned off or refused on a device of this app
     * ([off] true), or turned on again (false): one boolean that names nobody. A new device that gets it from a backup
     * starts with [PushRecord.installationOptedOut]. By default nothing: the record has no backup to leave out.
     */
    public suspend fun rememberTurnedOff(off: Boolean) {}

    /**
     * Emits when another process changed the stored record (the browser's tabs share one), never for this
     * process's own [save]; the controller then reads it again. Empty by default: one process owns the store.
     */
    public val changes: Flow<Unit>
        get() = emptyFlow()
}

/** A [PushStore] in memory: tests, and desktop where push is unsupported. */
public class InMemoryPushStore(initial: PushRecord = PushRecord()) : PushStore {
    /** The current record. */
    public var record: PushRecord = initial
        private set

    /** The last [rememberTurnedOff]. */
    public var turnedOff: Boolean = false
        private set

    override suspend fun load(): PushRecord = record

    override suspend fun save(record: PushRecord) {
        this.record = record
    }

    override suspend fun rememberTurnedOff(off: Boolean) {
        turnedOff = off
    }
}

/**
 * Collaborators of a [PushController].
 *
 * @property provider the transactional provider (the one whose tokens the registry takes); null = push not installed.
 * @property registry the backend seam; null = tokens are minted but registered nowhere.
 * @property sessions the session; registration follows its state.
 * @property identity the installation id sent as `device_id`.
 * @property store where the person's choice lives.
 * @property scope application scope.
 * @property lifecycle when present, the report is re-sent on every return to the foreground.
 * @property rationale the step before the OS prompt; null = none ([AskPolicy.AfterSignIn] then never prompts).
 * @property openListeners called after a tap was routed.
 * @property logger the app logger; receives the `stapel.push …` markers.
 * @property timeZone the device time zone reported (`timezone`); a change sends the report again.
 * @property locale the app's effective locale reported (`locale`); a change sends the report again.
 * @property clock reads the age of the last acknowledged report.
 */
public class PushDependencies(
    public val provider: PushProvider?,
    public val registry: PushDeviceRegistry?,
    public val sessions: SessionManager,
    public val identity: InstallationIdentity,
    public val store: PushStore,
    public val scope: CoroutineScope,
    public val lifecycle: AppLifecycle? = null,
    public val rationale: PushRationale? = null,
    public val openListeners: List<PushOpenListener> = emptyList(),
    public val logger: StapelLogger = NoopLogger,
    public val timeZone: TimeZoneProvider? = null,
    public val locale: LocaleProvider? = null,
    public val clock: Clock = systemClock(),
    /** Its return is when a token deletion that is owed ([PushRecord.tokenDeletionOwed]) is asked for again; null: only a start, a return to the foreground and [PushOptions.retryBackoff] are. */
    public val connectivity: Connectivity? = null,
)

/**
 * Creates the controller and starts following the session. Plain function: usable without a DI
 * container. Registers a farewell hook and a logout hook on [PushDependencies.sessions].
 */
public fun PushController(deps: PushDependencies, options: PushOptions = PushOptions()): PushController =
    DefaultPushController(deps, options).also { it.start() }

/** The tag of the `stapel.push …` log markers (what launch smokes wait for). */
public const val PUSH_LOG_TAG: String = "stapel.push"
