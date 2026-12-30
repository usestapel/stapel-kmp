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
import stapel.network.SessionCaller
import stapel.network.SessionMode
import stapel.runtime.DeviceOnlyStore
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

        /** What the answer to a status call waits for. */
        var asking: CompletableDeferred<Unit>? = null

        /** Whom the status call names, whatever a refresh says: a second access cookie, left from before. */
        var claimed: String? = null

        /** Status calls so far. Past the limit they fail, so that pages asking for ever end the test and not the run. */
        var statuses = 0

        /** The access cookie ran out: the server knows nobody until a refresh. */
        var lapsed = false

        /** The refresh cookie is out of the status call's reach, and the access cookie is gone. */
        var hidden = false

        /** What a page answers that cannot end a session: it has no such call, or the server always refuses it. */
        var denial: RevokeOutcome = RevokeOutcome.Unsupported

        /** The server refuses every refresh. */
        var refuses = false

        /** What happens right before a sign-out arrives. */
        var meanwhile: () -> Unit = {}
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

        /** Whose the cookies were said to be, by sign-out sent. */
        val named = mutableListOf<String?>()
        var asleep = false
        private val tabs = object : OtherTabs {
            override val changes: Flow<Unit> = world.writes.filter { it !== this@Page && !asleep }.map { }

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
                    if (world.refuses || sent == null || world.alive[sent.sid] != sent.n) return RefreshOutcome.Rejected(SessionEnd.Revoked)
                    val next = sent.copy(n = sent.n + 1)
                    world.alive[sent.sid] = next.n
                    world.wire?.await()
                    world.jar = next
                    world.lapsed = false
                    return RefreshOutcome.Rotated(world.pair(next))
                }

                override suspend fun cookieStatus(): CookieStatus {
                    check(++world.statuses <= 100) { "asked for ever" }
                    if (!world.online) return CookieStatus.Unknown("offline")
                    val sent = world.jar?.takeIf { world.alive[it.sid] == it.n } ?: return CookieStatus.SignedOut
                    world.asking?.await()
                    if (world.hidden) return CookieStatus.SignedOut
                    return CookieStatus.Live(world.claimed ?: sent.account, SessionKind.Authenticated, accessValid = !world.lapsed, accessExpiresAt = world.clock.now() + 15.minutes)
                }

                override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
                    if (!revokes) return world.denial
                    if (!world.online) return RevokeOutcome.NoAnswer()
                    named += accountId
                    world.meanwhile()
                    if (accountId != null && (world.lapsed || world.jar?.account != accountId)) return RevokeOutcome.OtherAccount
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

    /** The next person signed in before the late answer: it overwrites their cookies, and the app must not become the former one's. */
    @Test
    fun aLateAnswerDoesNotBringBackWhoSignedOutUnderTheNextPerson() = runTest {
        for (case in listOf("answered", "offline", "another tab's refresh")) {
            val world = World(this)
            val here = Page(world).open()
            here.signIn("a", "s1")
            val asks = if (case == "another tab's refresh") world.reload() else here
            val wire = CompletableDeferred<Unit>()
            world.wire = wire
            launch { asks.manager.refresh() }
            runCurrent()
            world.wire = null
            here.signOut()
            runCurrent()
            here.signIn("b", "s2")
            runCurrent()
            assertEquals("b", asks.account, case)
            if (case == "offline") world.online = false
            wire.complete(Unit)
            runCurrent()
            assertNull(asks.account, case)
            // What had begun under a session is held back only while the cookies may be the former one's.
            assertEquals(case == "offline", asks.manager.authenticator.isSucceeded(SessionCaller(1, "a")), case)
            val state = assertIs<SessionState.Unauthenticated>(asks.state)
            assertEquals(SessionEnd.AccountChanged to if (case == "offline") Erasure.Pending else Erasure.Done, state.cause to state.erasure, case)
            if (case == "offline") {
                world.online = true
                assertNull(world.reload().account, case)
            } else {
                assertEquals("a", asks.named.last(), case)
            }
            assertNull(world.jar, case)
            assertFalse("s1" in world.alive, case)
            assertTrue(world.marks.isEmpty(), case)
            asks.signIn("b", "s3")
            assertEquals("b", asks.account, case)
        }
    }

    /** The answer came to another page: this one sees the cookies of who signed out here, by a question or by its own refresh. */
    @Test
    fun whoSignedOutHereIsNotFollowedInTheCookies() = runTest {
        for (sees in listOf("question", "refresh")) for (sid in listOf("s1", "s9")) {
            val case = "$sees $sid"
            val world = World(this)
            val page = Page(world).open()
            page.signIn("a", "s1")
            page.signOut()
            page.signIn("b", "s2")
            world.signedIn("a", sid)
            if (sees == "question") page.manager.recheck() else page.manager.refresh()
            runCurrent()
            // Another session of theirs is a sign-in made since.
            assertEquals(if (sid == "s1") null else "a", page.account, case)
            assertEquals(if (sid == "s1") null else "a", world.jar?.account, case)
        }
    }

    /** The status names one person, and the refresh somebody who signed out here, however often they are asked. */
    @Test
    fun cookiesThatNameTwoPeopleAreNotAskedAboutForEver() = runTest {
        for (sees in listOf("question", "refresh")) {
            val world = World(this)
            val page = Page(world).open()
            page.signIn("a", "s1")
            page.signOut()
            page.signIn("b", "s2")
            world.signedIn("a", "s1")
            world.claimed = "c"
            if (sees == "question") page.manager.recheck() else page.manager.refresh()
            advanceTimeBy(1.minutes)
            assertTrue(world.statuses <= 20, "$sees: ${world.statuses} questions")
            assertNull(page.account, sees)
            assertEquals(SessionEnd.AccountChanged, assertIs<SessionState.Unauthenticated>(page.state, sees).cause, sees)
            world.claimed = null
            page.signIn("b", "s3")
            assertEquals("b", page.account, sees)
        }
    }

    /** The tab hears of the sign-out and of the next sign-in at once, when its own late answer has taken the cookies back. */
    @Test
    fun aTabThatOnlyHeardOfTheNextSignInDoesNotShowWhoSignedOut() = runTest {
        for (sid in listOf("s1", "s9")) {
            val world = World(this)
            val here = Page(world).open()
            here.signIn("a", "s1")
            val other = world.reload()
            val wire = CompletableDeferred<Unit>()
            world.wire = wire
            launch { other.manager.refresh() }
            runCurrent()
            world.wire = null
            other.asleep = true
            here.signOut()
            here.signIn("b", "s2")
            wire.complete(Unit)
            runCurrent()
            assertEquals("s1", world.jar?.sid)
            // Another session of theirs is a sign-in made since.
            if (sid != "s1") world.signedIn("a", sid)
            other.asleep = false
            world.writes.emit(here)
            runCurrent()
            assertEquals(if (sid == "s1") null else "a", other.account, sid)
            assertEquals(if (sid == "s1") null else sid, world.jar?.sid, sid)
            if (sid == "s1") {
                assertFalse("s1" in world.alive, "ended on the server")
                assertTrue(world.marks.isEmpty())
            }
        }
    }

    /** Hooks are told of the next person before they are shown, and never of the one who signed out. */
    @Test
    fun afterASignOutOnlyTheNextPersonIsAnnounced() = runTest {
        for (next in listOf("a", "b")) {
            val world = World(this)
            val page = Page(world).open()
            page.signIn("a", "s1")
            val told = mutableListOf<String?>()
            page.manager.registerStartHook { told += "$it over ${page.account}" }
            world.online = false
            page.signOut()
            world.online = true
            if (next == "b") {
                world.signOut()
                world.signedIn("b", "s2")
            }
            page.manager.recheck()
            runCurrent()
            assertEquals(if (next == "b") listOf<String?>("b over null") else emptyList(), told, next)
            assertEquals(if (next == "b") "b" else null, page.account, next)
            assertEquals(if (next == "b") 0 else 1, page.revoked, next)
            assertTrue(world.marks.isEmpty(), next)
        }
    }

    /** "The next person is coming" ends with nobody coming: an app whose open reads all ended for good would look dead. */
    @Test
    fun nobodyIsExpectedForEverAfterASessionEnded() = runTest {
        val ends = mapOf<String, suspend World.(Page) -> Unit>(
            "signed out" to { page -> page.signOut() },
            "signed out offline, asked again" to { page ->
                online = false
                page.signOut()
                page.manager.recheck()
            },
            "the server cannot end it" to { page ->
                online = false
                page.signOut()
                online = true
                page.manager.recheck()
            },
            "somebody else's cookies that cannot be renewed" to { page ->
                signOut()
                signedIn("b", "s2")
                lapsed = true
                refuses = true
                page.manager.recheck()
            },
            "a refresh answered after the end" to { page ->
                val answer = CompletableDeferred<Unit>()
                wire = answer
                val old = scope.launch { page.manager.refresh() }
                scope.runCurrent()
                page.signOut()
                answer.complete(Unit)
                old.join()
            },
            "signed out while the next one is announced" to { page ->
                page.signOut()
                signedIn("b", "s2")
                val room = CompletableDeferred<Unit>()
                page.manager.registerStartHook { room.await() }
                val found = scope.launch { page.manager.recheck() }
                scope.runCurrent()
                assertTrue(page.manager.authenticator.isSucceeded(SessionCaller(1, "a")), "announced")
                signOut()
                page.manager.logout(null, revokeLater = false)
                room.complete(Unit)
                found.join()
            },
        )
        for ((case, end) in ends) {
            val world = World(this)
            val page = Page(world, revokes = case != "the server cannot end it").open()
            page.signIn("a", "s1")
            val left = page.manager.authenticator.caller()!!
            world.end(page)
            runCurrent()
            assertNull(page.manager.authenticator.caller(), case)
            assertFalse(page.manager.authenticator.isSucceeded(left), case)
        }
    }

    /** Signed in again over the session of the same account: it is the new one that is signed out of. */
    @Test
    fun aSignInOverTheSameAccountIsMarkedByItsOwnSession() = runTest {
        val world = World(this)
        val page = Page(world, revokes = false).open()
        page.signIn("a", "s1")
        page.signIn("a", "s2")
        world.online = false
        page.signOut()
        world.online = true
        assertEquals<SessionState>(SessionState.Unauthenticated(null, Erasure.Pending), world.reload(revokes = false).state)
    }

    /** A second tap stops the sign-out that is being made once more: what is left for the next load is said. */
    @Test
    fun aSecondTapDoesNotHideWhatIsLeft() = runTest {
        val world = World(this)
        val page = Page(world).open()
        page.signIn("a", "s1")
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { page.manager.refresh() }
        runCurrent()
        page.signOut()
        val asking = CompletableDeferred<Unit>()
        world.asking = asking
        wire.complete(Unit)
        runCurrent()
        world.online = false
        page.manager.logout(null, revokeLater = true)
        asking.complete(Unit)
        runCurrent()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Pending), page.state)
        world.online = true
        assertNull(world.reload().account)
        world.assertGone("after the reload")
    }

    /** Nothing could be marked: the second tap says so too. */
    @Test
    fun aSecondTapSaysThatThePersonMayComeBack() = runTest {
        val world = World(this)
        val page = Page(world, marked = false).open()
        page.signIn("a", "s1")
        world.online = false
        page.signOut()
        page.manager.logout(null, revokeLater = true)
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Failed), page.state)
    }

    /** The next person signed in elsewhere between the question whose the cookies are and the repeated sign-out. */
    @Test
    fun aRepeatedSignOutDoesNotEndTheNextPersonsSession() = runTest {
        for (at in listOf("the next load", "a late refresh")) {
            val world = World(this)
            var page = Page(world).open()
            page.signIn("a", "s1")
            val wire = CompletableDeferred<Unit>()
            val next = {
                world.meanwhile = {}
                world.signOut()
                world.signedIn("b", "s2")
                Unit
            }
            if (at == "the next load") {
                world.online = false
                page.signOut()
                world.online = true
                world.meanwhile = next
                page = world.reload()
            } else {
                world.wire = wire
                launch { page.manager.refresh() }
                runCurrent()
                page.signOut()
                world.meanwhile = next
                wire.complete(Unit)
                runCurrent()
            }
            assertEquals(listOf<String?>("a"), page.named, at)
            assertEquals(0, page.revoked, at)
            assertEquals("b", world.jar?.account, at)
            assertTrue("s2" in world.alive, at)
            assertTrue(world.marks.isEmpty(), "$at: ${world.marks}")
            assertEquals("b", world.reload().account, at)
        }
    }

    /** An access cookie that ran out is nobody's: that is no sign that somebody else signed in. */
    @Test
    fun aRepeatedSignOutIsMadeAlsoWhenTheAccessCookieRanOut() = runTest {
        val world = World(this)
        val page = Page(world).open()
        page.signIn("a", "s1")
        world.online = false
        page.signOut()
        world.online = true
        world.lapsed = true
        val next = world.reload()
        assertNull(next.account)
        assertEquals(listOf<String?>("a", "a"), next.named)
        assertEquals(1, next.revoked)
        world.assertGone("run out")
        assertTrue(world.marks.isEmpty())
    }

    /** The page that saw the sign-out knows whose session it is without the status. */
    @Test
    fun aRepeatedSignOutNamesTheAccountThatLeft() = runTest {
        val world = World(this)
        val page = Page(world).open()
        page.signIn("a", "s1")
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { page.manager.refresh() }
        runCurrent()
        page.signOut()
        world.hidden = true
        wire.complete(Unit)
        runCurrent()
        assertEquals(listOf<String?>("a"), page.named)
        world.assertGone("named")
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

    /** Signed in there between the question and the sign-out: without a mark only the tabs' journal tells. */
    @Test
    fun aSignInOfAnotherTabDuringTheQuestionIsNotEnded() = runTest {
        val world = World(this)
        val here = Page(world, marked = false).open()
        here.signIn("a", "s1")
        val other = Page(world, marked = false).open()
        // Its cookies are not fresh: only the late answer is a reason to sign out again.
        advanceTimeBy(1.minutes)
        val wire = CompletableDeferred<Unit>()
        world.wire = wire
        launch { other.manager.refresh() }
        runCurrent()
        here.signOut()
        runCurrent()
        assertNull(other.account)
        // Asleep: it is not told of what follows, but may read.
        other.asleep = true
        world.asking = CompletableDeferred()
        wire.complete(Unit)
        runCurrent()
        here.signIn("a", "s2")
        world.asking?.complete(Unit)
        runCurrent()
        assertEquals(0, other.revoked)
        assertEquals("s2", world.jar?.sid)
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

    /** Without [TokenRefresher.revoke], or with a server that always refuses it: the session signed out of stays out, another one of the account is let in. */
    @Test
    fun whereNothingCanBeRevokedANewSessionOfTheAccountIsLetIn() = runTest {
        for (denial in listOf(RevokeOutcome.Unsupported, RevokeOutcome.Refused)) for ((old, new) in listOf("s1" to "s2", null to null, null to "s2")) {
            val case = "$denial: $old, then $new"
            val named = old != null
            val world = World(this)
            world.denial = denial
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
