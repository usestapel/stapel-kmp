@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.SessionMode
import stapel.runtime.DeviceOnlyStore
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Rule 18 with cookies and a server that knows a session by its newest token only: a sign-out with an older one answers "ok",
 * clears the cookies and ends nothing, so a refresh answered beside it leaves the person signed in.
 */
class LateCookiesTest {
    private data class Cookie(val account: String, val sid: String?, val n: Int)

    /** The server, and what the pages of one browser share. */
    private class World(val scope: TestScope) {
        val clock = scope.virtualTimeClock()
        val alive = mutableMapOf<String?, Int>()
        var jar: Cookie? = null
        var online = true

        /** What the answer to a refresh waits for, on the wire. */
        var wire: CompletableDeferred<Unit>? = null
        val marks = mutableMapOf<String, String>()
        var journal: String? = null
        val writes = MutableSharedFlow<Page>(extraBufferCapacity = 64)

        fun signedIn(account: String, sid: String?) = Cookie(account, sid, 1).also {
            alive[sid] = 1
            jar = it
        }

        fun signOut() {
            jar?.let { if (alive[it.sid] == it.n) alive -= it.sid }
            jar = null
        }

        fun pair(of: Cookie): TokenPair {
            val now = clock.now().epochSeconds
            val sid = of.sid?.let { ""","sid":"$it"""" }.orEmpty()
            val claims = """{"user_id":"${of.account}","iat":$now,"exp":${now + 900}$sid}"""
            return TokenPair("h.${Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.encodeToByteArray())}.s", "refresh-${of.account}")
        }
    }

    private class Page(private val world: World, private val revokes: Boolean = true, marked: Boolean = true) {
        var revoked = 0
        private val tabs = object : OtherTabs {
            override val changes: Flow<Unit> = world.writes.filter { it !== this@Page }.map { }

            override fun read(): String? = world.journal

            override fun write(text: String) {
                world.journal = text
                world.writes.tryEmit(this@Page)
            }
        }
        private val store = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = world.marks[key]

            override suspend fun write(key: String, value: String?) {
                if (value == null) world.marks -= key else world.marks[key] = value
            }
        }
        val manager = SessionManager(
            SessionDependencies(RecordingVault(), world.scope.backgroundScope, world.clock, signOutMarks = store.takeIf { marked }, otherTabs = tabs),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair) = refreshCookies()

                override suspend fun refreshCookies(): RefreshOutcome {
                    if (!world.online) return RefreshOutcome.Transient("offline")
                    val sent = world.jar
                    if (sent == null || world.alive[sent.sid] != sent.n) return RefreshOutcome.Rejected(SessionEnd.Revoked)
                    val next = sent.copy(n = sent.n + 1)
                    world.alive[sent.sid] = next.n
                    world.wire?.await()
                    world.jar = next
                    return RefreshOutcome.Rotated(world.pair(next))
                }

                override suspend fun cookieStatus(): CookieStatus {
                    if (!world.online) return CookieStatus.Unknown("offline")
                    val sent = world.jar?.takeIf { world.alive[it.sid] == it.n } ?: return CookieStatus.SignedOut
                    return CookieStatus.Live(sent.account, SessionKind.Authenticated, accessValid = true, accessExpiresAt = world.clock.now() + 15.minutes)
                }

