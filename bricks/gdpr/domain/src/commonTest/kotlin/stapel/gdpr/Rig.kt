@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.gdpr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.koin.core.Koin
import org.koin.core.KoinApplication
import org.koin.dsl.module
import stapel.config.Posture
import stapel.di.stapelKoin
import stapel.gdpr.di.GdprQualifiers
import stapel.gdpr.di.gdprModule
import stapel.network.HttpTransport
import stapel.network.SessionMode
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.di.networkModule
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionEnd
import stapel.session.SessionEvent
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SignInIdentifier
import stapel.session.SignInIdentifiers
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.testing.FakeTransport
import stapel.testing.RecordingLogger
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal val GRACE_END: Instant = Instant.parse("2026-02-14T10:00:00Z")

/** An unsigned access token of [user]; the session reads whose it is from it. */
internal fun jwt(user: String): String {
    fun part(json: String) = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(json.encodeToByteArray())
    return part("""{"alg":"none"}""") + "." + part("""{"user_id":"$user"}""") + ".x"
}

internal fun email(value: String) = SignInIdentifier(SignInIdentifier.Kind.Email, value)
internal fun phone(value: String) = SignInIdentifier(SignInIdentifier.Kind.Phone, value)
internal fun username(value: String) = SignInIdentifier(SignInIdentifier.Kind.Username, value)

/** The gdpr service and the account it disables, as the 0.10.3 contract and its source describe them. */
internal class ClosureServer {
    /** user → closure token, for every closure that runs. */
    val running = mutableMapOf<String, String>()
    val cancelled = mutableSetOf<String>()
    var graceEndsAt = GRACE_END.toString()

    /** Replaces the answer of one call, after or instead of what the server does; null = the real one. */
    var closeAnswer: ((WireRequest) -> WireOutcome?)? = null
    var statusAnswer: ((WireRequest) -> WireOutcome?)? = null
    var cancelAnswer: ((WireRequest) -> WireOutcome?)? = null

    /** The close is carried out and its answer is lost. */
    var loseCloseAnswer = false
    var loseCancelAnswer = false

    val transport = FakeTransport().apply { fallback = ::answer }

    fun sent(suffix: String): List<WireRequest> = transport.requests.filter { it.url.substringBefore('?').endsWith(suffix) }
    val closes: List<WireRequest> get() = sent("/user/account/close")
    val cancels: List<WireRequest> get() = sent("/user/account/cancel-close")
    val statuses: List<WireRequest> get() = sent("/user/account/close/status")

    fun disabled(user: String) = user in running

    fun start(user: String): String {
        cancelled -= user
        return "closure-secret-$user".also { running[user] = it }
    }

    private fun answer(request: WireRequest): WireOutcome {
        val path = request.url.substringBefore('?')
        val bearer = request.header("Authorization")?.substringAfter(' ')?.let { token -> USERS.first { jwt(it) == token } }
        val token = request.header("X-Closure-Token")
        val byToken = (running.entries.map { it.value to it.key } + cancelled.map { "closure-secret-$it" to it }).firstOrNull { it.first == token }?.second
        if (bearer != null && disabled(bearer)) return refusal(401, "error.401.account_disabled")
        return when {
            path.endsWith("/user/account/close") -> closeAnswer?.invoke(request) ?: when {
                bearer == null -> refusal(401, "error.401.not_authenticated")
                else -> {
                    val issued = start(bearer)
                    if (loseCloseAnswer) lost() else json(202, dto("grace", issued))
                }
            }
            path.endsWith("/user/account/close/status") -> statusAnswer?.invoke(request) ?: when {
                token != null -> if (byToken == null) refusal(401, "error.401.gdpr.closure_token_invalid") else json(200, dto(if (disabled(byToken)) "grace" else "cancelled"))
                bearer != null -> refusal(404, "error.404.gdpr.no_active_closure")
                else -> refusal(401, "error.401.not_authenticated")
            }
            path.endsWith("/user/account/cancel-close") -> cancelAnswer?.invoke(request) ?: when {
                byToken == null -> refusal(401, "error.401.gdpr.closure_token_invalid")
                !disabled(byToken) -> refusal(404, "error.404.gdpr.no_active_closure")
                else -> {
                    running -= byToken
                    cancelled += byToken
                    if (loseCancelAnswer) lost() else json(200, dto("cancelled"))
                }
            }
            else -> json(200, "[]")
        }
    }

    fun dto(status: String, token: String? = null) =
        """{"status":"$status","initiated_at":"2026-01-15T10:00:00Z","grace_ends_at":"$graceEndsAt","can_cancel":${status == "grace"}${if (token == null) "" else ""","closure_token":"$token""""}}"""

    companion object {
        val USERS = listOf("anna", "boris")

        fun json(status: Int, body: String) = WireOutcome.Response(status, listOf("Content-Type" to "application/json"), body.encodeToByteArray())

        fun refusal(status: Int, code: String) = json(status, """{"localizable_error":"$code","error":"x","params":{}}""")

        fun lost() = WireOutcome.Failure(TransportFailure.ConnectionFailed("test"), requestSent = true)
    }
}

/** A vault the test can break, and that outlives the app. */
internal class TestVault : TokenVault {
    val inner = InMemoryTokenVault()
    var writesFail: () -> Boolean = { false }
    var unreadable = false
    var readThrows = false
    val writes = mutableListOf<String>()

    override suspend fun read(): VaultRead = when {
        readThrows -> error("no keychain")
        unreadable -> VaultRead.Unreadable("test")
        else -> inner.read()
    }

    override suspend fun write(session: StoredSession) {
        if (writesFail()) error("no storage")
        writes += session.tokens.accessToken
        inner.write(session)
    }

