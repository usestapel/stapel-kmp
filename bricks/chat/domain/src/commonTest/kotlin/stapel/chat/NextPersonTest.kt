@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.audio.AudioFileFormat
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.session.CacheSessionBinding
import stapel.chat.api.ChatApiClient
import stapel.chat.api.model.ChatCapabilitiesResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.MessageResponse
import stapel.chat.api.model.PaginatedMessageResponseList
import stapel.chat.thread.ChatThread
import stapel.chat.upload.MediaUploaderQueue
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.image.ImageSource
import stapel.network.CredentialOrigins
import stapel.network.ExpectedAccount
import stapel.network.HttpTransport
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.WireBody
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeDependencies
import stapel.realtime.testing.FakeRealtimeServer
import stapel.result.ErrorEnvelope
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.IdGenerator
import stapel.session.CookieStatus
import stapel.session.LogoutHook
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.CallAccount
import stapel.wire.ErrorDecoder
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.OperationCall
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import stapel.wire.StoredMedia
import stapel.wire.WireJson
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What one person queued in the chat stays theirs when the next one signs in: the real pipeline, session, cache and chat,
 * with a server that takes a request for whoever its bearer or the browser's cookies name.
 */
class NextPersonTest {
    private class Arrived(val method: String, val path: String, val user: String?, val body: String) {
        override fun toString() = "$method $path as $user: $body"
    }

    private class DeviceVault : TokenVault {
        var record: StoredSession? = null

        override suspend fun read() = record?.let { VaultRead.Present(it) } ?: VaultRead.Empty

        override suspend fun write(session: StoredSession) {
            record = session
        }

        override suspend fun clear() {
            record = null
        }
    }

