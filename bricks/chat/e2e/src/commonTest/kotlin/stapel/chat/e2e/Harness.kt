package stapel.chat.e2e

import stapel.chat.api.model.CreateConversationRequestKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import stapel.auth.AuthConfig
import stapel.auth.StapelAuth
import stapel.auth.api.AuthApiClient
import stapel.auth.model.OtpChannel
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.auth.session.AuthTokenRefresher
import stapel.cache.ManagedStapelCache
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.session.CacheSessionBinding
import stapel.chat.ChatConfig
import stapel.chat.ChatDependencies
import stapel.chat.StapelChat
import stapel.chat.api.ChatApi
import stapel.chat.api.ChatApiClient
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.CreateConversationRequest
import stapel.config.ClientInfo
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.mvi.PresenterContext
import stapel.network.NetworkDependencies
import stapel.network.RequestAuthenticator
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.di.apiOrigins
import stapel.network.platformTransport
import stapel.realtime.CredentialExpiry
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeDependencies
import stapel.realtime.RealtimeSocket
import stapel.realtime.RealtimeTransport
import stapel.realtime.SocketEvent
import stapel.realtime.SocketOpen
import stapel.realtime.SocketRequest
import stapel.realtime.platformRealtimeTransport
import stapel.result.StapelResult
import stapel.runtime.randomIdGenerator
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionHint
import stapel.session.SessionManager
import stapel.session.platformSessionHint
import stapel.session.vault.InMemoryTokenVault
import stapel.wire.WireJson
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** The engine under test: `OkHttp` on the JVM, `Darwin` on the iOS simulator. */
internal expect val ENGINE: String

/** The platform the client says it is. */
internal expect val PLATFORM: stapel.config.ClientPlatform

/** The stand under test (bricks/chat/e2e/stand/stand.sh up). */
internal object Stand {
    /** Main instance: replay window 5. */
    val baseUrl: String = E2E_BASE_URL.ifEmpty { error("run with -Pstapel.e2e.baseUrl=<stand url>") }

    /** Short instance: 5-second access token, 2-second heartbeat (closes 4401 after `exp`); null when not given. */
    val shortBaseUrl: String? = E2E_SHORT_BASE_URL.ifEmpty { null }

    /** stapel-auth's mock OTP code (prototype posture). */
    const val MOCK_CODE: String = "0000"

    /** `STAPEL_REALTIME["MAX_REPLAY"]` on the stand. */
    const val REPLAY_WINDOW: Int = 5

    fun email(): String = "e2e+chat-${Uuid.random()}@example.com"
}

/** Runs [block] on real time (network waits must not be virtual) with a generous budget. */
internal fun e2e(timeout: Duration = 3.minutes, block: suspend CoroutineScope.() -> Unit) =
    runTest(timeout = timeout) { withContext(Dispatchers.Default) { block() } }

/** Prints one observed fact, tagged with the engine, for the report. */
internal fun fact(text: String) = println("[chat-e2e][$ENGINE] $text")