    override suspend fun clear() = inner.clear()

    suspend fun text(): String = (inner.read() as? VaultRead.Present)?.session?.tokens?.accessToken.orEmpty()
}

/** Where the library runs, as far as it asks. */
internal enum class Place {
    /**
     * The same on every platform: a browser's page may send the token to the API's origin (Karma's page and `api.test` are
     * two origins), and the closures are kept in the rig's vault, which outlives the app.
     */
    Pinned,

    /** What `gdprModule()` finds on the platform the tests run on. */
    Platform,
}

/** The library on the real session manager and network pipeline. [restart] is a new process on the same device. */
internal class Rig(
    private val scope: TestScope,
    private val options: ClosureOptions = ClosureOptions(),
    private val withNames: Boolean = true,
    private val place: Place = Place.Pinned,
    private val api: String = "https://api.test/",
) {
    val server = ClosureServer()
    val vault = TestVault()
    private val sessionVault = InMemoryTokenVault()
    val logger = RecordingLogger()
    var names: suspend (String) -> StapelResult<Set<SignInIdentifier>, StapelError> = { StapelResult.Ok(setOf(email("$it@example.com"), phone("+1 555 010-00${it.length}"))) }
    var hold: CompletableDeferred<Unit>? = null
    var held: String = "/close"
    val ends = mutableListOf<SessionEnd>()
    private var process: Job = SupervisorJob()
    private lateinit var app: KoinApplication
    val koin: Koin get() = app.koin
    val closure: AccountClosure get() = koin.get()
    val sessions: SessionManager get() = koin.get()

    private val wire = object : HttpTransport by server.transport {
        override suspend fun send(request: WireRequest): WireOutcome {
            val answer = server.transport.send(request)
            if (request.url.endsWith(held)) hold?.await()
            return answer
        }
    }

    init {
        start()
    }

    private fun start() {
        process = SupervisorJob(scope.backgroundScope.coroutineContext[Job])
        val appScope = CoroutineScope(scope.backgroundScope.coroutineContext + process)
        app = stapelKoin(
            modules = listOfNotNull(
                runtimeModule(object : PlatformContext {}),
                networkModule(testEnvironment(api, if (api.startsWith("https:")) Posture.Live else Posture.Prototype)),
                sessionModule(SessionConfig(mode = SessionMode.BearerTokens)),
                module {
                    single<TokenRefresher> {
                        TokenRefresher { pair ->
                            val user = ClosureServer.USERS.first { jwt(it) == pair.accessToken }
                            if (server.disabled(user)) RefreshOutcome.Rejected(SessionEnd.AccountDisabled) else RefreshOutcome.Transient("tests")
                        }
                    }
                },
                gdprModule(if (place == Place.Pinned) options.allowedAcrossOrigins() else options),
                if (withNames) module { single<SignInIdentifiers> { SignInIdentifiers { names(it) } } } else null,
            ),
            overrides = listOfNotNull(
                testOverridesModule(
                    appScope = appScope, dispatchers = TestDispatchers(StandardTestDispatcher(scope.testScheduler)),
                    transport = wire, vault = sessionVault, logger = logger,
                ),
                module { single<TokenVault>(GdprQualifiers.ClosureVault) { vault } }.takeIf { place == Place.Pinned },
            ),
            global = false,
        )
        appScope.launch { sessions.events.collect { if (it is SessionEvent.Ended) ends += it.cause } }
        settle()
    }

    private fun ClosureOptions.allowedAcrossOrigins() =
        if (cancellation is ClosureCancellation.DeviceToken) ClosureOptions(addresses, ClosureCancellation.DeviceToken(allowedCrossOrigin = true), confirmation) else this

    fun settle() = scope.runCurrent()

    /** Long enough for every repeat of a read. */
    fun waitOut() {
        scope.advanceTimeBy(60.seconds)
        settle()
    }

    /** The process dies; nothing it was doing goes on. */
    fun kill() {
        process.cancel()
        settle()
        app.close()
    }

    suspend fun restart() {
        kill()
        hold = null
        start()
        sessions.restore()
        settle()
    }

    suspend fun signIn(user: String = "anna") {
        sessions.restore()
        sessions.adopt(TokenPair(jwt(user), "refresh-$user"), SessionKind.Authenticated)
        settle()
    }

    /** Asks and confirms at once. */
    fun close() {
        closure.request()?.let(closure::close)
        settle()
    }

    val closing: ClosingState get() = closure.closing.value
    val onSignIn: SignInClosure get() = closure.onSignIn.value

    /** The app lets the person in as a guest. */
    suspend fun guest() {
        sessions.adopt(TokenPair(jwt("guest"), "refresh-guest"), SessionKind.Anonymous)
        settle()
    }

    fun refuse(typed: String?) = refuse(typed?.let(::email))

    fun refuse(identifier: SignInIdentifier?) {
        closure.signInRefused(identifier)
        settle()
    }

    fun cancel() {
        closure.cancel()
        settle()
    }
}

/**
 * [block] with a rig of its own, killed after it. A test of several cases calls this in one `runTest` and returns that:
 * in a browser `runTest` is a promise, and one that is not returned is not waited for.
 */
internal suspend fun TestScope.withRig(
    options: ClosureOptions = ClosureOptions(),
    withNames: Boolean = true,
    place: Place = Place.Pinned,
    api: String = "https://api.test/",
    block: suspend TestScope.(Rig) -> Unit,
) {
    val rig = Rig(this, options, withNames, place, api)
    try {
        block(rig)
    } finally {
        rig.kill()
    }
}
