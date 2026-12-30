package stapel.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import stapel.config.StapelEnvironment
import stapel.result.InternalStapelApi
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.warn
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Whether a service is told the account a request or a socket is made as, and why. */
public enum class ExpectedAccountState {
    /** It is: the service says it checks it, or it is on the page's own origin, where one that does not ignores it. */
    Active,

    /** It is not: the service answered, and does not say it checks it. */
    InactiveNotReported,

    /** It is not: the service's version address gave no answer. Asked again a minute later at the earliest. */
    InactiveUnknown,

    /**
     * It is not: this is a web page, and the service is on another origin, where the browser refuses every request with a
     * header that is not in `Access-Control-Allow-Headers`. Only the host knows whether it is
     * ([ExpectedAccount.services]).
     */
    InactiveCrossOrigin,

    /** It is: the host's configuration says so ([ExpectedAccount.services], or [ExpectedAccount.whenUnknown] and no answer). */
    ForcedOn,

    /** It is not: the host's configuration says so ([ExpectedAccount.services]). */
    ForcedOff,

    /**
     * A call set the header itself, and it was taken off: [ExpectedAccountServices] alone decides who is told. Stays until
     * the process ends, over any other state, and changes nothing about what is sent. Remove the header from the app, and
     * the state is the service's own again.
     */
    HostHeaderRemoved,
}

/**
 * Which services are told the expected account ([ExpectedAccount]): the one switch of the header on requests and of the
 * query parameter on sockets. `networkModule()` binds one for the app; show [states] where the app shows what its
 * backend can do.
 *
 * A service is told when [ExpectedAccount.services] says so, or by itself: in a browser, when it is on the page's own
 * origin (it is not asked first), and outside one when it reports the flag. Every other outcome
 * is in [states], and one that leaves the check off without the service or the host having said so is logged once a service.
 *
 * @param config null turns the check off everywhere.
 * @param environment where each service answers.
 * @param support asks a service; null asks none.
 * @param scope the app's scope: a question outlives the call that asked it.
 */