/** Waits (real time) until [predicate] holds for the flow's value. */
internal suspend fun <T> StateFlow<T>.await(timeout: Duration = 20.seconds, predicate: (T) -> Boolean): T =
    try {
        withTimeout(timeout) { first(predicate) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("timed out after $timeout; last value: $value", e)
    }

internal fun <T, E : stapel.result.StapelError> StapelResult<T, E>.ok(what: String): T = when (this) {
    is StapelResult.Ok -> value
    is StapelResult.Err -> throw AssertionError("$what failed: $error")
}

/** One inbound event as the engine delivered it. */
internal sealed interface Seen {
    val url: String

    data class Opened(override val url: String, val bearer: Boolean) : Seen
    data class Rejected(override val url: String, val status: Int) : Seen
    data class Failed(override val url: String, val message: String?) : Seen
    data class Text(override val url: String, val text: String) : Seen
    data class Closed(override val url: String, val code: Int?, val reason: String?) : Seen

    /** A frame this client sent. */
    data class Sent(override val url: String, val text: String) : Seen
}

/** Wraps the platform transport and records every handshake outcome and every inbound event, in order. */
internal class RecordingTransport(private val inner: RealtimeTransport = platformRealtimeTransport()) : RealtimeTransport {
    private val _seen = MutableStateFlow<List<Seen>>(emptyList())
    val seen: StateFlow<List<Seen>> = _seen.asStateFlow()

    private fun add(event: Seen) = _seen.update { it + event }

    override suspend fun open(request: SocketRequest): SocketOpen {
        val result = inner.open(request)
        when (result) {
            is SocketOpen.Opened -> add(Seen.Opened(request.url, request.bearer != null))
            is SocketOpen.Rejected -> add(Seen.Rejected(request.url, result.status))
            is SocketOpen.Failed -> add(Seen.Failed(request.url, result.message))
        }
        if (result !is SocketOpen.Opened) return result
        val socket = result.socket
        return SocketOpen.Opened(
            object : RealtimeSocket {
                override suspend fun receive(): SocketEvent {
                    val event = socket.receive()
                    when (event) {
                        is SocketEvent.Text -> add(Seen.Text(request.url, event.text))
                        is SocketEvent.Closed -> add(Seen.Closed(request.url, event.code, event.reason))
                    }
                    return event
                }

                override suspend fun send(text: String): Boolean {
                    add(Seen.Sent(request.url, text))
                    return socket.send(text)
                }

                override suspend fun close() = socket.close()
            },
        )
    }

    fun texts(url: String): List<String> = seen.value.filterIsInstance<Seen.Text>().filter { it.url == url }.map { it.text }

    fun clear() = _seen.update { emptyList() }
}

/** A fixed credential, for handshakes made outside a session (garbage tokens, no token). */
internal class FixedAuthenticator(private val token: String?) : RequestAuthenticator {
    var refreshes: Int = 0
        private set

    override suspend fun accessToken(): String? = token

    override suspend fun refresh(failedToken: String?): stapel.network.RefreshVerdict {
        refreshes += 1
        return if (token == null) stapel.network.RefreshVerdict.NoSession else stapel.network.RefreshVerdict.Refreshed(token)
    }
}

/**
 * Hands out [stale] until the first refresh, which goes to the real session ([session]); afterwards the
 * session's own token. Makes "the handshake carried an expired token" a real server event.
 */
internal class StaleFirstAuthenticator(private val stale: String, private val session: RequestAuthenticator) : RequestAuthenticator {
    var refreshes: Int = 0
        private set

    override suspend fun accessToken(): String? = if (refreshes == 0) stale else session.accessToken()

    override suspend fun credential(): stapel.network.SessionCredential? {
        val current = session.credential()
        return if (refreshes == 0) stapel.network.SessionCredential.Bearer(stale, current?.session, current?.accountId) else current
    }

    override suspend fun refresh(failedToken: String?): stapel.network.RefreshVerdict {
        refreshes += 1
        return session.refresh(failedToken)
    }
}

/** The session's authenticator, counting the refreshes the realtime client asks for. */
internal class CountingAuthenticator(private val inner: RequestAuthenticator) : RequestAuthenticator {
    var refreshes: Int = 0
        private set

    override suspend fun accessToken(): String? = inner.accessToken()

    override suspend fun credential(): stapel.network.SessionCredential? = inner.credential()

    override fun caller(): stapel.network.SessionCaller? = inner.caller()

    override suspend fun settleIdentity() = inner.settleIdentity()

    override val identityChanges get() = inner.identityChanges

    override suspend fun recheckIdentity(refused: stapel.network.SessionCredential) = inner.recheckIdentity(refused)

    override suspend fun refresh(failedToken: String?): stapel.network.RefreshVerdict {
        refreshes += 1
        return inner.refresh(failedToken)
    }
}

/**
 * One app installation against the stand: the pipeline over the platform engine, a session manager with
 * an in-memory vault (with [cookies], the web's cookie session instead: no token kept, the browser's jar
 * holds the httpOnly cookies, credentials included for the stand's origin only), the cache bound to the session, the auth façade (sign-in by the mock e-mail code),
 * the realtime client over the platform WebSocket transport (recorded) and the chat library. [renewal]
 * off leaves the realtime client to the server's 4401 (no renewal ahead of the token's `exp`).
 */
internal class Device(
    val name: String,
    val baseUrl: String = Stand.baseUrl,
    pageSize: Int = 50,
    renewal: Boolean = true,
    cookies: Boolean = false,
) : AutoCloseable {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val environment = StapelEnvironment.single(
        name = "e2e",
        baseUrl = baseUrl,
        posture = Posture.Prototype,
        client = ClientInfo(
            appId = "stapel.chat.e2e",
            appVersion = "0.0.0",
            build = "e2e",
            platform = PLATFORM,
            osName = ENGINE,
            osVersion = "e2e",
            deviceModel = name,
            sdkVersion = "e2e",
        ),
    )
    private val network = NetworkDependencies(environment, Clock.System, randomIdGenerator())
    private val http = if (cookies) platformTransport(cookieOrigins = apiOrigins(environment)) else platformTransport()
    private val bareAuth = AuthApiClient(StapelTransport(network, transport = http))
    val sessions: SessionManager = SessionManager(
        SessionDependencies(InMemoryTokenVault(), scope, Clock.System, hint = if (cookies) platformSessionHint() else SessionHint.Absent),
        AuthTokenRefresher(bareAuth),
        SessionConfig(
            proactiveRefreshWindow = 1.seconds,
            mode = if (cookies) SessionMode.HttpOnlyCookies else SessionMode.BearerTokens,
        ),
    )
    private val transport = StapelTransport(network, authenticator = sessions.authenticator, transport = http)
    val cache: ManagedStapelCache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = Clock.System))
    private val binding = CacheSessionBinding(cache, sessions, scope)
    val auth = StapelAuth(AuthApiClient(transport), sessions, cache, scope, AuthConfig())
    val sockets = RecordingTransport()
    val socketAuth = CountingAuthenticator(sessions.authenticator)
    val realtime: RealtimeClient = RealtimeClient(
        RealtimeDependencies(
            sockets,
            socketAuth,
            apiOrigins(environment),
            scope,
            Clock.System,
            Random(Clock.System.now().toEpochMilliseconds()),
            if (renewal) CredentialExpiry.Jwt else CredentialExpiry.None,
        ),
    )
    val api: ChatApi = ChatApiClient(transport)
    var userId: String? = null
        private set
    val chat = StapelChat(
        ChatDependencies(api, cache, realtime, scope, Clock.System, randomIdGenerator()),
        ChatConfig(socketBaseUrl = { baseUrl }, viewer = { userId }, pageSize = pageSize),
    )

    /** Registers a fresh account by e-mail with the stand's mock code; returns its id. */
    suspend fun signIn(email: String = Stand.email()): String {
        auth.session.restore()
        val p = OtpSignInPresenter(auth, PresenterContext(scope))
        p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, email))
        val sent = p.state.await { it is OtpSignInState.CodeSent || it is OtpSignInState.RequestFailed || it is OtpSignInState.Locked }
        check(sent is OtpSignInState.CodeSent) { "$name: code request failed: $sent" }
        p.dispatch(OtpSignInIntent.SubmitCode(Stand.MOCK_CODE))
        val done = p.state.await { it is OtpSignInState.Done || (it is OtpSignInState.CodeSent && it.error != null) }
        check(done is OtpSignInState.Done) { "$name: sign-in failed: $done" }
        val id = done.outcome.user.id
        userId = id
        return id
    }

    suspend fun accessToken(): String = checkNotNull(sessions.authenticator.accessToken()) { "$name has no session" }

    /** A direct conversation with [other] (get-or-create on the server). */
    suspend fun directWith(other: Device): ConversationResponse =
        api.createConversations(CreateConversationRequest(kind = CreateConversationRequestKind.Direct, participantIds = listOf(checkNotNull(other.userId))))
            .ok("$name: create direct conversation")

    override fun close() {
        realtime.close()
        binding.close()
        scope.cancel()
    }
}

/** Signs [count] fresh devices in on [baseUrl] and runs [block]; every device is closed afterwards. */
internal suspend fun withDevices(
    count: Int,
    baseUrl: String = Stand.baseUrl,
    pageSize: Int = 50,
    renewal: Boolean = true,
    block: suspend (List<Device>) -> Unit,
) {
    val devices = (1..count).map { Device("device-$it", baseUrl, pageSize, renewal) }
    try {
        devices.forEach { it.signIn() }
        block(devices)
    } finally {
        devices.forEach { it.close() }
    }
}
