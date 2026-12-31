package stapel.audio.platform

import kotlin.test.assertFailsWith
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import stapel.audio.AudioFailure
import stapel.audio.engine.FetchResult
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.network.WireOutcome
import stapel.result.TransportFailure
import stapel.testing.FakeTransport
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpAudioFetcherTest {
    private class Session(var token: String? = "t1", val refreshed: String? = "t2") : RequestAuthenticator {
        var refreshes = 0

        override suspend fun accessToken(): String? = token

        override suspend fun refresh(failedToken: String?): RefreshVerdict {
            refreshes++
            val next = refreshed ?: return RefreshVerdict.SessionEnded
            token = next
            return RefreshVerdict.Refreshed(next)
        }
    }

    private val audio = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())

    private val storage = AudioStorage.memory("downloads")

    private fun directory(): AudioStorage = storage

    private suspend fun read(handle: AudioHandle): ByteArray = storage.opener(handle)!!().buffered().use { it.readByteArray() }

    private fun ok(contentType: String = "audio/mp4"): (stapel.network.WireRequest) -> WireOutcome =
        { WireOutcome.Response(200, listOf("Content-Type" to contentType), audio) }

    @Test
    fun theAppsHostGetsTheBearerAndTheFileIsCached() = runTest {
        val transport = FakeTransport()
        val session = Session()
        val fetcher = HttpAudioFetcher(transport, AudioAuth(session, CredentialOrigins(setOf("https://API.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue(ok())
        val url = "https://api.example.test/media/voice/1"
        val first = assertIs<FetchResult.Fetched>(fetcher.fetch(url))
        assertTrue(first.handle.id.endsWith(".m4a"), "the extension comes from the media type: ${first.handle.id}")
        assertContentEquals(audio, read(first.handle))
        assertEquals("Bearer t1", transport.requests.single().header("Authorization"))
        val second = assertIs<FetchResult.Fetched>(fetcher.fetch(url))
        assertEquals(first.handle, second.handle)
        assertEquals(1, transport.requests.size, "the second fetch is served from the cache")
        fetcher.clear()
        assertEquals(-1, storage.length(first.handle))
    }

    @Test
    fun aDownloadStillUnderWayWhenTheSessionEndsIsNotKept() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, null, storage, StandardTestDispatcher(testScheduler))
        transport.enqueue {
            // The answer comes after the end of the session.
            launch(start = CoroutineStart.UNDISPATCHED) { fetcher.clear() }
            ok()(it)
        }
        assertIs<FetchResult.Failed>(fetcher.fetch("https://cdn.example.test/v/1"), "a download of the former session is handed out")
        assertEquals(emptyList(), storage.items())
    }

    @Test
    fun downloadsThatCouldNotBeDeletedGoBeforeTheNextFetch() = runTest {
        var deletes = false
        val stuck = object : AudioStorage by storage {
            override suspend fun clear() {
                if (deletes) storage.clear()
            }
        }
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, null, stuck, StandardTestDispatcher(testScheduler))
        transport.enqueue(ok())
        assertIs<FetchResult.Fetched>(fetcher.fetch("https://cdn.example.test/v/1"))
        fetcher.clear()
        assertEquals(1, storage.items()?.size)
        deletes = true
        transport.enqueue(ok())
        assertIs<FetchResult.Fetched>(fetcher.fetch("https://cdn.example.test/v/1"))
        assertEquals(2, transport.requests.size, "served from what the former session left")
    }

    @Test
    fun aHostRelativeHrefIsFetchedFromTheBackendWithTheBearer() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(
            transport, AudioAuth(Session(), CredentialOrigins(setOf("http://10.0.2.2:18791"), allowCleartext = true)), directory(), StandardTestDispatcher(testScheduler),
            baseUrl = "http://10.0.2.2:18791/",
        )
        transport.enqueue(ok())
        assertIs<FetchResult.Fetched>(fetcher.fetch("/chat/api/v1/conversations/c1/messages/m1/attachments/0"))
        val request = transport.requests.single()
        assertEquals("http://10.0.2.2:18791/chat/api/v1/conversations/c1/messages/m1/attachments/0", request.url)
        assertEquals("Bearer t1", request.header("Authorization"))
        assertEquals("audio/*, */*;q=0.1", request.header("Accept"), "a redirect-only link route must not answer 406")
        assertTrue(request.browserFollowsRedirects, "a page cannot follow a redirect by hand")
    }

    @Test
    fun otherHostsGetNoToken() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, AudioAuth(Session(), CredentialOrigins(setOf("https://api.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue(ok("audio/wav"))
        val fetched = assertIs<FetchResult.Fetched>(fetcher.fetch("https://cdn.example.test/v/2"))
        assertTrue(fetched.handle.id.endsWith(".wav"))
        assertNull(transport.requests.single().header("Authorization"))
        transport.enqueue(ok())
        fetcher.fetch("http://api.example.test.evil.test/v/3")
        assertNull(transport.requests.last().header("Authorization"), "a host that only starts with the app's host is not it")
    }

    @Test
    fun aTenKilobyteHostIsFetchedWithoutATokenAndWithoutAnException() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, AudioAuth(Session(), CredentialOrigins(setOf("https://api.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue(ok())
        assertIs<FetchResult.Fetched>(fetcher.fetch("https://" + "a.".repeat(5_000) + "example/v"))
        assertNull(transport.requests.single().header("Authorization"))
    }

    @Test
    fun aRefusedBaseUrlIsNotRepeatedWithItsSecrets() = runTest {
        val message = assertFailsWith<IllegalArgumentException> {
            HttpAudioFetcher(FakeTransport(), null, directory(), StandardTestDispatcher(testScheduler), baseUrl = "https://admin:s3cret@h.test/?token=t0k")
        }.message!!
        assertTrue("https://h.test" in message, message)
        assertFalse("s3cret" in message || "t0k" in message, message)
    }

    @Test
    fun aRejectedTokenIsRefreshedOnce() = runTest {
        val transport = FakeTransport()
        val session = Session()
        val fetcher = HttpAudioFetcher(transport, AudioAuth(session, CredentialOrigins(setOf("https://api.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue(401)
        transport.enqueue(ok())
        assertIs<FetchResult.Fetched>(fetcher.fetch("https://api.example.test/media/4.m4a"))
        assertEquals(listOf("Bearer t1", "Bearer t2"), transport.requests.map { it.header("Authorization") })
        assertEquals(1, session.refreshes)

        val ended = Session(refreshed = null)
        val strict = HttpAudioFetcher(transport, AudioAuth(ended, CredentialOrigins(setOf("https://api.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue(401)
        assertEquals(AudioFailure.Http(401), assertIs<FetchResult.Failed>(strict.fetch("https://api.example.test/media/5")).failure)
        assertEquals(1, ended.refreshes)
    }

    @Test
    fun aRejectedRequestIsNotRetriedUnderAnotherAccountsSession() = runTest {
        val transport = FakeTransport()
        var generation = 1L
        var token = "tA"
        val auth = object : RequestAuthenticator {
            override suspend fun accessToken(): String = token

            override suspend fun credential() = SessionCredential.Bearer(token, generation)

            override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Refreshed(token)

            override suspend fun refresh(failed: SessionCredential): RefreshVerdict =
                if (failed.session == generation) RefreshVerdict.Refreshed(token) else RefreshVerdict.SessionEnded
        }
        val fetcher = HttpAudioFetcher(transport, AudioAuth(auth, CredentialOrigins(setOf("https://api.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue {
            // The user signs out and account B signs in while A's download is on the wire.
            generation = 2
            token = "tB"
            WireOutcome.Response(401, emptyList(), ByteArray(0))
        }
        transport.enqueue(ok())
        assertEquals(AudioFailure.Http(401), assertIs<FetchResult.Failed>(fetcher.fetch("https://api.example.test/media/6")).failure)
        assertEquals(listOf("Bearer tA"), transport.requests.map { it.header("Authorization") }, "A's request went out under B's token")
    }

    @Test
    fun redirectsCarryTheTokenOnlyToTheAppsHosts() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, AudioAuth(Session(), CredentialOrigins(setOf("https://api.example.test"))), directory(), StandardTestDispatcher(testScheduler))
        transport.enqueue(302, headers = listOf("Location" to "https://cdn.example.test/signed/6?sig=x"))
        transport.enqueue(ok())
        assertIs<FetchResult.Fetched>(fetcher.fetch("https://api.example.test/media/6"))
        assertEquals("https://cdn.example.test/signed/6?sig=x", transport.requests[1].url)
        assertEquals(listOf("Bearer t1", null), transport.requests.map { it.header("Authorization") })
    }

    @Test
    fun failuresAreTyped() = runTest {
        val transport = FakeTransport()
        val fetcher = HttpAudioFetcher(transport, null, directory(), StandardTestDispatcher(testScheduler), maxBytes = 4)
        transport.enqueue(404)
        assertEquals(AudioFailure.Http(404), assertIs<FetchResult.Failed>(fetcher.fetch("https://x.test/a")).failure)
        transport.enqueue(ok())
        assertEquals(AudioFailure.TooLarge(4), assertIs<FetchResult.Failed>(fetcher.fetch("https://x.test/b")).failure)
        transport.enqueueFailure(TransportFailure.Offline(), requestSent = false)
        assertIs<AudioFailure.Network>(assertIs<FetchResult.Failed>(fetcher.fetch("https://x.test/c")).failure)
        transport.enqueue(302, headers = listOf("Location" to "/loop"))
        transport.enqueue(302, headers = listOf("Location" to "/loop"))
        transport.enqueue(302, headers = listOf("Location" to "/loop"))
        transport.enqueue(302, headers = listOf("Location" to "/loop"))
        assertEquals(AudioFailure.Http(302), assertIs<FetchResult.Failed>(fetcher.fetch("https://x.test/d")).failure, "three redirects at most")
    }

    @Test
    fun urlHelpers() {
        assertEquals("m4a", extensionFor("audio/x-m4a; codecs=mp4a", "https://h/x"))
        assertEquals("ogg", extensionFor(null, "https://h/x.OGG?sig=1"))
        assertEquals("bin", extensionFor("application/octet-stream", "https://h/x"))
        assertEquals("cbf29ce484222325", cacheKey(""), "FNV-1a 64: the offset basis for the empty input")
        assertEquals("af63dc4c8601ec8c", cacheKey("a"), "FNV-1a 64 of \"a\" (published test vector)")
        assertEquals(16, cacheKey("https://h/x").length)
        assertTrue(cacheKey("https://h/x") != cacheKey("https://h/y"))
    }
}