public class ExpectedAccountServices internal constructor(
    private val config: ExpectedAccount?,
    private val environment: StapelEnvironment,
    private val support: ExpectedAccountSupport?,
    private val scope: CoroutineScope?,
    private val clock: Clock,
    private val logger: StapelLogger,
    /** The page's origin; null outside a browser. */
    private val page: String?,
) {
    public constructor(
        config: ExpectedAccount?,
        environment: StapelEnvironment,
        support: ExpectedAccountSupport?,
        scope: CoroutineScope,
        clock: Clock,
        logger: StapelLogger = NoopLogger,
    ) : this(config, environment, support, scope, clock, logger, browserPageOrigin())

    private class Question(val answer: CompletableDeferred<Boolean?>, val at: Instant, val again: Boolean)

    private val lock = Mutex()
    private val questions = mutableMapOf<String, Question>()

    /** What was decided for each service; [mutableStates] is this under the marks of [hostHeaderRemoved]. */
    private val decided = MutableStateFlow(
        config?.services.orEmpty().mapValues { (_, on) -> if (on) ExpectedAccountState.ForcedOn else ExpectedAccountState.ForcedOff },
    )
    private val mutableStates = MutableStateFlow(decided.value)

    /**
     * By service (module name): the ones the host decided for, and every other one from the moment it is decided, which is
     * around its first write or socket. Empty when the check is off. [ExpectedAccountState.HostHeaderRemoved] stands over the
     * decision of a service the app sets the header for itself.
     */
    public val states: StateFlow<Map<String, ExpectedAccountState>> = mutableStates.asStateFlow()

    /**
     * Whether [service] is told now. [path] is one of its canonical paths; [wait] is how long an answer that may turn it on
     * is waited for, the first time the service is asked. Nothing is waited for where the answer would change nothing.
     */
    @InternalStapelApi
    public suspend fun tells(service: String, path: String = "/$service/api/v1/", wait: Duration = Duration.ZERO): Boolean {
        val rule = config ?: return false
        rule.services[service]?.let { return it }
        if (crossOrigin(service)) {
            settle(service, ExpectedAccountState.InactiveCrossOrigin, "is on another origin than the page")
            return false
        }
        if (page != null) {
            settle(service, ExpectedAccountState.Active)
            return true
        }
        val question = lock.withLock {
            val last = questions[service]
            if (last != null && !last.isDue()) last else ask(service, path, again = last != null).also { questions[service] = it }
        }
        val answer = when {
            question.answer.isCompleted -> question.answer.await()
            rule.whenUnknown || question.again || !wait.isPositive() -> null
            else -> withTimeoutOrNull(wait) { question.answer.await() }
        }
        return answer ?: rule.whenUnknown
    }

    private suspend fun Question.isDue(): Boolean = answer.isCompleted && answer.await() == null && clock.now() - at >= ASK_AGAIN

    /** Under [lock]. */
    private suspend fun ask(service: String, path: String, again: Boolean): Question {
        val question = Question(CompletableDeferred(), clock.now(), again)
        val url = versionAddress(service, path)
        if (support == null || scope == null || url == null) {
            answered(service, null)
            question.answer.complete(null)
        } else {
            scope.launch {
                var said: Boolean? = null
                try {
                    said = withTimeoutOrNull(PATIENCE) { support.checks(service, url) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // As good as no answer.
                } finally {
                    answered(service, said)
                    question.answer.complete(said)
                }
            }
        }
        return question
    }

    private fun answered(service: String, checks: Boolean?) = when {
        checks == true -> settle(service, ExpectedAccountState.Active)
        checks == false -> settle(service, ExpectedAccountState.InactiveNotReported)
        config?.whenUnknown == true -> settle(service, ExpectedAccountState.ForcedOn)
        else -> settle(service, ExpectedAccountState.InactiveUnknown, "did not say whether it checks it")
    }

    private fun settle(service: String, state: ExpectedAccountState, unsaid: String? = null) {
        var first = false
        decided.update { known ->
            first = unsaid != null && known[service] != state
            if (known[service] == state) known else known + (service to state)
        }
        mutableStates.update { known ->
            if (known[service] == state || known[service] == ExpectedAccountState.HostHeaderRemoved) known else known + (service to state)
        }
        if (first) {
            logger.warn(TAG) {
                "requests and sockets of '$service' do not name their account: the service $unsaid. " +
                    "ExpectedAccount(services = mapOf(\"$service\" to true)) turns it on, false settles it as off"
            }
        }
    }

    /** A call to [service] set the header itself and it was taken off. Decides nothing: [tells] does not look at it. */
    internal fun hostHeaderRemoved(service: String) {
        var first = false
        mutableStates.update { known ->
            first = known[service] != ExpectedAccountState.HostHeaderRemoved
            if (first) known + (service to ExpectedAccountState.HostHeaderRemoved) else known
        }
        if (first) {
            logger.warn(TAG) {
                "the app sets ${config?.header ?: ExpectedAccount.DEFAULT_HEADER} on calls to '$service' itself, and it is taken off: " +
                    "only the library sends it, to services that are told. Remove it from the app; " +
                    "ExpectedAccount(services = mapOf(\"$service\" to true)) tells '$service' whatever it reports"
            }
        }
    }

    private fun versionAddress(service: String, path: String): String? = try {
        versionUrl(service, path, environment::url)
    } catch (_: IllegalStateException) {
        null
    }

    private fun crossOrigin(service: String): Boolean {
        val own = page ?: return false
        val endpoint = try {
            environment.endpoint(service).origin
        } catch (_: IllegalStateException) {
            // Nobody to compare with, and nobody to ask either.
            return false
        }
        val origin = WebUrl.parse(own)?.origin
        return origin == null || origin != WebUrl.parse(endpoint)?.origin
    }

    /** Holder of [COOKIE_WAIT]. */
    @InternalStapelApi
    public companion object {
        /**
         * [tells]'s wait of a cookie session, whose request may be another account's by the time it arrives. A bearer is
         * whose it is and waits for nothing.
         */
        public val COOKIE_WAIT: Duration = 1.seconds

        private val PATIENCE = 5.seconds
        private val ASK_AGAIN = 1.minutes
        private const val TAG = "stapel.network"
    }
}

/** The origin of the page this runs in, empty when it has none to compare with; null outside a browser. */
internal expect fun browserPageOrigin(): String?
