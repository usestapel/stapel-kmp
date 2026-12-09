package stapel.chat.e2e

import stapel.realtime.StreamState
import stapel.chat.api.model.SendMessageRequest
import stapel.network.SessionCredential
import stapel.realtime.RealtimeWire
import stapel.realtime.socketUrl
import stapel.result.StapelResult
import stapel.session.SessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import stapel.session.SessionEvent
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@JsFun("() => window.location.origin")
private external fun pageOrigin(): String

@JsFun("() => document.cookie")
private external fun pageCookies(): String

/**
 * The web client against the real stand, in a headless Chrome: the cookie session (`SessionMode.HttpOnlyCookies`)
 * signs in by the mock e-mail code, keeps no token, opens a thread over a cookie-authenticated WebSocket, receives
 * a peer's message live, sends one the peer reads, is found again by a cold start through the hint cookie, and
 * signs out with the server clearing its cookies.
 *
 * One page is one cookie jar, so the peer is a bearer session over the same page (its calls omit credentials and
 * carry `Authorization`); it never opens a socket here: a page cannot use the bearer subprotocol against the
 * shipped consumer (see stapel-realtime's MODULE.md).
 */
class WebSessionTest {
    private val base = Stand.baseUrl.replace("127.0.0.1", "localhost")

    @Test
    fun aCookieSessionSignsInChatsLiveAndSignsOut() = e2e {
        assertEquals("http://localhost:18790", pageOrigin(), "the stand admits only this page origin (karma.config.d/e2e.js)")
        val web = Device("web", base, cookies = true)
        val peer = Device("peer", base)
        try {
            val webId = web.signIn()
            peer.signIn()
            assertIs<SessionCredential.Cookies>(web.sessions.authenticator.credential(), "the web session keeps no token")
            val cookies = pageCookies()
            assertFalse("stapel_jwt" in cookies, "the session cookies are httpOnly: $cookies")
            assertTrue("stapel_auth_hint=" in cookies, "the hint cookie is readable: $cookies")
            fact("signed in with cookies as $webId; page sees '$cookies'")

            val conv = web.directWith(peer)
            val thread = web.chat.thread(conv.id)
            thread.open().ok("open thread")
            thread.state.await { it.stream?.state == StreamState.Live }

            val sent = peer.api.createConversationsMessages(conv.id, SendMessageRequest(body = "hello web", clientMsgId = Uuid.random().toString()))
                .ok("peer: send")
            val seen = thread.state.await { s -> s.messages.any { it.id == sent.id } }.messages.single { it.id == sent.id }
            assertEquals("hello web", seen.body)
            val url = socketUrl(base, checkNotNull(conv.socketPath))
            val live = web.sockets.texts(url).mapNotNull { RealtimeWire.decode(it) }.filter { it.type == "live" }.map { it.envelopeSeq }
            assertTrue(seen.revSeq in live, "the message came over the socket as a live frame: $live")
            val handshakes = web.sockets.seen.value.filterIsInstance<Seen.Opened>().filter { it.url == url }
            assertTrue(handshakes.isNotEmpty() && handshakes.none { it.bearer }, "the socket opened on the cookie: $handshakes")
            fact("live receive over the cookie socket: ${sent.id} rev=${seen.revSeq}")

            thread.send("hello peer")
            thread.state.await { s -> s.pending.isEmpty() && s.messages.any { it.body == "hello peer" } }
            val read = peer.api.listConversationsMessages(conv.id).ok("peer: read").items.single { it.body == "hello peer" }
            assertEquals(webId, read.senderId)
            fact("send from the web read by the peer: ${read.id}")

            val again = Device("web-cold-start", base, cookies = true)
            try {
                again.auth.session.restore()
                val restored = again.sessions.state.await { it !is SessionState.Initializing }
                assertEquals(SessionState.Authenticated(generation = (restored as? SessionState.Authenticated)?.generation ?: -1, accountId = webId), restored)
                assertIs<StapelResult.Ok<*>>(again.api.listConversations(), "the restored session reads the API")
                fact("cold start found the cookie session: $restored")
            } finally {
                again.close()
            }

            web.auth.session.logout()
            assertIs<SessionState.Unauthenticated>(web.sessions.state.value)
            assertFalse("stapel_auth_hint=" in pageCookies(), "logout cleared the cookies: ${pageCookies()}")
            val after = Device("web-after-logout", base, cookies = true)
            try {
                after.auth.session.restore()
                assertIs<SessionState.Unauthenticated>(after.sessions.state.await { it !is SessionState.Initializing })
                assertIs<StapelResult.Err<*>>(after.api.listConversations(), "no cookie, no access")
            } finally {
                after.close()
            }
            fact("signed out: cookies cleared, a new start is signed out")
        } finally {
            web.close()
            peer.close()
        }
    }

    /**
     * The short instance (5-second access cookie): the cookie session refreshes through the real refresh
     * endpoint (a bodiless POST the browser sends the refresh cookie with), the server cuts the expired socket
     * with 4401, the realtime client spends one refresh and is live again, and a message sent meanwhile arrives.
     */
    @Test
    fun anExpiredCookieIsRefreshedForCallsAndTheCutSocket() = e2e {
        val short = (Stand.shortBaseUrl ?: return@e2e).replace("127.0.0.1", "localhost")
        val web = Device("web-short", short, cookies = true)
        val peer = Device("peer-short", short)
        try {
            val refreshes = MutableStateFlow(0)
            web.scope.launch { web.sessions.events.collect { if (it == SessionEvent.Refreshed) refreshes.update { n -> n + 1 } } }
            val webId = web.signIn()
            peer.signIn()
            val conv = web.directWith(peer)
            val thread = web.chat.thread(conv.id)
            thread.open().ok("open thread")
            thread.state.await { it.stream?.state == StreamState.Live }

            delay(15.seconds)
            assertTrue(web.socketAuth.refreshes >= 1, "the server cut the expired socket and the client refreshed for it")
            thread.state.await { it.stream?.state == StreamState.Live }
            val sent = peer.api.createConversationsMessages(conv.id, SendMessageRequest(body = "after expiry", clientMsgId = Uuid.random().toString()))
                .ok("peer: send")
            thread.state.await { s -> s.messages.any { it.id == sent.id } }
            assertIs<StapelResult.Ok<*>>(web.api.listConversations(), "a call after expiry goes through on the rotated cookie")
            assertEquals(webId, (web.sessions.state.value as? SessionState.Authenticated)?.accountId)
            assertTrue(refreshes.value >= 1, "the cookie session refreshed")
            fact("short instance: ${refreshes.value} cookie refreshes, ${web.socketAuth.refreshes} for the socket; live again")
        } finally {
            web.close()
            peer.close()
        }
    }
}
