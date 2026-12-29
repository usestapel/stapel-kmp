package stapel.push.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.push.ProviderAvailability
import stapel.push.PushController
import stapel.push.PushOfferStore
import stapel.push.PushPermission
import stapel.push.PushState
import stapel.push.PushStore
import stapel.push.allowsDelivery
import stapel.pwa.InstallOutcome
import stapel.pwa.PwaInstall
import stapel.pwa.StapelPwa
import stapel.session.SessionManager
import stapel.session.SessionState
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** What [PushOffers] has due: the host shows it. */
public enum class PushOffer {
    /** The browser offers its install dialog: the install sheet, whose "install" calls it. */
    Install,

    /** iOS Safari: the Share → "Add to Home Screen" instructions (web push works only in the installed app). */
    InstallManual,

    /**
     * Notifications not yet asked: the permissions layer's rationale (the bound `PushRationale`) is the sheet,
     * and its tap opens the OS/browser prompt ([PushController.enable]).
     */
    Push,

    /**
     * The OS already allows notifications but push is off for this account: this module's own sheet, whose
     * main button turns it on ([PushController.enable]). Never turned on without that tap.
     */
    TurnOn,
}

/** The person's answer to an offer. */
public enum class OfferChoice {
    /** Install / allow / turn on. */
    Accept,

    /** Not now: asked again after [PushOffers]' `later`. */
    Later,

    /** Don't ask again (for this account). */
    Never,
}

/**
 * The install-then-push flow (one controller an app mounts through [StapelPushOfferHost]): which offer is
 * due for the signed-in account, never at launch without a sheet first, each settled at most once per
 * process (latched once answered), "not now" and "don't ask again" remembered per account.
 *
 * - Web, installed and launched from the home screen: the push offer at once.
 * - Web tab with the browser's install dialog ([PwaInstall.Prompt]) and [installFirst] (an Android browser
 *   by default): after the first meaningful action [PushOffer.Install]; declined or unavailable, then the
 *   push offer (web push works in a tab there). Without [installFirst] (desktop browsers; an app that offers
 *   its native build instead, so a person does not get every push twice): the push offer directly.
 * - iOS Safari tab ([PwaInstall.IosManual]): only [PushOffer.InstallManual]; a tab has no web push.
 * - Any other browser, and native apps: the push offer after the first meaningful action.
 *
 * The push offer is [PushOffer.Push] while the permission is not yet asked (only with a bound
 * `PushRationale`, [rationaleBound]: without one the OS prompt would show bare) and [PushOffer.TurnOn] when
 * the OS already allows it. It is made only while it can help: the provider is ready, push is not already
 * on and allowed, the OS has said where the permission stands ([stapel.push.PushState.permissionKnown]), the person
 * did not refuse in the OS, and the account did not turn push off
 * ([PushStore]'s per-account opt-out, set by [PushController.disable], or the installation's from the earlier
 * store format: only the person's own switch turns it back on).
 *
 * @param pushStore the controller's store, read for the account's opt-out.
 * @param scope where the flow follows the session, the controller and the install state, and where an answered
 *   offer runs to its end: the app's, not a screen's, and on the main dispatcher, where a `PushRationale` and a
 *   browser's dialogs expect to be called.
 * @param installFirst offer installing the web app before push where the browser can install it.
 * @param later how long "not now" keeps an offer quiet.
 */
