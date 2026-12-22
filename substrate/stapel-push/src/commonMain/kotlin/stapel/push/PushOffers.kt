package stapel.push

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    /** The push explanation, then the OS/browser prompt from its tap: [PushController.enable] (its rationale is the sheet). */
    Push,
}

/** The person's answer to an offer. */
public enum class OfferChoice {
    /** Install / allow. */
    Accept,

    /** Not now: asked again after [PushOffers]' `later`. */
    Later,

    /** Don't ask again (for this account). */
    Never,
}

/** Where [PushOffers] keeps the answers: `<offer>:<account>` → until when it stays quiet (epoch ms). */
public interface PushOfferStore {
    /** Every recorded answer. */
    public suspend fun load(): Map<String, Long>

    /** Replaces them. */
    public suspend fun save(answers: Map<String, Long>)
}

/** A [PushOfferStore] in memory (tests, desktop). */
public class InMemoryPushOfferStore : PushOfferStore {
    /** The answers. */
    public var answers: Map<String, Long> = emptyMap()
        private set

    override suspend fun load(): Map<String, Long> = answers

    override suspend fun save(answers: Map<String, Long>) {
        this.answers = answers
    }
}

/**
 * The install-then-push flow (one controller an app mounts through `StapelPushOfferHost`): which offer is
 * due for the signed-in account, never at launch without our own sheet first, each at most once per
 * process (latched), "not now" and "don't ask again" remembered per account.
 *
 * - Web, installed and launched from the home screen: [PushOffer.Push] at once (our sheet, then the
 *   browser's prompt from its tap).
 * - Web, installable ([PwaInstall.Prompt], Android and desktop Chromium): after the first meaningful action
 *   [PushOffer.Install]; declined or unavailable, then [PushOffer.Push] (push works in a tab there).
 * - iOS Safari tab ([PwaInstall.IosManual]): only [PushOffer.InstallManual]; a tab has no web push.
 * - Any other browser, and native apps: [PushOffer.Push] after the first meaningful action.
 *
 * Push is offered only while it can help (the provider is ready, push is not on and allowed, the person did
 * not refuse in the OS) and only when [rationaleBound] (the sheet is the bound `PushRationale`, e.g.
 * `permissionsPushRationale`): without one [PushController.enable] would show the OS prompt bare.
 *
 * @param web true in a browser (the install steps apply).
 * @param later how long "not now" keeps an offer quiet.
 */
public class PushOffers(
    private val controller: PushController,
    private val pwa: StapelPwa,
    private val sessions: SessionManager,
    private val store: PushOfferStore,
    private val clock: Clock,
    scope: CoroutineScope,
    private val web: Boolean,
    private val rationaleBound: Boolean,
    private val later: Duration = 7.days,
) {
    private val mutableDue = MutableStateFlow<PushOffer?>(null)

    /** The offer to show now; null = nothing. */
    public val due: StateFlow<PushOffer?> = mutableDue.asStateFlow()

    private val armed = MutableStateFlow(false)
    private val lock = Mutex()
    private var answers: Map<String, Long>? = null

    /** Offers already shown in this process: a one-shot offer never fires twice. */
    private val shown = mutableSetOf<Pair<String, PushOffer>>()

    init {
        scope.launch {
            combine(sessions.state, controller.state, pwa.install, armed) { _, _, _, _ -> Unit }.collect { evaluate() }
        }
    }

    /** The person did something meaningful (opened a screen, sent a form): offers that wait for one may come. */
    public fun meaningfulAction() {
        armed.value = true
    }

    /**
     * Records [choice] for [offer] (the host calls it from the sheet's buttons). [OfferChoice.Accept] runs it:
     * the browser's install dialog, or [PushController.enable] (rationale, prompt, the token reported at once).
     */
    public suspend fun answer(offer: PushOffer, choice: OfferChoice) {
        val account = account() ?: return
        mutableDue.value = null
        when (choice) {
            OfferChoice.Accept -> when (offer) {
                PushOffer.Install -> if (pwa.requestInstall() != InstallOutcome.Accepted) quiet(offer, account, clock.now() + later)
                PushOffer.InstallManual -> quiet(offer, account, clock.now() + later)
                PushOffer.Push -> {
                    val state = controller.enable()
                    // "Not now" in the rationale: the same as here.
                    if (state.permission == PushPermission.NotDetermined) quiet(offer, account, clock.now() + later)
                }
            }
            OfferChoice.Later -> quiet(offer, account, clock.now() + later)
            OfferChoice.Never -> quiet(offer, account, Instant.DISTANT_FUTURE)
        }
        evaluate()
    }

    private suspend fun quiet(offer: PushOffer, account: String, until: Instant) = lock.withLock {
        val next = loaded() + (key(offer, account) to until.toEpochMilliseconds())
        answers = next
        store.save(next)
    }

    private suspend fun loaded(): Map<String, Long> = answers ?: store.load().also { answers = it }

    private fun account(): String? = (sessions.state.value as? SessionState.Authenticated)?.accountId

    private suspend fun evaluate() {
        val account = account()
        val next = if (account == null) null else pick(account)
        if (next != null) lock.withLock { shown += account!! to next }
        if (mutableDue.value != next) mutableDue.value = next
    }

    private suspend fun pick(account: String): PushOffer? {
        if (mutableDue.value != null) return mutableDue.value
        val push = controller.state.value
        val pushHelps = rationaleBound && push.availability == ProviderAvailability.Ready &&
            !(push.enabled && push.permission.allowsDelivery) &&
            push.permission != PushPermission.Denied && push.permission != PushPermission.Unsupported
        val candidates = if (!web) {
            listOfNotNull(PushOffer.Push.takeIf { pushHelps && armed.value })
        } else {
            when (pwa.install.value) {
                PwaInstall.Installed -> listOfNotNull(PushOffer.Push.takeIf { pushHelps })
                PwaInstall.Prompt -> if (armed.value) listOfNotNull(PushOffer.Install, PushOffer.Push.takeIf { pushHelps }) else emptyList()
                PwaInstall.IosManual -> if (armed.value) listOf(PushOffer.InstallManual) else emptyList()
                PwaInstall.Unsupported -> listOfNotNull(PushOffer.Push.takeIf { pushHelps && armed.value })
            }
        }
        val now = clock.now().toEpochMilliseconds()
        val answered = lock.withLock { loaded() }
        return candidates.firstOrNull { offer ->
            (account to offer) !in shown && (answered[key(offer, account)] ?: 0L) <= now
        }
    }

    private fun key(offer: PushOffer, account: String): String = "${offer.name}:$account"
}
