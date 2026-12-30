package stapel.audio.platform

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.audio.AudioFailure
import stapel.audio.AudioStorage
import stapel.audio.engine.FetchResult
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCaller
import stapel.network.SessionCredential
import stapel.network.WireOutcome
import stapel.testing.FakeTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** What a download outside the app's origins carries: the file is fetched, the session's token stays. */
class AudioCredentialOriginTest {
    private object Session : RequestAuthenticator {
        override suspend fun accessToken(): String = "t1"

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
    }

    private val transport = FakeTransport()

    private fun TestScope.fetcher() =
        HttpAudioFetcher(transport, AudioAuth(Session, CredentialOrigins(setOf("https://api.example.test"))), AudioStorage.memory("d"), StandardTestDispatcher(testScheduler))

    private fun audio() = transport.enqueue { WireOutcome.Response(200, listOf("Content-Type" to "audio/mp4"), byteArrayOf(1)) }

    private fun redirect(location: String) = transport.enqueue(302, headers = listOf("Location" to location))

    private fun sent() = transport.requests.map { it.header("Authorization") }

    @Test
    fun aUrlOutsideTheOriginIsFetchedWithoutTheToken() = runTest {
        val foreign = listOf(
            "https://cdn.example.test/v",
            "https://api.example.test:8443/v",
            "http://api.example.test/v",
            "https://api.example.test@evil.example/v",
            "https://user@api.example.test/v",
            "https://evil.example\\@api.example.test/v",
            "https://api.example.test./v",
            "//evil.example/v",
        )
        for (url in foreign) {
            audio()
            fetcher().fetch(url)
            assertNull(sent().last(), "the token went to $url")
        }
        assertEquals(foreign.size, transport.requests.size)
    }

    /** A recording asked for by one person is not fetched with the cookies of the next; after a plain sign-out it is, as nobody's. */
    @Test
    fun aFileIsNotFetchedWithTheNextPersonsCookies() = runTest {
        for ((after, next) in listOf(null to true, SessionCredential.Cookies(1, 2, "b") to true, null to false)) {
            val session = object : RequestAuthenticator by Session {
                override fun caller(): SessionCaller = SessionCaller(1, "a")

                override suspend fun credential(): SessionCredential? = after

                override fun isSucceeded(left: SessionCaller): Boolean = next
            }
            if (!next) audio()
            val fetcher = HttpAudioFetcher(transport, AudioAuth(session, CredentialOrigins(setOf("https://api.example.test"))), AudioStorage.memory("d"), StandardTestDispatcher(testScheduler))
            val result = fetcher.fetch("https://api.example.test/v")
            if (next) assertEquals(AudioFailure.Http(401), assertIs<FetchResult.Failed>(result).failure) else assertIs<FetchResult.Fetched>(result)
        }
        assertEquals(listOf<String?>(null), sent())
    }

    /** Renewed cookies are sent by the browser; what stands for them in the session is no token. */
    @Test
    fun aRepeatAfterARefreshCarriesABearerOnly() = runTest {
        for ((credential, expected) in listOf(
            SessionCredential.Cookies(1, 1, "a") to listOf(null, null),
            SessionCredential.Bearer("t1", 1, "a") to listOf("Bearer t1", "Bearer 2"),
        )) {
            val session = object : RequestAuthenticator by Session {
                override suspend fun credential(): SessionCredential = credential

                override suspend fun refresh(failed: SessionCredential): RefreshVerdict = RefreshVerdict.Refreshed("2")
            }
            val before = transport.requests.size
            transport.enqueue(401)
            audio()
            val fetcher = HttpAudioFetcher(transport, AudioAuth(session, CredentialOrigins(setOf("https://api.example.test"))), AudioStorage.memory("d"), StandardTestDispatcher(testScheduler))
            assertIs<FetchResult.Fetched>(fetcher.fetch("https://api.example.test/v"))
            assertEquals(expected, sent().drop(before), "$credential")
        }
    }

    @Test
    fun aRedirectToAnotherPortOrSchemeOfTheHostCarriesNoToken() = runTest {
        for (location in listOf("https://api.example.test:8443/v", "http://api.example.test/v")) {
            transport.requests.size.let { before ->
                redirect(location)
                audio()
                fetcher().fetch("https://api.example.test/a?to=$location")
                assertEquals(listOf("Bearer t1", null), sent().drop(before), location)
            }
        }
    }

    @Test
    fun aChainThatLeftTheOriginNeverCarriesTheTokenAgain() = runTest {
        redirect("/hop")
        redirect("https://evil.example/x")
        redirect("https://api.example.test/admin")
        audio()
        fetcher().fetch("https://api.example.test/a")
        assertEquals(listOf("Bearer t1", "Bearer t1", null, null), sent())
    }
}