public class PushOffers(
    private val controller: PushController,
    private val pwa: StapelPwa,
    private val sessions: SessionManager,
    private val store: PushOfferStore,
    private val pushStore: PushStore,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val rationaleBound: Boolean,
    private val installFirst: Boolean = installFirstByDefault(),
    private val later: Duration = 7.days,
) {
    private val mutableDue = MutableStateFlow<PushOffer?>(null)

    /** The offer to show now; null = nothing. */
    public val due: StateFlow<PushOffer?> = mutableDue.asStateFlow()

    /**
     * Counts the offers made. One account's [PushOffer.Push] may follow another's with nothing drawn in between:
     * the host starts each by its number.
     */
    internal val made = MutableStateFlow(0)

    /** The accounts that did something meaningful in this process: each waits for its own. */
    private val armed = MutableStateFlow<Set<String>>(emptySet())
    private val lock = Mutex()

    // Guarded by lock.
    private val settled = mutableSetOf<Pair<String, String>>()
    private var running: PushOffer? = null
    private val unanswered = mutableMapOf<String, Int>()

    init {
        scope.launch {
            combine(sessions.state, controller.state, pwa.install, armed) { _, _, _, _ -> Unit }.collect { evaluate() }
        }
    }

    /**
     * The signed-in person did something meaningful (opened a screen, sent a form): offers that wait for one
     * may come to this account. Another account that signs in later waits for its own.
     */
    public fun meaningfulAction() {
        val account = account() ?: return
        armed.update { it + account }
    }

    /**
     * Answers the due [offer] with [choice] (the host calls it from a sheet's buttons, and for
     * [PushOffer.Push] when it shows, the rationale being that sheet). [OfferChoice.Accept] runs it: the
     * browser's install dialog, or [PushController.enable].
     *
     * One question, one answer: an offer with a sheet of this module is no longer [due] from the answer on, before
     * the install dialog or the registration has ended; [PushOffer.Push] stays due while it runs, its sheet being
     * the rationale's own. Until the step has ended nothing else is due and a second answer does nothing. The step
     * runs in the offers' scope: cancelling this call (the host left the screen) only stops waiting for it. It
     * belongs to the account that answered: when that account signs out or another signs in, it is cancelled, its
     * rationale goes, and nothing is kept of it. A registration that fails is told by [PushController.state], not
     * by a sheet.
     */
    public suspend fun answer(offer: PushOffer, choice: OfferChoice) {
        val account = account() ?: return
        val start = lock.withLock {
            (running == null && mutableDue.value == offer).also {
                if (it) {
                    running = offer
                    if (offer != PushOffer.Push) mutableDue.value = null
                }
            }
        }
        if (!start) return
        // Undispatched: a browser opens its dialogs only from the tap itself.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val step = launch(start = CoroutineStart.UNDISPATCHED) { carryOut(offer, choice, account) }
            val watch = launch {
                sessions.state.first { left(account) }
                step.cancel()
            }
            step.join()
            watch.cancel()
        }.join()
    }

    private suspend fun carryOut(offer: PushOffer, choice: OfferChoice, account: String) {
        var result: OfferResult = Cancelled
        try {
            result = when (choice) {
                OfferChoice.Accept -> accept(offer, account)
                OfferChoice.Later -> Answered(clock.now() + later)
                OfferChoice.Never -> Answered(Instant.DISTANT_FUTURE)
            }
            // What the next person answered on a sheet of this one's is nobody's answer.
            if (choice == OfferChoice.Accept && left(account)) result = Cancelled
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // A step that failed was answered all the same: not asked again in this process.
            result = Answered(Instant.DISTANT_PAST)
        } finally {
            withContext(NonCancellable) { finish(offer, choice, account, result) }
        }
    }

    private suspend fun finish(offer: PushOffer, choice: OfferChoice, account: String, result: OfferResult) {
        lock.withLock {
            running = null
            if (result is Answered) {
                val quiet = result.quiet
                settled += account to group(offer)
                // An answer that cannot be kept is settled for this process all the same.
                if (quiet != Instant.DISTANT_PAST) orNull { remember(offer, choice, account, quiet) }
            } else if (result == Silent) {
                // An OS that is late every time would bring the offer back for ever.
                val silences = (unanswered[account] ?: 0) + 1
                unanswered[account] = silences
                if (silences >= MAX_UNANSWERED) settled += account to group(offer)
            }
            // Settled, or not run because the permission moved meanwhile: pick again. A step its own rationale
            // cancelled stays due as it is: made anew, it would start again at once, for ever.
            if (mutableDue.value == offer && (result != Cancelled || left(account))) mutableDue.value = null
        }
        evaluate()
    }

    private suspend fun remember(offer: PushOffer, choice: OfferChoice, account: String, quiet: Instant) {
        // "Don't ask again" about push is a refusal a new device knows of too.
        if (choice == OfferChoice.Never && group(offer) == PushOffer.Push.name) orNull { pushStore.rememberTurnedOff(true) }
        // Read again, then written: another tab's answers since are kept.
        store.save(store.load() + (key(offer, account) to quiet.toEpochMilliseconds()))
    }

    /** [block], or null when it failed: a store may be unreadable (iOS before the first unlock after a restart). */
    private suspend fun <T : Any> orNull(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // Also what a browser's storage throws, which is no Exception there.
        null
    }

    /** What came of an answer to an offer. */
    private sealed interface OfferResult

    /** Settled, and quiet until [quiet] ([Instant.DISTANT_PAST] = not quieted). */
    private class Answered(val quiet: Instant) : OfferResult

    /** Not run: the permission moved meanwhile. */
    private data object Moved : OfferResult

    /** Not run: the OS did not answer this call, whatever another reader has learned since. */
    private data object Silent : OfferResult

    /** Cut off, or its account is gone: nobody answered. */
    private data object Cancelled : OfferResult

    /** Runs an offer [account] accepted. */
    private suspend fun accept(offer: PushOffer, account: String): OfferResult = when (offer) {
        PushOffer.Install -> Answered(if (pwa.requestInstall() == InstallOutcome.Accepted) Instant.DISTANT_PAST else clock.now() + later)
        PushOffer.InstallManual -> Answered(clock.now() + later)
        // The live permission, not the cached state: allowed meanwhile (site settings, another tab), the push
        // step would turn push on with no tap; denied meanwhile, turning it on asks nothing and helps nothing.
        // Not run: the next pick shows the offer that fits now. An OS that does not say is not a "not now": the
        // offer comes back when it has answered.
        PushOffer.Push -> when (livePermission()) {
            null -> Silent
            PushPermission.NotDetermined -> {
                val state = enable(account)
                when {
                    state == null -> Cancelled
                    !state.permissionKnown -> Silent
                    // "Not now" in the rationale: the same as here.
                    state.permission == PushPermission.NotDetermined -> Answered(clock.now() + later)
                    else -> Answered(Instant.DISTANT_PAST)
                }
            }
            else -> Moved
        }
        PushOffer.TurnOn -> when (livePermission()?.allowsDelivery) {
            null -> Silent
            true -> when (enable(account)?.permissionKnown) {
                null -> Cancelled
                true -> Answered(Instant.DISTANT_PAST)
                false -> Silent
            }
            false -> Moved
        }
    }

    /**
     * [PushController.enable] for [account], null when it is not the one signed in any more: the controller acts
     * for whoever is, and turning push on forgets that account's opt-out.
     */
    private suspend fun enable(account: String): PushState? = if (account() == account) controller.enable() else null

    /** True once [account] is known to be gone. A session whose state is being asked for may still be its. */
    private fun left(account: String): Boolean = when (val session = sessions.state.value) {
        is SessionState.Authenticated -> session.accountId != account
        is SessionState.Anonymous, is SessionState.Unauthenticated -> true
        SessionState.Initializing, SessionState.Undetermined -> false
    }

    /** The OS permission now, null when the OS did not answer. */
    private suspend fun livePermission(): PushPermission? =
        controller.currentPermission().takeIf { controller.state.value.permissionKnown }

    private fun account(): String? = (sessions.state.value as? SessionState.Authenticated)?.accountId

    private suspend fun evaluate() {
        val account = account()
        // A store that cannot be read may hold an opt-out or a "don't ask again": no offer.
        val next = if (account == null) null else orNull { pick(account) }
        lock.withLock {
            if (running != null && account != null) return
            if (mutableDue.value == next) return
            if (next != null) made.value++
            mutableDue.value = next
        }
    }

    private suspend fun pick(account: String): PushOffer? {
        val push = pushOffer(account)
        val acted = account in armed.value
        val candidates = when (pwa.install.value) {
            PwaInstall.Installed -> listOfNotNull(push)
            PwaInstall.Prompt -> when {
                !acted -> emptyList()
                installFirst -> listOfNotNull(PushOffer.Install, push)
                else -> listOfNotNull(push)
            }
            PwaInstall.IosManual -> if (acted) listOf(PushOffer.InstallManual) else emptyList()
            PwaInstall.Unsupported -> if (acted) listOfNotNull(push) else emptyList()
        }
        val now = clock.now().toEpochMilliseconds()
        return lock.withLock {
            val answered = store.load()
            candidates.firstOrNull { offer ->
                (account to group(offer)) !in settled && (answered[key(offer, account)] ?: 0L) <= now
            }
        }
    }

    /** The push offer that would help this account now, or null. */
    private suspend fun pushOffer(account: String): PushOffer? {
        val push = controller.state.value
        // Not known: nothing new is offered; an offer on screen stays (answering it asks the OS again).
        if (!push.permissionKnown && mutableDue.value?.let(::group) != PushOffer.Push.name) return null
        val helps = push.availability == ProviderAvailability.Ready &&
            !(push.enabled && push.permission.allowsDelivery) &&
            push.permission != PushPermission.Denied && push.permission != PushPermission.Unsupported
        val record = pushStore.load()
        if (!helps || account in record.optedOut || record.installationOptedOut) return null
        return when {
            push.permission == PushPermission.NotDetermined -> PushOffer.Push.takeIf { rationaleBound }
            else -> PushOffer.TurnOn
        }
    }

    /** One answer covers both push offers: "not now" to the rationale is "not now" to turning push on. */
    private fun group(offer: PushOffer): String = if (offer == PushOffer.TurnOn) PushOffer.Push.name else offer.name

    private fun key(offer: PushOffer, account: String): String = "${group(offer)}:$account"
}

/** How many times in a process and per account an accepted push offer comes back because the OS did not answer. */
private const val MAX_UNANSWERED = 3

/** True where installing the web app comes before push by default: an Android browser. */
internal expect fun installFirstByDefault(): Boolean