    /** The server, the browser's cookies and what a device keeps between two runs of the app. */
    private inner class World(val test: TestScope, val cookies: Boolean, private val checksAccount: Boolean = false, namesAccount: Boolean = true) : HttpTransport {
        val clock = test.virtualTimeClock()
        val stores = KeptStores()
        val files = AudioStorage.memory()

        /** Whose the browser's cookies are. */
        var jar: String? = null
        var down = false
        val arrived = mutableListOf<Arrived>()

        /** Requests whose path ends so are answered when the gate opens. */
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        /** False: the connection of a refresh is lost before its answer. */
        var refreshAnswers = true
        val vault = DeviceVault()
        private var seq = 0

        fun pair(user: String): TokenPair {
            val claims = """{"user_id":"$user","iat":${clock.now().epochSeconds},"exp":${(clock.now() + 15.minutes).epochSeconds}}"""
            return TokenPair("h.${Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.encodeToByteArray())}.s", "r-$user")
        }

        private fun userOf(token: String): String {
            val claims = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).decode(token.split('.')[1]).decodeToString()
            return WireJson.parseToJsonElement(claims).jsonObject.getValue("user_id").jsonPrimitive.content
        }

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val body = (request.body as? WireBody.Bytes)?.text().orEmpty()
            val refresh = path == REFRESH
            val user = when {
                cookies -> jar
                refresh -> body.trim('"').removePrefix("r-")
                else -> request.header("Authorization")?.removePrefix("Bearer ")?.let(::userOf)
            }
            arrived += Arrived(request.method, path, user, body)
            val wrong = checksAccount && request.header(ExpectedAccount.DEFAULT_HEADER).let { it != null && it != user }
            gates.entries.firstOrNull { path.endsWith(it.key) }?.let { (key, gate) ->
                gate.await()
                gates.remove(key)
            }
            return when {
                refresh && !refreshAnswers -> WireOutcome.Failure(TransportFailure.ConnectionFailed("lost"), requestSent = true)
                refresh && user != null -> ok("\"${pair(user).accessToken}\"").also { if (cookies) jar = user }
                user == null -> refused(401, "error.401.unauthorized")
                path == STATUS -> ok("\"$user\"")
                wrong -> refused(409, ExpectedAccount.DEFAULT_MISMATCH_CODE)
                path.endsWith("/capabilities") -> ok(WireJson.encodeToString(ChatCapabilitiesResponse.serializer(), capabilities()))
                request.method == "GET" && path.endsWith("/messages") -> ok(WireJson.encodeToString(PaginatedMessageResponseList.serializer(), page()))
                request.method == "GET" -> ok(WireJson.encodeToString(ConversationResponse.serializer(), conversation()))
                down -> refused(503, "error.503.unavailable")
                path == UPLOAD -> ok("\"stored-by-$user\"")
                path.endsWith("/messages") -> {
                    val sent = WireJson.parseToJsonElement(body).jsonObject
                    val row = rest(++seq, sender = user, body = sent["body"]?.jsonPrimitive?.content.orEmpty(), clientMsgId = sent.getValue("client_msg_id").jsonPrimitive.content)
                    WireOutcome.Response(201, JSON, WireJson.encodeToString(MessageResponse.serializer(), row).encodeToByteArray())
                }
                else -> refused(503, "error.503.unavailable")
            }
        }

        override fun close() {}

        val network = NetworkConfig(expectedAccount = if (checksAccount) ExpectedAccount(services = mapOf("chat" to true, "cdn" to true)) else ExpectedAccount().takeIf { namesAccount })

        /** Writes of one kind the server took, and as whom. */
        fun writes(end: String, method: String = "POST"): List<String?> = arrived.filter { it.method == method && it.path.endsWith(end) }.map { it.user }

        fun nothingOf(what: String, asUser: String = B) =
            assertTrue(arrived.none { it.user == asUser && what in it.body }, "sent as $asUser: ${arrived.filter { it.user == asUser && what in it.body }}")
    }

    /** One run of the app over [world]. */
    private class App(private val world: World) {
        val scope = CoroutineScope(world.test.backgroundScope.coroutineContext + Job(world.test.backgroundScope.coroutineContext.job))
        private val deps = NetworkDependencies(testEnvironment(), world.clock, IdGenerator { "r-${Random.nextLong()}" }, random = Random(1))
        private val bare = StapelTransport(deps, world.network, transport = world)
        val session = SessionManager(
            SessionDependencies(world.vault, scope, world.clock),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair) = ask(current.refreshToken)

                override suspend fun refreshCookies() = ask("")

                private suspend fun ask(token: String): RefreshOutcome = when (val r = bare.execute(op("refresh", "auth", REFRESH), OperationCall(body = token))) {
                    is StapelResult.Ok -> RefreshOutcome.Rotated(TokenPair(r.value, token))
                    is StapelResult.Err -> if (r.error is TransportFailure.Unauthenticated) RefreshOutcome.Rejected(SessionEnd.Expired) else RefreshOutcome.Transient(null)
                }

                override suspend fun cookieStatus(): CookieStatus = when (val r = bare.execute(op("status", "auth", STATUS, "GET"), OperationCall())) {
                    is StapelResult.Ok -> CookieStatus.Live(r.value, SessionKind.Authenticated, accessValid = true, accessExpiresAt = world.clock.now() + 15.minutes)
                    is StapelResult.Err -> if (r.error is TransportFailure.Unauthenticated) CookieStatus.SignedOut else CookieStatus.Unknown(null)
                }
            },
            SessionConfig(mode = if (world.cookies) SessionMode.HttpOnlyCookies else SessionMode.BearerTokens),
        )
        private val api: ApiTransport = StapelTransport(deps, world.network, authenticator = session.authenticator, transport = world)
        private val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = world.clock, storeFactory = world.stores))
        private val binding = CacheSessionBinding(cache, session, scope)

        fun account(): String? = (session.state.value as? SessionState.Authenticated)?.accountId

        /** As stapel-cdn's: a call made as nobody in particular is the signed-in account's. */
        val uploader = object : MediaUploader {
            override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> =
                withContext(currentCoroutineContext()[CallAccount] ?: CallAccount(account())) {
                    when (val r = api.execute(op("upload", "cdn", UPLOAD, auth = AuthRequirement.Required), OperationCall(body = file.fileName))) {
                        is StapelResult.Ok -> StapelResult.Ok(StoredMedia(r.value, "cdn"))
                        is StapelResult.Err -> r
                    }
                }
        }
        private var nextId = 0
        val chat = StapelChat(
            ChatDependencies(
                ChatApiClient(api), cache,
                RealtimeClient(RealtimeDependencies(FakeRealtimeServer(), session.authenticator, CredentialOrigins(setOf("https://api.test")), scope, world.clock, Random(3))),
                scope, world.clock, IdGenerator { "cid-${world.clock.now().toEpochMilliseconds()}-${++nextId}" }, uploader, world.files,
            ),
            ChatConfig(socketBaseUrl = { "https://api.test/" }, viewer = ::account, viewerChanges = session.state),
        )

        init {
            session.registerLogoutHook(object : LogoutHook {
                override suspend fun onSessionEnd(cause: SessionEnd) {
                    account()?.takeUnless { session.keepsUnsent(cause) }?.let { onUnsentDiscarded(it) }
                }

                override suspend fun onUnsentDiscarded(accountId: String) = chat.forgetUnsent(accountId)
            })
        }

        /** [user] signs in; the server's answer sets the browser's cookies. */
        suspend fun signIn(user: String) {
            if (world.cookies) world.jar = user
            session.adopt(world.pair(user), SessionKind.Authenticated)
            world.test.runCurrent()
            assertEquals(user, account())
        }

        suspend fun signOut() {
            if (world.cookies) world.jar = null
            session.logout()
            world.test.runCurrent()
        }

        suspend fun open(): ChatThread = chat.thread(CONV).also {
            it.open()
            world.test.runCurrent()
        }

        fun kill() {
            binding.close()
            scope.coroutineContext.job.cancel()
            world.test.runCurrent()
        }
    }

    private suspend fun World.start(user: String? = null): App = App(this).also {
        it.session.restore()
        test.runCurrent()
        if (user != null) it.signIn(user)
    }

    private fun picture() = PictureToSend(ImageSource("a-picture.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } })

    private suspend fun World.recording(): RecordedAudio {
        val handle = files.create("a-voice.m4a").also { files.write(it, byteArrayOf(7, 7, 7)) }
        return RecordedAudio(handle, AudioFileFormat.M4aAac, 4200.milliseconds, 3, listOf(0.5f), 100.milliseconds, files)
    }

    // ---- messages that wait ------------------------------------------------------------------------------------------

    private fun waiting(cookies: Boolean, signsOut: Boolean) = runTest {
        val world = World(this, cookies)
        val app = world.start(A)
        world.down = true
        val screen = app.open()
        screen.send(SECRET)
        assertEquals(1, app.chat.outbox.entries().size)
        if (signsOut) app.signOut()
        app.signIn(B)
        world.down = false
        assertEquals(emptyList(), app.chat.outbox.entries(), "shown to the next person")
        screen.flush()
        screen.markRead(3)
        screen.edit("m1", SECRET)
        screen.delete("m1")
        screen.close()
        val theirs = app.open()
        assertEquals(emptyList(), theirs.state.value.pending)
        theirs.send("from b")
        advanceTimeBy(10.minutes)
        world.nothingOf(SECRET)
        assertEquals(1, world.arrived.count { "from b" in it.body && it.user == B })
        assertEquals(emptyList(), world.arrived.filter { it.user == B && (it.path.endsWith("/read") || it.method == "DELETE") }.map { it.toString() })
        theirs.close()
        // Signed out of, it was given up; replaced, it is the writer's when they are back.
        app.signIn(A)
        app.open().flush()
        runCurrent()
        assertEquals(if (signsOut) 0 else 1, world.writes("/messages").drop(1).count { it == A })
    }

    @Test
    fun aWaitingMessageIsNeverTheNextPersonsWithABearer() = waiting(cookies = false, signsOut = false)

    @Test
    fun aWaitingMessageIsNeverTheNextPersonsWithCookies() = waiting(cookies = true, signsOut = false)

    @Test
    fun aMessageGivenUpAtTheSignOutIsNeverTheNextPersonsWithABearer() = waiting(cookies = false, signsOut = true)

    @Test
    fun aMessageGivenUpAtTheSignOutIsNeverTheNextPersonsWithCookies() = waiting(cookies = true, signsOut = true)

    private fun restarted(cookies: Boolean) = runTest {
        val world = World(this, cookies)
        val before = world.start(A)
        world.down = true
        before.open().run {
            send(SECRET)
            sendVoice(world.recording())
        }
        assertEquals(2, before.chat.outbox.entries().size)
        before.kill()
        world.down = false
        // The next start finds the other person's session on this device.
        if (cookies) world.jar = B else world.vault.record = StoredSession(world.pair(B), SessionKind.Authenticated)
        val after = world.start()
        assertEquals(B, after.account())
        assertEquals(emptyList(), after.chat.outbox.entries(), "shown to the next person")
        val theirs = after.open()
        theirs.flush()
        advanceTimeBy(10.minutes)
        assertEquals(emptyList(), theirs.state.value.pending)
        assertEquals(emptyList(), world.arrived.filter { it.user == B && it.method == "POST" && it.path != REFRESH }.map { it.toString() })
        theirs.close()
        val from = world.arrived.size
        after.signIn(A)
        after.open().flush()
        advanceTimeBy(1.minutes)
        assertEquals(emptyList(), after.chat.outbox.entries(), "the writer is back")
        val delivered = world.arrived.drop(from).filter { it.method == "POST" && it.path.endsWith("/messages") }
        assertTrue(delivered.isNotEmpty() && delivered.all { it.user == A }, "the writer is back: $delivered")
    }

    @Test
    fun afterARestartNothingWaitingIsTheNextPersonsWithABearer() = restarted(cookies = false)

    @Test
    fun afterARestartNothingWaitingIsTheNextPersonsWithCookies() = restarted(cookies = true)

    // ---- under way when the person changes ---------------------------------------------------------------------------

    /** [act] is begun while the session renews its credential; the renewal ends when the next person is signed in. */
    private fun renewing(cookies: Boolean, answered: Boolean, namesAccount: Boolean = true, act: suspend (World, App, ChatThread) -> Unit) = runTest {
        val world = World(this, cookies, namesAccount = namesAccount)
        val app = world.start(A)
        val screen = app.open()
        advanceTimeBy(15.minutes - 5.seconds)
        val gate = CompletableDeferred<Unit>()
        world.gates[REFRESH] = gate
        world.refreshAnswers = answered
        val from = world.arrived.size
        app.scope.launch { act(world, app, screen) }
        runCurrent()
        assertEquals(listOf(REFRESH), world.arrived.drop(from).map { it.path }, "it waits for the renewal")
        app.signIn(B)
        val after = world.arrived.size
        gate.complete(Unit)
        advanceTimeBy(1.seconds)
        val carriedOut = world.arrived.drop(after).filter { it.user == B && it.method != "GET" && it.path != REFRESH }
        assertEquals(emptyList(), carriedOut.map { it.toString() }, "a's, done as b")
    }

    private val message: suspend (World, App, ChatThread) -> Unit = { _, _, screen -> screen.send(SECRET) }
    private val voice: suspend (World, App, ChatThread) -> Unit = { world, _, screen -> screen.sendVoice(world.recording()) }
    private val marks: suspend (World, App, ChatThread) -> Unit = { _, _, screen -> screen.markRead(3) }
    private val removal: suspend (World, App, ChatThread) -> Unit = { _, _, screen -> screen.delete("m1") }
    private val upload: suspend (World, App, ChatThread) -> Unit = { _, app, _ ->
        MediaUploaderQueue(app.uploader, app.scope, { CallAccount(app.account()) }).add(listOf(picture()))
    }

    @Test
    fun aMessageBegunBeforeAnAnsweredRenewalIsNotTheNextPersonsWithABearer() = renewing(cookies = false, answered = true, act = message)

    @Test
    fun aMessageBegunBeforeAnAnsweredRenewalIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = true, act = message)

    @Test
    fun aMessageBegunBeforeALostRenewalIsNotTheNextPersonsWithABearer() = renewing(cookies = false, answered = false, act = message)

    @Test
    fun aMessageBegunBeforeALostRenewalIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, act = message)

    @Test
    fun aRecordingBegunBeforeALostRenewalIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, act = voice)

    @Test
    fun aReadMarkBegunBeforeALostRenewalIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, act = marks)

    @Test
    fun aDeletionBegunBeforeALostRenewalIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, act = removal)

    @Test
    fun aPictureBegunBeforeALostRenewalIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, act = upload)

    /** An app that has the expected-account header off ([NetworkConfig.expectedAccount] null) has no other check to lean on. */
    @Test
    fun aMessageOfAnAppWithoutTheAccountHeaderIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, namesAccount = false, act = message)

    @Test
    fun aRecordingOfAnAppWithoutTheAccountHeaderIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, namesAccount = false, act = voice)

    @Test
    fun aPictureOfAnAppWithoutTheAccountHeaderIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, namesAccount = false, act = upload)

    @Test
    fun aReadMarkOfAnAppWithoutTheAccountHeaderIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, namesAccount = false, act = marks)

    @Test
    fun aDeletionOfAnAppWithoutTheAccountHeaderIsNotTheNextPersonsWithCookies() = renewing(cookies = true, answered = false, namesAccount = false, act = removal)

    /** A server that checks the account refuses what arrives as somebody else: nothing of it is carried out. */
    @Test
    fun aServerThatChecksTheAccountCarriesOutNothingAsTheNextPerson() = runTest {
        val world = World(this, cookies = true, checksAccount = true)
        val app = world.start(A)
        val screen = app.open()
        advanceTimeBy(15.minutes - 5.seconds)
        val gate = CompletableDeferred<Unit>()
        world.gates[REFRESH] = gate
        world.refreshAnswers = false
        app.scope.launch { screen.send(SECRET) }
        runCurrent()
        app.signIn(B)
        world.refreshAnswers = true
        gate.complete(Unit)
        advanceTimeBy(1.seconds)
        // The late answer made the browser's cookies the writer's again: the app is theirs too, and nothing went as the next person.
        assertEquals(listOf<String?>(A, A), listOf(world.jar, app.account()))
        world.nothingOf(SECRET)
        screen.close()
        app.signIn(A)
        val mine = app.open()
        mine.flush()
        advanceTimeBy(2.minutes)
        assertEquals(listOf(SECRET), mine.state.value.messages.map { it.body }, "it is still the writer's to send")
        assertEquals(A, mine.state.value.messages.single().senderId)
    }

    /** The recording is on the wire when the person changes: its message is not posted as the next one. */
    private fun uploading(cookies: Boolean) = runTest {
        val world = World(this, cookies)
        val app = world.start(A)
        val screen = app.open()
        val gate = CompletableDeferred<Unit>()
        world.gates[UPLOAD] = gate
        app.scope.launch { screen.sendVoice(world.recording()) }
        val queue = MediaUploaderQueue(app.uploader, app.scope, { CallAccount(app.account()) }, parallelism = 1)
        queue.add(listOf(picture(), picture()))
        runCurrent()
        assertEquals(listOf<String?>(A, A), world.writes(UPLOAD))
        app.signIn(B)
        screen.close()
        val theirs = app.open()
        gate.complete(Unit)
        advanceTimeBy(10.minutes)
        assertEquals(listOf<String?>(A, A), world.writes(UPLOAD), "the second picture went up as the next person's")
        assertIs<StagePhase.Failed>(queue.items.value.last().phase)
        assertEquals(emptyList(), world.writes("/messages"))
        assertEquals(emptyList(), theirs.state.value.pending)
        theirs.close()
        app.signIn(A)
        app.open().flush()
        runCurrent()
        assertEquals(listOf<String?>(A), world.writes("/messages"), "the recording is lost")
    }

    @Test
    fun anUploadUnderWayAttachesNothingAsTheNextPersonWithABearer() = uploading(cookies = false)

    @Test
    fun anUploadUnderWayAttachesNothingAsTheNextPersonWithCookies() = uploading(cookies = true)

    /** The post is on the wire when the person changes: its answer changes nothing of the next one's. */
    private fun posted(cookies: Boolean) = runTest {
        val world = World(this, cookies)
        val app = world.start(A)
        val screen = app.open()
        val gate = CompletableDeferred<Unit>()
        world.gates["/messages"] = gate
        app.scope.launch { screen.send(SECRET) }
        runCurrent()
        app.signIn(B)
        world.gates.clear()
        screen.close()
        val theirs = app.open()
        gate.complete(Unit)
        advanceTimeBy(10.minutes)
        assertEquals(listOf<String?>(A), world.writes("/messages"))
        assertTrue(theirs.state.value.messages.isEmpty() && theirs.state.value.pending.isEmpty(), "shown to the next person: ${theirs.state.value}")
    }

    @Test
    fun anAnswerToTheFormerPersonIsNotShownToTheNextWithABearer() = posted(cookies = false)

    @Test
    fun anAnswerToTheFormerPersonIsNotShownToTheNextWithCookies() = posted(cookies = true)

    private companion object {
        const val A = ME
        const val B = PEER
        const val SECRET = "a's words"
        const val REFRESH = "/auth/api/v1/token/refresh/"
        const val STATUS = "/auth/api/v1/jwt/status/"
        const val UPLOAD = "/cdn/api/v1/upload/"
        val JSON = listOf("Content-Type" to "application/json")

        fun ok(body: String) = WireOutcome.Response(200, JSON, body.encodeToByteArray())

        fun refused(status: Int, code: String) = WireOutcome.Response(status, JSON, """{"localizable_error":"$code","params":{}}""".encodeToByteArray())

        fun op(id: String, module: String, path: String, method: String = "POST", auth: AuthRequirement = AuthRequirement.None): OperationSpec<String, String, TransportFailure> =
            OperationSpec(
                id = id, module = module, method = method, path = path, kind = if (method == "GET") OperationKind.Query else OperationKind.Mutation, auth = auth,
                bodyEncoding = if (method == "GET") BodyEncoding.None else BodyEncoding.Json, body = if (method == "GET") null else String.serializer(),
                responseKind = ResponseKind.Json, success = mapOf(200 to String.serializer()),
                errors = object : ErrorDecoder<TransportFailure> {
                    override fun domain(envelope: ErrorEnvelope): TransportFailure = TransportFailure.HttpStatus(envelope)

                    override fun transport(failure: TransportFailure): TransportFailure = failure
                },
            )
    }
}