                override suspend fun revoke(ended: TokenPair?): RevokeOutcome {
                    if (!revokes) return RevokeOutcome.Unsupported
                    if (!world.online) return RevokeOutcome.NoAnswer
                    revoked++
                    world.signOut()
                    return RevokeOutcome.Revoked
                }
            },
            SessionConfig(mode = SessionMode.HttpOnlyCookies, cookieProbe = CookieProbe.HintThenStatus),
        )
        val state: SessionState get() = manager.state.value
        val account: String? get() = (state as? SessionState.Authenticated)?.accountId
        val session: Long get() = (state as SessionState.Authenticated).generation

        suspend fun open() = apply {
            manager.restore()
            world.scope.runCurrent()
        }

        suspend fun signIn(account: String, sid: String?) = manager.adopt(world.pair(world.signedIn(account, sid)), SessionKind.Authenticated)

        /** As an app does it: [between] runs after the server's answer. */
        suspend fun signOut(between: suspend () -> Unit = {}) {
            val session = session
            manager.signingOut(session) {
                manager.farewell()
                if (world.online) world.signOut()
                between()
                manager.logout(session, revokeLater = !world.online)
            }
        }
    }

    private suspend fun World.reload(revokes: Boolean = true) = Page(this, revokes).open()

    private fun World.assertGone(case: String) {
        assertNull(jar, "$case: cookies")
        assertTrue(alive.isEmpty(), "$case: $alive")
    }

    @Test
    fun aRefreshAnsweredBesideASignOutDoesNotBringThePersonBack() = runTest {
        for (order in listOf("before the sign-out is sent", "after its answer", "after its end")) {
            val world = World(this)
            val page = Page(world).open()
            page.signIn("a", "s1")
            val wire = CompletableDeferred<Unit>()
            world.wire = wire
            val old = launch { page.manager.refresh() }
            runCurrent()
            val started = currentTime
            val answer = suspend {
                wire.complete(Unit)
                old.join()
            }
            val out = launch { page.signOut { if (order == "after its answer") answer() } }
            if (order == "before the sign-out is sent") {
                advanceTimeBy(3.seconds)
                assertEquals("a", page.account, "$order: it waits for the refresh")
                answer()
            }
            out.join()
            assertTrue(currentTime - started <= 5_000, "$order: ${currentTime - started}")
            if (order == "after its end") answer()
            runCurrent()
            world.assertGone(order)
            assertEquals(if (order == "before the sign-out is sent") 0 else 1, page.revoked, order)
            assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Done), page.state, order)
            assertTrue(world.marks.isEmpty(), order)
            assertNull(world.reload().account, order)
        }
    }

    /** A host that sends its own sign-out and runs no farewell before it. */
    @Test
    fun aSignOutWithoutAFarewellWaitsForTheRefreshToo() = runTest {
        val world = World(this)
        val page = Page(world).open()
        page.signIn("a", "s1")
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { page.manager.refresh() }
        launch {
            delay(3.seconds)
            wire.complete(Unit)
        }
        runCurrent()
        val session = page.session
        page.manager.signingOut(session) {
            world.signOut()
            page.manager.logout(session)
        }
        runCurrent()
        world.assertGone("no farewell")
        assertEquals(0, page.revoked, "it was ended the first time")
    }

    /** What began during the farewell is answered before the sign-out is sent; a refresh that hangs is waited for once only. */
    @Test
    fun aRefreshBegunDuringTheFarewellIsAnsweredFirst() = runTest {
        for (hangs in listOf(false, true)) {
            val world = World(this)
            val page = Page(world).open()
            page.signIn("a", "s1")
            val wire = CompletableDeferred<Unit>()
            world.wire = wire
            page.manager.registerFarewellHook { backgroundScope.launch { page.manager.refresh() } }
            val started = currentTime
            val out = launch { page.signOut() }
            advanceTimeBy(3.seconds)
            assertEquals("a", page.account, "it waits")
            if (!hangs) wire.complete(Unit)
            out.join()
            assertEquals(if (hangs) 5_000 else 3_000, currentTime - started)
            wire.complete(Unit)
            runCurrent()
            world.assertGone("hangs=$hangs")
            assertEquals(if (hangs) 1 else 0, page.revoked, "hangs=$hangs")
        }
    }

    /** The second sign-out may fail too: the mark is there, and the next load finishes it. */
    @Test
    fun aSignOutThatCannotBeMadeAgainIsMarked() = runTest {
        val world = World(this)
        val page = Page(world).open()
        page.signIn("a", "s1")
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { page.manager.refresh() }
        runCurrent()
        page.signOut()
        world.online = false
        wire.complete(Unit)
        runCurrent()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Pending), page.state)
        world.online = true
        assertNull(world.reload().account)
        world.assertGone("after the reload")
    }

    /** No store for marks and no way to revoke: the outcome says that the person may come back. */
    @Test
    fun whereNothingCanBeDoneItIsSaid() = runTest {
        for (named in listOf(true, false)) {
            val world = World(this)
            val page = Page(world, revokes = false, marked = named).open()
            page.signIn("a", "s1")
            val wire = CompletableDeferred<Unit>()
            world.wire = wire
            launch { page.manager.refresh() }
            runCurrent()
            page.signOut()
            wire.complete(Unit)
            runCurrent()
            val left = if (named) Erasure.Pending else Erasure.Failed
            assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, left), page.state, "marks=$named")
        }
    }

    @Test
    fun aRefreshOfAnotherTabBesideASignOutDoesNotEither() = runTest {
        for (order in listOf("before this tab knows", "after it ended")) {
            val world = World(this)
            val here = Page(world).open()
            here.signIn("a", "s1")
            val other = world.reload()
            assertEquals("a", other.account)
            advanceTimeBy(1.minutes)
            val wire = CompletableDeferred<Unit>()
            world.wire = wire
            val old = launch { other.manager.refresh() }
            runCurrent()
            here.signOut {
                if (order == "before this tab knows") {
                    wire.complete(Unit)
                    old.join()
                    assertEquals("a", other.account)
                }
            }
            wire.complete(Unit)
            runCurrent()
            assertEquals(SessionEnd.OtherTab, assertIs<SessionState.Unauthenticated>(other.state).cause, order)
            world.assertGone(order)
            assertEquals(1, other.revoked, order)
            assertNull(world.reload().account, order)
        }
    }

    /** Signed in again there before the old answer came: nothing is signed out of. */
    @Test
    fun aSignInOfAnotherTabIsNotSignedOutAgain() = runTest {
        val world = World(this)
        val here = Page(world).open()
        here.signIn("a", "s1")
        val other = world.reload()
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { other.manager.refresh() }
        runCurrent()
        here.signOut()
        here.signIn("a", "s2")
        wire.complete(Unit)
        runCurrent()
        assertEquals(0, other.revoked + here.revoked)
        assertEquals("a", here.account)
    }

    /** The same when this tab saw that sign-in and got no answer: no mark is left that would sign the person out at the next load. */
    @Test
    fun aSignInOfAnotherTabThatCouldNotBeAskedAboutLeavesNoMark() = runTest {
        val world = World(this)
        val here = Page(world).open()
        here.signIn("a", "s1")
        val other = world.reload()
        // Its cookies are not fresh: only the late answer is a reason to sign out again.
        advanceTimeBy(1.minutes)
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { other.manager.refresh() }
        runCurrent()
        here.signOut()
        runCurrent()
        world.online = false
        here.signIn("a", "s2")
        runCurrent()
        assertNull(other.account)
        wire.complete(Unit)
        runCurrent()
        assertTrue(world.marks.isEmpty())
        world.online = true
        assertEquals(0, other.revoked + here.revoked)
    }

    /** Nobody was known yet when the person signed out. */
    @Test
    fun aQuestionAnsweredAfterTheSignOutDoesNotEither() = runTest {
        val world = World(this)
        world.signedIn("a", "s1")
        world.online = false
        val page = Page(world).open()
        assertEquals<SessionState>(SessionState.Undetermined, page.state)
        world.online = true
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { page.manager.recheck() }
        runCurrent()
        world.signOut()
        page.manager.logout(null, revokeLater = false)
        wire.complete(Unit)
        runCurrent()
        world.assertGone("undetermined")
        assertEquals(1, page.revoked)
        assertNull(world.reload().account)
    }

    /** Without [TokenRefresher.revoke]: the session signed out of stays out, another one of the account is let in. */
    @Test
    fun whereNothingCanBeRevokedANewSessionOfTheAccountIsLetIn() = runTest {
        for ((old, new) in listOf("s1" to "s2", null to null, null to "s2")) {
            val case = "$old, then $new"
            val named = old != null
            val world = World(this)
            val page = Page(world, revokes = false).open()
            page.signIn("a", old)
            world.online = false
            page.signOut()
            world.online = true
            if (named) {
                repeat(3) {
                    val again = world.reload(revokes = false)
                    assertEquals<SessionState>(SessionState.Unauthenticated(null, Erasure.Pending), again.state, case)
                }
            }
            // Through a redirect, past this library.
            world.signedIn("a", new)
            val first = world.reload(revokes = false)
            if (!named) assertEquals<SessionState>(SessionState.Unauthenticated(null, Erasure.Failed), first.state, "$case: it says that it may return")
            assertEquals("a", if (named) first.account else world.reload(revokes = false).account, case)
            assertTrue(world.marks.isEmpty(), case)
        }
    }
}
