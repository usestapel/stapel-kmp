package stapel.network

import io.ktor.http.Url
import kotlinx.coroutines.test.runTest
import stapel.config.ClientInfo
import stapel.config.ClientPlatform
import stapel.config.Posture
import stapel.config.ServiceEndpoint
import stapel.config.StapelEnvironment
import stapel.network.di.apiOrigins
import stapel.network.internal.Pipeline
import stapel.network.internal.PipelineEnvironment
import stapel.network.internal.buildUrl
import stapel.runtime.StapelTelemetry
import stapel.testing.SequentialIdGenerator
import stapel.testing.TestClock
import stapel.wire.AuthRequirement
import stapel.wire.OperationCall
import stapel.wire.ResponseKind
import stapel.wire.WireJson
import kotlin.random.Random
import kotlin.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CredentialOriginsTest {
    private val origins = CredentialOrigins(setOf("https://backend.example"))

    @Test
    fun aUrlOfTheOriginIsATargetInItsNormalForm() {
        val own = mapOf(
            "https://backend.example" to "https://backend.example",
            "https://backend.example/" to "https://backend.example/",
            "https://backend.example/a/b?c=//evil.example#d" to "https://backend.example/a/b?c=//evil.example#d",
            "https://backend.example?x=1" to "https://backend.example?x=1",
            "HTTPS://BackEnd.EXAMPLE/A" to "https://backend.example/A",
            "https://backend.example:443/x" to "https://backend.example/x",
            "wss://backend.example/ws" to "wss://backend.example/ws",
            "wss://backend.example:443/ws" to "wss://backend.example/ws",
            "https://backend.example/@evil.example" to "https://backend.example/@evil.example",
            "https://backend.example/имя файла.png" to "https://backend.example/имя файла.png",
        )
        for ((url, sent) in own) {
            val target = assertNotNull(origins.target(url), url)
            assertEquals(sent, target.url)
            val client = Url(target.url)
            assertEquals("backend.example" to 443, client.host to client.port, "the client reads $url differently")
        }
    }

    @Test
    fun anythingElseIsNotATarget() {
        val hostile = listOf(
            // Another host, however much it looks like the configured one.
            "https://evil.example/x",
            "https://backend.example.evil.example/x",
            "https://notbackend.example/x",
            "https://sub.backend.example/x",
            "https://backend.exampl/x",
            // The same host, another port or scheme.
            "https://backend.example:8443/x",
            "https://backend.example:80/x",
            "http://backend.example/x",
            "http://backend.example:443/x",
            "ws://backend.example/x",
            "ftp://backend.example/x",
            "file://backend.example/x",
            "javascript:alert(1)//backend.example",
            // Userinfo.
            "https://backend.example@evil.example/",
            "https://user@backend.example/",
            "https://user:pw@backend.example/",
            "https://@backend.example/",
            "https://backend.example:443@evil.example/",
            // Backslashes and control characters, which parsers strip or read as slashes.
            "https://evil.example\\@backend.example/",
            "https://backend.example\\@evil.example/",
            "https:\\\\backend.example/x",
            "https://backend.example/a\\b",
            "https://back\tend.example/",
            "https://backend.example\n.evil.example/",
            "https://backend.example\u0000.evil.example/",
            " https://backend.example/",
            "https:// backend.example/",
            // Odd hosts and ports.
            "https://backend.example./",
            "https://.backend.example/",
            "https://backend..example/",
            "https://backend%2Eexample/",
            "https://backend.example%00.evil.example/",
            "https://bac\u212Aend.example/",
            "https://b\u0430ckend.example/",
            "https://backend\u3002example/",
            "https://xn--bckend-3ve.example/",
            "https://backend.example:/",
            "https://backend.example:0443/",
            "https://backend.example:99999/",
            "https://backend.example:44three/",
            "https://[::1]/",
            // Not absolute.
            "//evil.example/x",
            "//backend.example/x",
            "/x",
            "backend.example/x",
            "https:backend.example/x",
            "https:/backend.example/x",
            "https:///backend.example/x",
            "https://",
            "://backend.example",
            "",
            "garbage",
        )
        for (url in hostile) assertNull(origins.target(url), "'$url' is a target")
    }

    @Test
    fun portsIpv6AndInternationalisedHostsAreComparedExactly() {
        val local = CredentialOrigins(setOf("http://LOCALHOST:8080", "http://[::1]:8000/"), allowCleartext = true)
        assertEquals("ws://localhost:8080/ws", local.target("ws://localhost:8080/ws")?.url)
        assertEquals("http://[::1]:8000/x", local.target("http://[::1]:8000/x")?.url)
        for (url in listOf("http://localhost/", "http://[::1]/", "http://[::1%25en0]:8000/", "http://[::2]:8000/", "http://::1:8000/", "http://[::1]8000/", "https://localhost:8080/")) {
            assertNull(local.target(url), url)
        }
        val idn = CredentialOrigins(setOf("https://xn--e1afmkfd.example"))
        assertNotNull(idn.target("https://XN--e1afmkfd.example/x"))
        assertNull(idn.target("https://пример.example/x"), "the unicode form is refused, never converted")
    }

    @Test
    fun aUrlOverTheLengthBoundsIsRefusedBeforeItIsParsed() {
        assertNull(origins.target("https://" + "a.".repeat(5_000) + "example/v"))
        assertNull(origins.target("https://" + "a.".repeat(200_000) + "example/v"))
        assertNull(origins.target("https://" + "a".repeat(64) + ".example/"))
        assertNull(origins.target("https://backend.example/" + "a".repeat(65_536)))
        assertNotNull(origins.target("https://backend.example/" + "a".repeat(60_000)))
        val longest = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".")
        assertEquals(253, longest.length)
        assertNotNull(CredentialOrigins(setOf("https://$longest")).target("https://$longest/x"))
        assertFailsWith<IllegalArgumentException> { CredentialOrigins(setOf("https://${longest}d")) }
    }

    @Test
    fun aRefusedEntryIsNamedByItsHostNeverByItsUserinfo() {
        val refused = mapOf(
            "https://admin:s3cret@backend.example" to "'backend.example' carries userinfo",
            "https://admin:s3cret/x@backend.example" to "'backend.example' carries userinfo",
            "https://backend.example." to "ends with a dot",
            "https://пример.example" to "non-ASCII",
            "https://backend.example/api?key=s3cret" to "'backend.example' is not an origin",
        )
        for ((entry, names) in refused) {
            val message = assertFailsWith<IllegalArgumentException>(entry) { CredentialOrigins(setOf(entry)) }.message!!
            assertTrue(names in message, message)
            assertFalse("s3cret" in message || "admin" in message, message)
        }
    }

    @Test
    fun thePathParameterRefusalsDoNotRepeatTheUrl() {
        val template = "https://admin:s3cret@h.test/join/{id}?token=t0k"
        val missing = assertFailsWith<IllegalArgumentException> { buildUrl(template, emptyList(), emptyList()) }.message!!
        val extra = assertFailsWith<IllegalArgumentException> { buildUrl(template, listOf("1", "2"), emptyList()) }.message!!
        for (message in listOf(missing, extra)) {
            assertTrue("https://h.test" in message, message)
            assertFalse("s3cret" in message || "t0k" in message || "join" in message, message)
        }
    }

    @Test
    fun onlyCanonicalDottedDecimalIsALocalCleartextHost() {
        for (host in listOf("010.0.0.1", "0x7f.0.0.1", "127.1", "2130706433")) {
            assertFailsWith<IllegalArgumentException>(host) { CredentialOrigins(setOf("http://$host"), allowCleartext = true) }
        }
    }

    @Test
    fun severalOriginsAreAnExplicitSet() {
        val both = CredentialOrigins(setOf("https://backend.example", "https://media.example:8443"))
        assertNotNull(both.target("https://media.example:8443/a"))
        assertNull(both.target("https://media.example/a"))
        assertTrue(CredentialOrigins.None.isEmpty)
        assertNull(CredentialOrigins.None.target("https://backend.example/"))
    }

    @Test
    fun aConfiguredEntryMustBeAnOriginAndCleartextMustBeAllowedAndLocal() {
        for (bad in listOf("backend.example", "https://backend.example/api", "https://u@backend.example", "https://пример.example", "wss://backend.example", "*", "")) {
            assertFailsWith<IllegalArgumentException>(bad) { CredentialOrigins(setOf(bad)) }
        }
        assertFailsWith<IllegalArgumentException> { CredentialOrigins(setOf("http://localhost:8080")) }
        assertFailsWith<IllegalArgumentException> { CredentialOrigins(setOf("http://backend.example"), allowCleartext = true) }
    }

    @Test
    fun theDefaultSetIsTheEnvironmentsOwnEndpoints() {
        val client = ClientInfo("com.example.app", "1", "1", ClientPlatform.Android, "Android", "15", "Pixel", "0")
        fun env(posture: Posture, base: String) = StapelEnvironment(
            "t", posture, mapOf("cdn" to ServiceEndpoint("https://media.example/cdn/")), ServiceEndpoint(base), client,
        )
        val live = apiOrigins(env(Posture.Live, "https://backend.example/api/"))
        assertNotNull(live.target("https://backend.example/x"))
        assertNotNull(live.target("https://media.example/x"))
        assertNull(live.target("https://other.example/x"))
        assertNull(apiOrigins(env(Posture.Live, "https://backend.example/"), modules = setOf("cdn")).target("https://backend.example/x"))
        assertNotNull(apiOrigins(env(Posture.Live, "https://backend.example/"), extraOrigins = setOf("https://rt.example")).target("wss://rt.example/ws"))
        assertNotNull(apiOrigins(env(Posture.Prototype, "http://localhost:8000/")).target("http://localhost:8000/x"))
        assertFailsWith<IllegalArgumentException> { apiOrigins(env(Posture.Live, "https://backend.example/"), extraOrigins = setOf("http://localhost:1")) }
    }

    @Test
    fun aRedirectKeepsTheCredentialsOnlyOnTheSameOrigin() {
        val both = CredentialOrigins(setOf("https://backend.example", "https://media.example"))
        val start = assertNotNull(both.target("https://backend.example/a/b?c"))
        assertEquals("https://backend.example/x", start.redirectedTo("/x")?.url)
        assertEquals("https://backend.example/a/x", start.redirectedTo("x")?.url)
        assertEquals("https://backend.example/x", start.redirectedTo("https://backend.example:443/x")?.url)
        for (away in listOf("https://media.example/x", "//evil.example/x", "http://backend.example/x", "https://backend.example:8443/x", "https://backend.example@evil.example/", "/\\evil.example/x")) {
            assertNull(start.redirectedTo(away), away)
        }
    }

    @Test
    fun referencesResolveAgainstTheBase() {
        val base = "https://h.test/a/c?q=/z#f"
        assertEquals("https://h.test/b", resolveUrl(base, "/b"))
        assertEquals("https://h.test/a/b", resolveUrl(base, "b"))
        assertEquals("https://h.test/a/c?p", resolveUrl(base, "?p"))
        assertEquals("https://h.test/b", resolveUrl("https://h.test", "b"))
        assertEquals("https://h.test/b?u=https://o.test/", resolveUrl(base, "/b?u=https://o.test/"))
        assertEquals("https://o.test/z", resolveUrl(base, "//o.test/z"))
        assertEquals("http://o.test/z", resolveUrl(base, "http://o.test/z"))
        assertNull(resolveUrl("/not/absolute", "/b"))
    }

    @Test
    fun aRequestWithoutACredentialTargetCarriesNoPerUserSecret() = runTest {
        val wire = stapel.testing.FakeTransport()
        wire.enqueue(403, """{"localizable_error":"error.403.verification_required","error":"x","verification":{"challenge_id":"c","scope":"s","factors":["totp"],"expires_at":1}}""")
        wire.enqueue(204)
        val pipeline = Pipeline(
            wire,
            PipelineEnvironment(
                resolve = { _, path -> "https://elsewhere.example$path" },
                origins = origins,
                defaultHeaders = { emptyList() },
                ids = SequentialIdGenerator(),
                clock = TestClock(Instant.fromEpochSeconds(0)),
                connectivity = null,
                telemetry = StapelTelemetry.Noop,
                random = Random(1),
            ),
            NetworkConfig(), RequestAuthenticator.None, { _, _ -> VerificationOutcome.Verified("grant") }, emptyList(), WireJson,
        )
        val open = spec<Unit, Unit>(auth = AuthRequirement.None, success = mapOf(204 to null), responseKind = ResponseKind.Empty)
        pipeline.execute(open, OperationCall(headers = listOf("X-Closure-Token" to "c", "X-Verification-Token" to "v", "X-Own" to "1")))
        assertEquals(2, wire.requests.size, "the challenge was answered and the call sent again")
        for (sent in wire.requests) {
            assertNull(sent.header("X-Verification-Token"))
            assertNull(sent.header("X-Closure-Token"))
            assertEquals("1", sent.header("X-Own"))
        }
    }

    /** Elsewhere no session's credential goes, so a call open to visitors is nobody's there, whoever's work it is part of. */
    @Test
    fun aBareCallElsewhereIsSentInsideADeferredWriteToo() = runTest {
        val wire = stapel.testing.FakeTransport()
        wire.enqueue(204)
        val pipeline = Pipeline(
            wire,
            PipelineEnvironment(
                resolve = { _, path -> "https://elsewhere.example$path" },
                origins = origins,
                defaultHeaders = { emptyList() },
                ids = SequentialIdGenerator(),
                clock = TestClock(Instant.fromEpochSeconds(0)),
                connectivity = null,
                telemetry = StapelTelemetry.Noop,
                random = Random(1),
            ),
            NetworkConfig(), RequestAuthenticator.None, null, emptyList(), WireJson,
        )
        val open = spec<Unit, Unit>(auth = AuthRequirement.Optional, success = mapOf(204 to null), responseKind = ResponseKind.Empty)
        kotlinx.coroutines.withContext(stapel.wire.CallAccount("a")) { pipeline.execute(open, OperationCall()) }
        assertEquals(1, wire.requests.size)
    }

    /** It is off here like any credential header. Whether that is the check's doing, and its mark, depends on the check being on. */
    @Test
    fun aHostHeaderTakenOffElsewhereIsMarkedOnlyWhileTheCheckIsOn() = runTest {
        for (check in listOf(null, ExpectedAccount())) {
            val wire = stapel.testing.FakeTransport()
            wire.enqueue(204)
            val log = LinesOf(stapel.runtime.LogLevel.Warn)
            val clock = TestClock(Instant.fromEpochSeconds(0))
            val switch = ExpectedAccountServices(check, testEnvironment(), null, null, clock, log, null)
            val pipeline = Pipeline(
                wire,
                PipelineEnvironment(
                    resolve = { _, path -> "https://elsewhere.example$path" },
                    origins = origins,
                    defaultHeaders = { emptyList() },
                    ids = SequentialIdGenerator(),
                    clock = clock,
                    connectivity = null,
                    telemetry = StapelTelemetry.Noop,
                    random = Random(1),
                ),
                NetworkConfig(expectedAccount = check), RequestAuthenticator.None, null, emptyList(), WireJson, switch,
            )
            val open = spec<Unit, Unit>(auth = AuthRequirement.None, success = mapOf(204 to null), responseKind = ResponseKind.Empty)
            pipeline.execute(open, OperationCall(headers = listOf(ExpectedAccount.DEFAULT_HEADER to "a")))
            assertNull(wire.requests.single().header(ExpectedAccount.DEFAULT_HEADER))
            assertEquals(if (check == null) emptyMap() else mapOf("auth" to ExpectedAccountState.HostHeaderRemoved), switch.states.value)
            assertEquals(if (check == null) 0 else 1, log.lines.size)
        }
    }

    @Test
    fun aCallCannotSetTheSessionsHeadersItself() = runTest {
        assertTrue(isCredentialHeader("authorization") && isCredentialHeader("COOKIE") && isCredentialHeader("X-Workspace-Id"))
        assertFalse(isCredentialHeader("Accept"))
        val wire = stapel.testing.FakeTransport()
        wire.enqueue(200, """{"id":"u1"}""")
        StapelTransport(deps(), authenticator = FakeAuthenticator("A"), transport = wire)
            .execute(getMe, OperationCall(headers = listOf("Authorization" to "Bearer other", "Cookie" to "a=b", "X-Own" to "1")))
        val sent = wire.requests.single()
        assertEquals(listOf("Bearer A"), sent.headers.filter { it.first == "Authorization" }.map { it.second })
        assertNull(sent.header("Cookie"))
        assertEquals("1", sent.header("X-Own"))
    }
}
