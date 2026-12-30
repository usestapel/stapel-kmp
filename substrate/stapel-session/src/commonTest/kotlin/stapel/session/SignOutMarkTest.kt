@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import stapel.network.SessionMode
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.NetworkStatus
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.testing.FakeConnectivity
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun tokens(account: String, n: Int = 1): TokenPair {
    val claims = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"$account","exp":4000000000}""".encodeToByteArray())
    return TokenPair("h.$claims.s$n", "refresh-$account-$n")
}

/** Rules 18 and 19. A restart is a new manager over the same [Device]. */
class SignOutMarkTest {
    /** What outlives a process: the vault's record and the marks. [dieAt] stops the process for good before that step. */
    private class Device(var record: StoredSession? = null, val marks: MutableMap<String, String> = mutableMapOf()) {
        var failClear = false
        var lost = false
        var slowClear = false
        var failWrite = false
        var failMarks = false
        var failMarkRead = false
        var dieAt = Int.MAX_VALUE
        val steps = mutableListOf<String>()

        suspend fun step(name: String) {
            if (steps.size == dieAt) awaitCancellation()
            steps += name
        }

        val vault = object : TokenVault {
            override suspend fun read(): VaultRead =
                record?.let { if (lost) VaultRead.Unreadable("damaged", lost = true) else VaultRead.Present(it) } ?: VaultRead.Empty

            override suspend fun write(session: StoredSession) {
                step("store")
                check(!failWrite) { "the vault is full" }
                record = session
            }

            override suspend fun clear() {
                step("clear")
                if (slowClear) withTimeout(1.seconds) { awaitCancellation() }
                check(!failClear) { "the vault is busy" }
                record = null
            }
        }

        val store = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? {
                check(!failMarkRead) { "locked" }
                return marks[key]
            }

            override suspend fun write(key: String, value: String?) {
                step(if (value == null) "unmark" else "mark")
                check(!failMarks) { "the disk is full" }
                if (value == null) marks -= key else marks[key] = value
            }
        }

        /** The disk as it is now, for the next process. */
        fun afterRestart() = Device(record, marks.toMutableMap())
    }

    private class Run(
        scope: TestScope,
        val device: Device,
        val network: FakeConnectivity = FakeConnectivity(),
        store: DeviceOnlyStore? = device.store,
        mode: SessionMode = SessionMode.BearerTokens,
        cookies: Browser? = null,
        lifecycle: AppLifecycle? = null,
    ) {
        val revoked = mutableListOf<String?>()
        var revoke: suspend () -> RevokeOutcome = { RevokeOutcome.Revoked }
        var refreshGate: CompletableDeferred<Unit>? = null
        val events = mutableListOf<SessionEvent>()
        val manager = SessionManager(
            SessionDependencies(device.vault, scope.backgroundScope, scope.virtualTimeClock(), network, lifecycle = lifecycle, signOutMarks = store),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome {
                    refreshGate?.await()
                    return RefreshOutcome.Rotated(tokens(jwtAccountId(current.accessToken)!!, current.refreshToken.substringAfterLast('-').toInt() + 1))
                }

                override suspend fun refreshCookies(): RefreshOutcome = when {
                    cookies?.online != true -> RefreshOutcome.Transient("offline")
                    else -> cookies.account?.let { RefreshOutcome.Rotated(tokens(it)) } ?: RefreshOutcome.Rejected(SessionEnd.Expired)
                }

                override suspend fun cookieStatus(): CookieStatus? = when {
                    cookies?.online != true -> CookieStatus.Unknown("offline")
                    else -> cookies.account?.let { CookieStatus.Live(it, SessionKind.Authenticated, accessValid = true, accessExpiresAt = null) } ?: CookieStatus.SignedOut
                }

                override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
                    revoked += ended?.refreshToken
                    if (cookies != null) return cookies.signOut()
                    return this@Run.revoke()
                }
            },
            SessionConfig(mode = mode),
        )

        init {
            manager.registerFarewellHook { device.step("farewell") }
            manager.registerLogoutHook { device.step("hook $it") }
            scope.backgroundScope.launch { manager.events.toList(events) }
        }

        val account: String?
            get() = when (val s = manager.state.value) {
                is SessionState.Authenticated -> s.accountId
                is SessionState.Anonymous -> s.accountId
                else -> null
            }
        val generation: Long get() = (manager.state.value as SessionState.Authenticated).generation

        /** No reader sees a session. */
        suspend fun assertNobody(state: SessionState, message: String? = null) {
            assertEquals(state, manager.state.value, message)
            assertNull(manager.accessToken(), message)
            assertNull(manager.currentTokens(), message)
            assertNull(manager.authenticator.credential(), message)
        }
    }

    private class Front : AppLifecycle {
        override val phase = MutableStateFlow(AppPhase.Foreground)
        override val returns = MutableSharedFlow<Unit>()
    }

    private suspend fun TestScope.started(device: Device, network: FakeConnectivity = FakeConnectivity(), store: DeviceOnlyStore? = device.store) =
        Run(this, device, network, store).also { it.manager.restore() }

    private fun signedOut(erasure: Erasure) = SessionState.Unauthenticated(SessionEnd.Logout, erasure)

    @Test
    fun aFailedEraseIsSaidAndARestartSignsNobodyInAndErases() = runTest {
        for (slow in listOf(false, true)) for (offline in listOf(false, true)) {
            val case = "slow=$slow offline=$offline"
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = !slow; slowClear = slow }
            val run = started(device)
            run.manager.logout(run.generation, revokeLater = offline)
            run.assertNobody(signedOut(Erasure.Pending), case)

            // Still stuck: signed out, and said again.
            val stuck = started(device.afterRestart().apply { failClear = true })
            stuck.assertNobody(SessionState.Unauthenticated(null, Erasure.Pending), case)
            assertTrue(stuck.events.isEmpty(), case)

            val next = started(stuck.device.afterRestart())
            next.assertNobody(SessionState.Unauthenticated(null), case)
            assertNull(next.device.record, case)
            assertTrue(next.device.marks.isEmpty(), case)
        }
    }

    /** The residual: nothing on the device can be written, and the outcome says what that means. */
    @Test
    fun withoutAMarkTheOutcomeSaysThePersonMayComeBack() = runTest {
        for (noStore in listOf(true, false)) {
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true; failMarks = true }
            val run = started(device, store = device.store.takeUnless { noStore })
            run.manager.logout()
            run.assertNobody(signedOut(Erasure.Failed))
            assertEquals("a", started(device.afterRestart()).account)
        }
        // A mark store that fails alone fails nothing.
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failMarks = true }
        val run = started(device)
        run.manager.logout()
        run.assertNobody(signedOut(Erasure.Done))
        assertNull(device.record)
    }

    @Test
    fun aMarkThatCannotBeReadSignsNobodyInAndDeletesNothing() = runTest {
        for (garbled in listOf(true, false)) {
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated))
            if (garbled) device.marks["signed-out"] = "?" else device.failMarkRead = true
            val run = started(device)
            val unknown = SessionState.Unauthenticated(SessionEnd.StorageLost, Erasure.Unknown)
            run.assertNobody(unknown)
            assertEquals<SessionState>(unknown, run.manager.recheck())
            assertEquals("refresh-a-1", device.record?.tokens?.refreshToken)
            assertTrue(device.steps.isEmpty(), "${device.steps}")
        }
    }

    /** A mark that is damaged for good keeps nobody for ever: the person signs out, and the server is told of the pair. */
    @Test
    fun aSignOutUnderAnUnreadableMarkDeletesThePair() = runTest {
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated))
        device.marks["signed-out"] = "?"
        val run = started(device)
        run.manager.logout(null, revokeLater = true)
        run.assertNobody(signedOut(Erasure.Done))
        assertNull(device.record)
        assertTrue(device.marks.isEmpty())
        advanceTimeBy(1.minutes)
        assertEquals(listOf<String?>("refresh-a-1"), run.revoked)
    }

    /** Signed out of, and the record damaged since: that is no loss to tell of. */
    @Test
    fun aLostRecordUnderAMarkIsAFinishedSignOut() = runTest {
        for (signedOut in listOf(true, false)) {
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
            if (signedOut) started(device).manager.logout()
            val next = started(device.afterRestart().apply { lost = true })
            next.assertNobody(SessionState.Unauthenticated(SessionEnd.StorageLost.takeUnless { signedOut }))
            assertNull(next.device.record)
            assertTrue(next.device.marks.isEmpty())
        }
    }

    @Test
    fun aMarkThatCanBeReadAgainDecides() = runTest {
        for (signedOut in listOf(true, false)) for (restart in listOf(true, false)) {
            val case = "signedOut=$signedOut restart=$restart"
            val first = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
            if (signedOut) started(first).manager.logout()
            val run = started(first.afterRestart().apply { failMarkRead = true })
            assertNull(run.account, case)
            run.device.failMarkRead = false
            val after = if (restart) started(run.device.afterRestart()) else run.also { it.manager.recheck() }
            if (signedOut) {
                after.assertNobody(SessionState.Unauthenticated(null), case)
                assertNull(after.device.record, case)
            } else {
                assertEquals("a", after.account, case)
            }
        }
    }

    /** The device was locked at the start and is not when the person opens the app. */
    @Test
    fun whatCouldNotBeReadIsReadWhenTheAppIsBackInFront() = runTest {
        for (signedOut in listOf(true, false)) {
            val first = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
            if (signedOut) started(first).manager.logout()
            val front = Front()
            val run = Run(this, first.afterRestart().apply { failMarkRead = true }, lifecycle = front)
            run.manager.restore()
            front.returns.emit(Unit)
            runCurrent()
            run.assertNobody(SessionState.Unauthenticated(SessionEnd.StorageLost, Erasure.Unknown))
            run.device.failMarkRead = false
            front.returns.emit(Unit)
            runCurrent()
            assertEquals("a".takeUnless { signedOut }, run.account)
            assertEquals(signedOut, run.device.record == null)
            assertEquals(if (signedOut) emptyList() else listOf<SessionEvent>(SessionEvent.Discovered("a")), run.events)
        }
    }

    @Test
    fun theOrdinarySignOutKeepsItsOrderAndLeavesNothing() = runTest {
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated))
        val run = started(device)
        run.manager.logout()
        runCurrent()
        assertEquals(listOf("mark", "farewell", "clear", "unmark", "hook Logout"), device.steps)
        assertEquals<List<SessionEvent>>(listOf(SessionEvent.Ended(SessionEnd.Logout)), run.events)
        assertTrue(device.marks.isEmpty())
        assertEquals<SessionState>(SessionState.Unauthenticated(null), started(device.afterRestart()).manager.state.value)
        // An ordinary sign-in writes the pair and nothing else.
        device.steps.clear()
        run.manager.adopt(tokens("b"), SessionKind.Authenticated)
        assertEquals(listOf("store"), device.steps)
    }

    /** Nothing in the mark names the person or lets their token be known. */
    @Test
    fun theMarkHoldsNoTokenAndNoAccount() = runTest {
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
        started(device).manager.logout()
        val mark = device.marks.values.single()
        assertTrue(Regex("1\n[0-9a-f]+:[0-9a-f]+").matches(mark), mark)
        assertFalse("refresh" in mark)
    }

    /** Killed before each step of a sign-out in turn: back only when not even the first step was done. */
    @Test
    fun aProcessKilledAtAnyStepOfASignOutStartsSignedOut() = runTest {
        for (failClear in listOf(false, true)) {
            var steps: List<String>
            var at = 0
            do {
                val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { dieAt = at; this.failClear = failClear }
                val run = started(device)
                val session = run.generation
                backgroundScope.launch { run.manager.signingOut(session) { run.manager.logout(session) } }
                runCurrent()
                steps = device.steps.toList()
                assertEquals(if (at == 0) "a" else null, started(device.afterRestart()).account, "failClear=$failClear, killed after $steps")
                at++
            } while (steps.size == at - 1)
            assertEquals(if (failClear) listOf("mark", "farewell", "clear", "hook Logout") else listOf("mark", "farewell", "clear", "unmark", "hook Logout"), steps)
        }
    }

    /** The next person, or the same one again, signs in while the old pair is still stuck; killed before each step in turn. */
    @Test
    fun aLaterSignInIsNeverSignedOutByTheMark() = runTest {
        for (account in listOf("b", "a")) for (inTheSameRun in listOf(true, false)) for (markStays in listOf(false, true)) {
            var steps: List<String>
            var at = 0
            do {
                val case = "$account same=$inTheSameRun markStays=$markStays killed at $at"
                val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
                val first = started(device)
                first.manager.logout()
                assertEquals<SessionState>(signedOut(Erasure.Pending), first.manager.state.value)
                val run = if (inTheSameRun) first else started(device.afterRestart().apply { failClear = true })
                run.device.steps.clear()
                run.device.dieAt = at
                run.device.failMarks = markStays
                backgroundScope.launch { run.manager.adopt(tokens(account, 7), SessionKind.Authenticated) }
                runCurrent()
                steps = run.device.steps.toList()
                val next = started(run.device.afterRestart())
                assertEquals(account.takeIf { at > 0 }, next.account, case)
                if (at > 0) {
                    assertEquals("refresh-$account-7", next.manager.currentTokens()?.refreshToken, case)
                    // And after one more restart, and after the pair has rotated.
                    next.manager.refresh()
                    assertEquals("refresh-$account-8", started(next.device.afterRestart()).manager.currentTokens()?.refreshToken, case)
                }
                at++
            } while (steps.size == at - 1)
            assertEquals(listOf("store", "unmark"), steps)
        }
    }

    /** A pair refreshed on the way out is not stored behind the mark's back; a sign-out that did not happen leaves no mark. */
    @Test
    fun theMarkHoldsWhileThePairRotatesAndGoesWithASignOutThatDidNotEnd() = runTest {
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated))
        val run = started(device)
        run.manager.signingOut(run.generation) {
            run.manager.refresh()
            assertEquals("refresh-a-2", run.manager.currentTokens()?.refreshToken)
            assertNull(started(device.afterRestart()).account, "killed after the refresh")
        }
        assertEquals("a", run.account)
        assertTrue(device.marks.isEmpty())
        assertEquals("refresh-a-2", started(device.afterRestart()).manager.currentTokens()?.refreshToken)
    }

    /** The refresh began before the sign-out and is answered after its mark, during its hooks, or after its end. */
    @Test
    fun aRefreshAnsweredDuringOrAfterASignOutIsNotStoredAndItsPairIsRevoked() = runTest {
        for (failClear in listOf(false, true)) for (answered in listOf("after the mark", "in a hook", "after the end")) {
            val case = "$answered, failClear=$failClear"
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { this.failClear = failClear }
            val run = started(device)
            val gate = CompletableDeferred<Unit>().also { run.refreshGate = it }
            backgroundScope.launch { run.manager.refresh() }
            runCurrent()
            device.steps.clear()
            fun answer(now: String) {
                if (now == answered) gate.complete(Unit)
                runCurrent()
            }
            run.manager.registerLogoutHook { if (answered == "in a hook") gate.complete(Unit) }
            val session = run.generation
            run.manager.signingOut(session) {
                // Killed here the server may have rotated already; the vault holds the old pair.
                assertNull(started(device.afterRestart()).account, case)
                answer("after the mark")
                assertNull(started(device.afterRestart()).account, case)
                run.manager.logout(session, revokeLater = true)
            }
            answer("after the end")
            assertFalse("store" in device.steps, "$case: ${device.steps}")
            assertNull(started(device.afterRestart()).account, case)
            advanceTimeBy(1.minutes)
            assertEquals(listOf<String?>("refresh-a-2"), run.revoked, case)
            run.assertNobody(signedOut(if (failClear) Erasure.Pending else Erasure.Done), case)
        }
    }

    /** The vault refused the refreshed pairs, so it holds an older one than the session. */
    @Test
    fun theMarkNamesWhatTheVaultHoldsAndTheNewestPairIsRevoked() = runTest {
        for (landed in listOf(false, true)) {
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
            val run = started(device)
            device.failWrite = true
            repeat(12) { run.manager.refresh() }
            assertEquals("refresh-a-13", run.manager.currentTokens()?.refreshToken)
            assertEquals("refresh-a-1", device.record?.tokens?.refreshToken)
            // A write that was reported as failed may be there all the same.
            if (landed) device.record = StoredSession(tokens("a", 13), SessionKind.Authenticated)
            run.manager.logout(run.generation, revokeLater = true)
            run.assertNobody(signedOut(Erasure.Pending))
            assertNull(started(device.afterRestart()).account, "landed=$landed")
            advanceTimeBy(1.minutes)
            assertEquals(listOf<String?>("refresh-a-13"), run.revoked)
        }
    }

    /** Every end that clears the vault is held to the same: an ended session does not come back because the vault failed. */
    @Test
    fun anyEndThatCannotClearTheVaultIsMarked() = runTest {
        for (cause in SessionEnd.entries) {
            val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
            val run = started(device)
            run.manager.sessionLost(cause)
            run.assertNobody(SessionState.Unauthenticated(cause, Erasure.Pending), "$cause")
            assertNull(started(device.afterRestart()).account, "$cause")
        }
    }

    /** Outside a browser a sign-in the vault refuses goes on in memory: the account it replaced is not back after a restart. */
    @Test
    fun anAccountReplacedInMemoryOnlyDoesNotComeBack() = runTest {
        if (inBrowser) return@runTest
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true; failWrite = true }
        val run = started(device)
        run.manager.adopt(tokens("b"), SessionKind.Authenticated)
        assertEquals("b", run.account)
        assertNull(started(device.afterRestart()).account)
        // Its pair is not named by the mark: once the vault takes one, it stays signed in.
        device.failWrite = false
        run.manager.refresh()
        assertEquals("b", started(device.afterRestart()).account)
    }

    @Test
    fun aSignOutTheServerDidNotHearOfIsRepeatedWhenTheNetworkReturns() = runTest {
        val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)), FakeConnectivity(NetworkStatus.Offline))
        run.manager.logout(run.generation, revokeLater = true)
        run.assertNobody(signedOut(Erasure.Done))
        assertNull(run.device.record, "nothing is kept on the device for it")
        advanceTimeBy(30.minutes)
        assertTrue(run.revoked.isEmpty(), "nothing is sent while offline")
        run.network.set(NetworkStatus.Online())
        advanceTimeBy(1.seconds)
        assertEquals(listOf<String?>("refresh-a-1"), run.revoked)
        advanceTimeBy(30.minutes)
        assertEquals(1, run.revoked.size)
        run.assertNobody(signedOut(Erasure.Done))
    }

    @Test
    fun theRepeatIsBoundedAndOneAtATime() = runTest {
        val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)))
        var open = 0
        run.revoke = {
            assertEquals(1, ++open)
            kotlinx.coroutines.delay(1.seconds)
            open--
            RevokeOutcome.NoAnswer()
        }
        run.manager.logout(run.generation, revokeLater = true)
        run.manager.adopt(tokens("b"), SessionKind.Authenticated)
        run.manager.logout(run.generation, revokeLater = true)
        advanceTimeBy(60.minutes)
        assertEquals(listOf("refresh-a-1" to 5, "refresh-b-1" to 5), run.revoked.groupingBy { it!! }.eachCount().toList())
        // A plain sign-out is the caller's business.
        run.manager.adopt(tokens("c"), SessionKind.Authenticated)
        run.manager.logout()
        advanceTimeBy(60.minutes)
        assertEquals(10, run.revoked.size)
    }

    /** A time limit inside the call is no answer either: the repeats go on, also those of the next sign-out. */
    @Test
    fun aRepeatThatTimesOutByItselfIsNotTheLast() = runTest {
        val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)))
        run.revoke = { if (run.revoked.size == 1) withTimeout(1.seconds) { awaitCancellation() } else RevokeOutcome.Revoked }
        run.manager.logout(run.generation, revokeLater = true)
        advanceTimeBy(60.minutes)
        assertEquals(listOf<String?>("refresh-a-1", "refresh-a-1"), run.revoked)
        run.manager.adopt(tokens("b"), SessionKind.Authenticated)
        run.manager.logout(run.generation, revokeLater = true)
        advanceTimeBy(60.minutes)
        assertEquals("refresh-b-1", run.revoked.last())
    }

    /** The server said how long: neither the pauses nor a network that returns ask it sooner. */
    @Test
    fun aRepeatWaitsAsLongAsTheServerAskedFor() = runTest {
        val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)))
        run.revoke = { if (run.revoked.size == 1) RevokeOutcome.NoAnswer(4.minutes) else RevokeOutcome.Revoked }
        run.manager.logout(run.generation, revokeLater = true)
        advanceTimeBy(2.minutes)
        assertEquals(1, run.revoked.size)
        run.network.set(NetworkStatus.Offline)
        run.network.set(NetworkStatus.Online())
        advanceTimeBy(1.minutes)
        assertEquals(1, run.revoked.size)
        advanceTimeBy(3.minutes)
        assertEquals(2, run.revoked.size)
    }

    /** A wait without measure holds back neither this repeat for good nor the next person's behind it. */
    @Test
    fun aRepeatWaitsNoLongerThanItsBound() = runTest {
        val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)))
        run.revoke = { if (run.revoked.size == 1) RevokeOutcome.NoAnswer(365.days) else RevokeOutcome.Revoked }
        run.manager.logout(run.generation, revokeLater = true)
        run.manager.adopt(tokens("b"), SessionKind.Authenticated)
        run.manager.logout(run.generation, revokeLater = true)
        advanceTimeBy(7.minutes)
        assertEquals(listOf<String?>("refresh-a-1", "refresh-a-1", "refresh-b-1"), run.revoked)
    }

    /** The server's definite "no" is not asked for again. */
    @Test
    fun aRefusedRepeatIsTheLast() = runTest {
        val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)))
        run.revoke = { RevokeOutcome.Refused }
        run.manager.logout(run.generation, revokeLater = true)
        advanceTimeBy(60.minutes)
        assertEquals(1, run.revoked.size)
    }

    @Test
    fun aNewSignInOfTheSameAccountCancelsTheRepeatAndAnothersDoesNot() = runTest {
        for (account in listOf("a", "b")) {
            val run = started(Device(StoredSession(tokens("a"), SessionKind.Authenticated)), FakeConnectivity(NetworkStatus.Offline))
            run.manager.logout(run.generation, revokeLater = true)
            run.manager.adopt(tokens(account, 7), SessionKind.Authenticated)
            run.network.set(NetworkStatus.Online())
            advanceTimeBy(30.minutes)
            assertEquals(if (account == "a") emptyList() else listOf<String?>("refresh-a-1"), run.revoked, account)
            assertEquals(account, run.account)
        }
    }

    @Test
    fun aPairFoundUnderItsMarkIsRevoked() = runTest {
        val device = Device(StoredSession(tokens("a"), SessionKind.Authenticated)).apply { failClear = true }
        val run = started(device, FakeConnectivity(NetworkStatus.Offline))
        run.manager.logout(run.generation, revokeLater = true)
        val next = started(device.afterRestart())
        assertNull(next.device.record)
        advanceTimeBy(1.minutes)
        assertEquals(listOf<String?>("refresh-a-1"), next.revoked)
    }

    /** The jar every page of the browser shares; it outlives them. */
    private class Browser(var account: String? = null, var online: Boolean = true) {
        fun signOut(): RevokeOutcome = if (online) RevokeOutcome.Revoked.also { account = null } else RevokeOutcome.NoAnswer()
    }

    private suspend fun TestScope.page(browser: Browser, device: Device) =
        Run(this, device, mode = SessionMode.HttpOnlyCookies, cookies = browser).also { it.manager.restore() }

    @Test
    fun anOfflineSignOutUnderCookiesHoldsAfterAReload() = runTest {
        val browser = Browser("a")
        val page = page(browser, Device())
        assertEquals("a", page.account)
        browser.online = false
        page.manager.logout(page.generation, revokeLater = true)
        page.assertNobody(signedOut(Erasure.Pending))

        // Loaded offline: nobody, and no form that a sign-in could be made from.
        val offline = page(browser, page.device.afterRestart())
        offline.assertNobody(SessionState.Undetermined)
        browser.online = true
        advanceTimeBy(3.seconds)
        offline.assertNobody(SessionState.Unauthenticated(null))
        assertNull(browser.account, "the server cleared the cookies")
        assertTrue(offline.device.marks.isEmpty())
        assertTrue(offline.events.isEmpty())

        // The page that was signed out of, asked again before any reload.
        browser.account = "a"
        page.manager.recheck()
        page.assertNobody(signedOut(Erasure.Pending))
        assertNull(browser.account)
    }

    /** A second tap says what the first did, not that everything is gone. */
    @Test
    fun aSecondSignOutKeepsWhatTheFirstLeft() = runTest {
        val browser = Browser("a")
        val page = page(browser, Device())
        val session = page.generation
        browser.online = false
        repeat(2) { page.manager.logout(session, revokeLater = true) }
        page.assertNobody(signedOut(Erasure.Pending))
    }

    @Test
    fun theMarkOfACookieSignOutEndsNobodyElse() = runTest {
        val browser = Browser("A")
        val page = page(browser, Device())
        browser.online = false
        page.manager.logout(page.generation, revokeLater = true)
        browser.online = true
        // Another front end signed in as somebody else on the same cookies.
        browser.account = "b"
        val other = page(browser, page.device.afterRestart())
        assertEquals("b", other.account)
        assertTrue(other.revoked.isEmpty() && other.device.marks.isEmpty())

        // The same person signs in here again.
        browser.account = "a"
        page.manager.adopt(tokens("a", 7), SessionKind.Authenticated)
        val again = page(browser, page.device.afterRestart())
        assertEquals("a", again.account)
        assertTrue(again.revoked.isEmpty())
    }

    @Test
    fun aCookieSignOutTheServerHeardLeavesNoMarkAndACrashBeforeItDoes() = runTest {
        val browser = Browser("a")
        val page = page(browser, Device())
        val session = page.generation
        page.manager.signingOut(session) {
            page.manager.farewell()
            // Closed before the server was asked.
            val closed = page(Browser("a"), page.device.afterRestart())
            closed.assertNobody(SessionState.Unauthenticated(null))
            browser.signOut()
            page.manager.logout(session)
        }
        page.assertNobody(signedOut(Erasure.Done))
        assertTrue(page.device.marks.isEmpty())
    }

    /** The pair an earlier build left and that cannot be deleted signs nobody in once it was dealt with. */
    @Test
    fun anEarlierBuildsPairThatStaysIsNotSentByTheNextStart() = runTest {
        val device = Device(StoredSession(tokens("old"), SessionKind.Authenticated)).apply { failClear = true }
        val sent = mutableListOf<String>()
        fun start(device: Device, status: CookieStatus) = SessionManager(
            SessionDependencies(RecordingVault(), backgroundScope, virtualTimeClock(), legacyVault = device.vault, signOutMarks = device.store),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome {
                    sent += current.refreshToken
                    return RefreshOutcome.Rotated(tokens("old", 2))
                }

                override suspend fun refreshCookies(): RefreshOutcome = RefreshOutcome.Transient("not asked")

                override suspend fun cookieStatus() = status
            },
            SessionConfig(mode = SessionMode.HttpOnlyCookies),
        )
        val member = start(device, CookieStatus.Live("a", SessionKind.Authenticated, accessValid = true, accessExpiresAt = null))
        member.restore()
        assertIs<SessionState.Authenticated>(member.state.value)
        member.logout()
        val next = start(device.afterRestart().apply { failClear = true }, CookieStatus.SignedOut)
        next.restore()
        assertEquals<SessionState>(SessionState.Unauthenticated(null), next.state.value)
        assertTrue(sent.isEmpty())
    }
}
