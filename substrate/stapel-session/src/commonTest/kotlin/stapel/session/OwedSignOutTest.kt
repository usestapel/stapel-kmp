@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import stapel.network.SessionMode
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.LogLevel
import stapel.runtime.NetworkStatus
import stapel.runtime.StapelLogger
import stapel.session.vault.InMemoryTokenVault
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
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun part(json: String) = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(json.encodeToByteArray())

private fun tokens(account: String, n: Int = 1): TokenPair =
    TokenPair("h.${part("""{"user_id":"$account","email":"$account@example.com","exp":4000000000}""")}.signed$n", "refresh-$account-$n")

/** Rule 19 over a restart. A process is a [Run] over the same [Disk]; [Run.die] ends it. */
class OwedSignOutTest {
    private class Disk(var record: StoredSession? = StoredSession(tokens("a"), SessionKind.Authenticated)) {
        val slots = arrayOfNulls<StoredSession>(OWED_SIGN_OUT_SLOTS)
        val steps = mutableListOf<String>()

        /** Stops the process for good before that step. */
        var dieAt = Int.MAX_VALUE
        var refuse = false
        var hang = false
        var locked = false

        /** The session's own vault: its deletion throws, or ends only when this is completed. */
        var eraseFails = false
        var erasing: CompletableDeferred<Unit>? = null

        private suspend fun step(name: String) {
            if (steps.size == dieAt) awaitCancellation()
            steps += name
        }

        val vault = object : TokenVault {
            override suspend fun read(): VaultRead = record?.let { VaultRead.Present(it) } ?: VaultRead.Empty

            override suspend fun write(session: StoredSession) {
                step("store")
                record = session
            }

            override suspend fun clear() {
                step("erase")
                check(!eraseFails) { "the vault is broken" }
                erasing?.await()
                record = null
            }
        }

        val owed = OwedSignOutVaults { index ->
            object : TokenVault {
                override suspend fun read(): VaultRead = when {
                    locked -> VaultRead.Unreadable("locked")
                    else -> slots[index]?.let { VaultRead.Present(it) } ?: VaultRead.Empty
                }

                override suspend fun write(session: StoredSession) {
                    step("owe")
                    if (hang) awaitCancellation()
                    check(!refuse) { "full: ${session.tokens.refreshToken}" }
                    slots[index] = session
                }

                override suspend fun clear() {
                    slots[index] = null
                }
            }
        }

        val kept: List<String> get() = slots.filterNotNull().map { it.tokens.refreshToken }.sorted()
    }

    private class Front : AppLifecycle {
        override val phase = MutableStateFlow(AppPhase.Foreground)
        override val returns = MutableSharedFlow<Unit>()
    }

    /** A mark store that works, throws, or never answers. */
    private class Marks : DeviceOnlyStore {
        enum class Fault { None, Throws, Hangs }

        var fault = Fault.None

        val texts = mutableMapOf<String, String>()

        private suspend fun trouble() = when (fault) {
            Fault.None -> Unit
            Fault.Throws -> error("the disk is full")
            Fault.Hangs -> awaitCancellation()
        }

        override suspend fun read(key: String): String? {
            trouble()
            return texts[key]
        }

        override suspend fun write(key: String, value: String?) {
            trouble()
            if (value == null) texts -= key else texts[key] = value
        }
    }

    private class Run(
        val test: TestScope,
        val disk: Disk,
        val network: FakeConnectivity = FakeConnectivity(),
        slots: OwedSignOutVaults? = disk.owed,
        clock: Clock = test.virtualTimeClock(),
        vault: TokenVault = disk.vault,
        marks: DeviceOnlyStore? = null,
    ) {
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
        val told = mutableListOf<String>()
        val given = mutableListOf<TokenPair>()
        val refreshed = mutableListOf<String>()
        val log = mutableListOf<String>()
        var renewed: TokenPair? = null
        var answer: suspend (String) -> RevokeOutcome = { RevokeOutcome.Revoked }
        val front = Front()
        val manager = SessionManager(
            SessionDependencies(
                vault, scope, clock, network, lifecycle = front, owedSignOuts = slots,
                signOutMarks = marks,
                logger = object : StapelLogger {
                    override fun isEnabled(level: LogLevel, tag: String): Boolean = true

                    override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
                        log += "$level $message ${error?.message.orEmpty()} $fields"
                    }
                },
            ),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome {
                    refreshed += current.refreshToken
                    return renewed?.let { RefreshOutcome.Rotated(it) } ?: RefreshOutcome.Transient("not asked")
                }

                override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
                    given += ended!!
                    told += ended.refreshToken
                    return answer(ended.refreshToken)
                }
            },
            SessionConfig(mode = SessionMode.BearerTokens),
        )

        val account: String? get() = (manager.state.value as? SessionState.Authenticated)?.accountId
        val generation: Long get() = when (val now = manager.state.value) {
            is SessionState.Authenticated -> now.generation
            is SessionState.Anonymous -> now.generation
            else -> error("nobody")
        }

        suspend fun signOut() = manager.logout(generation, revokeLater = true)

        suspend fun signIn(name: String, n: Int = 1) = manager.adopt(tokens(name, n), SessionKind.Authenticated)

        fun online() = network.set(NetworkStatus.Online())

        fun die() {
            scope.cancel()
            test.runCurrent()
        }
    }

    private fun offline() = FakeConnectivity(NetworkStatus.Offline)

    private suspend fun TestScope.start(disk: Disk, network: FakeConnectivity = FakeConnectivity(), marks: DeviceOnlyStore? = null) =
        Run(this, disk, network, marks = marks).also {
            it.manager.restore()
            runCurrent()
        }

    /** [who] signed out offline, and the process is gone. */
    private suspend fun TestScope.owing(vararg who: String): Disk {
        val disk = Disk(null)
        val run = start(disk, offline())
        for (it in who) {
            run.signIn(it)
            run.signOut()
        }
        run.die()
        assertEquals(who.map { "refresh-$it-1" }.sorted(), disk.kept)
        return disk
    }

    @Test
    fun anOfflineSignOutIsToldOnceByTheNextProcess() = runTest {
        val disk = Disk()
        val first = start(disk, offline())
        first.signOut()
        assertTrue(disk.steps.indexOf("owe") in 0 until disk.steps.indexOf("erase"), "${disk.steps}")
        first.die()
        assertNull(disk.record)

        val next = start(disk, offline())
        assertEquals(SessionState.Unauthenticated(null), next.manager.state.value)
        advanceTimeBy(60.minutes)
        assertTrue(next.told.isEmpty())
        next.online()
        advanceTimeBy(60.minutes)
        assertEquals(listOf("refresh-a-1"), next.told)
        assertTrue(disk.kept.isEmpty())
        assertTrue(first.told.isEmpty())
        next.die()

        val last = start(disk)
        advanceTimeBy(60.minutes)
        assertTrue(last.told.isEmpty())
    }

    /** At every step of the sign-out: what the next process finds is the sign-in or the debt. */
    @Test
    fun aProcessKilledOnTheWayLeavesTheSignInOrTheDebt() = runTest {
        for (at in 0..2) {
            val disk = Disk().apply { dieAt = at }
            val run = start(disk, offline())
            run.scope.launch { run.signOut() }
            runCurrent()
            run.die()
            disk.dieAt = Int.MAX_VALUE
            assertTrue(disk.record != null || disk.kept == listOf("refresh-a-1"), "$at: ${disk.steps}")

            val next = start(disk)
            advanceTimeBy(60.minutes)
            // Without a mark store the sign-in is back, and its own credential is not ended behind it.
            if (next.account != null) assertTrue(next.told.isEmpty(), "$at: ${next.told}")
            else assertEquals(listOf("refresh-a-1"), next.told, "$at")
            assertTrue(disk.kept.isEmpty(), "$at")
            next.die()
        }
    }

    @Test
    fun theSameAccountInAgainOwesNothing() = runTest {
        // In the same process, in the next one before the network, and stored when the process ended before the slot was emptied.
        val here = start(Disk(), offline())
        here.signOut()
        here.signIn("a", 2)
        here.online()
        advanceTimeBy(60.minutes)
        assertTrue(here.told.isEmpty())
        assertTrue(here.disk.kept.isEmpty())

        val next = start(owing("a"), offline())
        next.signIn("A", 2)
        next.online()
        advanceTimeBy(60.minutes)
        assertTrue(next.told.isEmpty())
        assertTrue(next.disk.kept.isEmpty())
        assertEquals("A", next.account)

        val stored = start(owing("a").apply { record = StoredSession(tokens("a", 2), SessionKind.Authenticated) })
        advanceTimeBy(60.minutes)
        assertTrue(stored.told.isEmpty())
        assertTrue(stored.disk.kept.isEmpty())
        assertEquals("a", stored.account)
    }

    /** The debt of the session that came after the sign-in is a new one. */
    @Test
    fun aSecondSignOutOfTheAccountIsOwedAnew() = runTest {
        val run = start(owing("a"), offline())
        run.signIn("a", 2)
        run.signOut()
        run.online()
        advanceTimeBy(60.minutes)
        assertEquals(listOf("refresh-a-2"), run.told)
    }

    @Test
    fun anotherPersonsSessionIsLeftAlone() = runTest {
        val run = start(owing("a", "b"), offline())
        run.signIn("c")
        run.online()
        advanceTimeBy(60.minutes)
        assertEquals(listOf("refresh-a-1", "refresh-b-1"), run.told.sorted())
        assertEquals("c", run.account)
        assertEquals("refresh-c-1", run.disk.record?.tokens?.refreshToken)
        assertEquals(tokens("c"), run.manager.currentTokens())
        assertTrue(run.disk.kept.isEmpty())
    }

    @Test
    fun aSignInAndAStartDoNotWaitForTheServer() = runTest {
        val run = Run(this, owing("a"))
        run.answer = { awaitCancellation() }
        run.manager.restore()
        runCurrent()
        assertEquals(listOf("refresh-a-1"), run.told, "asked at once")
        run.signIn("b")
        assertEquals("b", run.account)
        assertEquals(0L, currentTime)
    }

    /** Another account signs in while the person is still signing out: nobody will say whether the server heard. */
    @Test
    fun aSignOutOvertakenByAnotherSignInIsOwed() = runTest {
        val run = start(Disk())
        val request = CompletableDeferred<Unit>()
        val out = launch { run.manager.signingOut(run.generation) { request.await() } }
        runCurrent()
        run.signIn("b")
        advanceTimeBy(1.minutes)
        assertTrue(run.told.isEmpty(), "not beside the sign-out's own request")
        request.complete(Unit)
        out.join()
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1"), run.told)
        assertEquals("b", run.account)
        // A change of the account alone is nobody's sign-out.
        run.signIn("c")
        advanceTimeBy(1.minutes)
        assertEquals(1, run.told.size)
    }

    @Test
    fun aDebtEndsAfterThirtyDaysAndWithItsToken() = runTest {
        for (short in listOf(false, true)) {
            val expiry = virtualTimeClock().now() + 2.days
            val refresh = if (short) "h.${part("""{"exp":${expiry.epochSeconds}}""")}.s" else "opaque"
            val disk = Disk(StoredSession(TokenPair(tokens("a").accessToken, refresh), SessionKind.Authenticated))
            val run = start(disk, offline())
            run.signOut()
            run.die()
            advanceTimeBy(if (short) 1.days else 29.days)
            val before = start(disk, offline())
            assertEquals(1, disk.kept.size)
            before.die()
            advanceTimeBy(2.days)
            val next = Run(this, disk).also { it.answer = { RevokeOutcome.NoAnswer() } }
            next.manager.restore()
            advanceTimeBy(60.minutes)
            assertEquals(1, next.told.size, "short=$short: asked once, however old")
            assertTrue(disk.kept.isEmpty(), "short=$short")
        }
    }

    @Test
    fun theServersWaitHoldsAlsoForTheHurried() = runTest {
        val run = start(owing("a"), offline())
        run.answer = { if (run.told.size == 1) RevokeOutcome.NoAnswer(4.minutes) else RevokeOutcome.Revoked }
        run.online()
        runCurrent()
        assertEquals(1, run.told.size)
        assertFalse(run.manager.settleOwedSignOuts())
        run.front.returns.emit(Unit)
        advanceTimeBy(3.minutes)
        assertEquals(1, run.told.size)
        advanceTimeBy(2.minutes)
        assertEquals(2, run.told.size)
        assertTrue(run.manager.settleOwedSignOuts())
    }

    @Test
    fun afterItsTriesADebtWaitsForTheNextOccasion() = runTest {
        val disk = owing("b")
        val next = Run(this, disk).also { it.answer = { RevokeOutcome.NoAnswer() } }
        next.manager.restore()
        advanceTimeBy(60.minutes)
        assertEquals(5, next.told.size)
        assertEquals(listOf("refresh-b-1"), disk.kept)
        next.answer = { RevokeOutcome.Revoked }
        next.front.returns.emit(Unit)
        advanceTimeBy(1.seconds)
        assertEquals(6, next.told.size)
        assertTrue(disk.kept.isEmpty())
    }

    /** The worker and a caller in a hurry at the same time. */
    @Test
    fun aDebtIsNeverToldTwiceAtOnce() = runTest {
        val run = Run(this, owing("a", "b"))
        var open = 0
        var most = 0
        var heard = false
        run.answer = {
            most = maxOf(most, ++open)
            delay(500)
            open--
            if (heard) RevokeOutcome.Revoked else RevokeOutcome.NoAnswer()
        }
        run.manager.restore()
        runCurrent()
        // An answer would end the debt, and nobody could ask again: without one only the guard keeps the others from it.
        val asked = List(3) { launch { assertFalse(run.manager.settleOwedSignOuts()) } }
        asked.forEach { it.join() }
        assertEquals(listOf("refresh-a-1", "refresh-b-1"), run.told.sorted())
        heard = true
        advanceTimeBy(60.minutes)
        assertEquals(listOf("refresh-a-1", "refresh-a-1", "refresh-b-1", "refresh-b-1"), run.told.sorted())
        assertEquals(1, most)
        assertTrue(run.manager.settleOwedSignOuts())
    }

    /** It could be the account of the session that is live now, and that one is not ended for an old sign-out. */
    @Test
    fun anUnknownAccountOnEitherSideCancelsTheDebt() = runTest {
        val nameless = TokenPair("h.${part("{}")}.s", "refresh-nameless-1")
        val signedIn = start(owing("a"), offline())
        signedIn.manager.adopt(nameless, SessionKind.Authenticated)
        val owed = start(Disk(StoredSession(nameless, SessionKind.Authenticated)), offline())
        owed.signOut()
        assertEquals(listOf("refresh-nameless-1"), owed.disk.kept)
        owed.signIn("b")
        for (run in listOf(signedIn, owed)) {
            run.online()
            advanceTimeBy(60.minutes)
            assertTrue(run.told.isEmpty(), "${run.told}")
            assertTrue(run.disk.kept.isEmpty())
        }
    }

    /** Never online: nobody could ask, and the credential goes all the same, whether the app keeps running or is started again. */
    @Test
    fun aDebtNobodyCouldAskAboutEndsAfterSixtyDays() = runTest {
        for (restarted in listOf(true, false)) {
            val disk = Disk()
            var run = start(disk, offline())
            run.signOut()
            advanceTimeBy(59.days)
            if (restarted) {
                run.die()
                run = start(disk, offline())
            }
            assertEquals(1, disk.kept.size, "restarted=$restarted: not asked yet")
            if (restarted) run.die()
            advanceTimeBy(2.days)
            // Online now, and too late to ask.
            if (restarted) run = start(disk) else run.online()
            advanceTimeBy(60.minutes)
            assertTrue(disk.kept.isEmpty(), "restarted=$restarted")
            assertTrue(run.told.isEmpty(), "restarted=$restarted: ${run.told}")
            assertTrue(run.manager.settleOwedSignOuts())
            run.die()
        }
    }

    /** The same without a slot: what is only in memory is not kept for longer either. */
    @Test
    fun aDebtInMemoryEndsAfterSixtyDaysToo() = runTest {
        val run = Run(this, Disk(), offline(), slots = null)
        run.manager.restore()
        run.signOut()
        advanceTimeBy(59.days)
        assertFalse(run.manager.settleOwedSignOuts())
        advanceTimeBy(2.days)
        assertTrue(run.manager.settleOwedSignOuts())
        run.online()
        advanceTimeBy(60.minutes)
        assertTrue(run.told.isEmpty())
    }

    /** Dated weeks ago or far ahead by a clock that was wrong: asked about all the same, and gone within the limit of the clock that is right. */
    @Test
    fun aWrongClockNeitherDropsADebtUnaskedNorKeepsItForLonger() = runTest {
        val right = virtualTimeClock()
        for ((off, later) in listOf(-40 to 10, 400 to 31)) {
            val disk = Disk()
            val wrong = object : Clock {
                override fun now() = right.now() + off.days
            }
            val first = Run(this, disk, offline(), clock = wrong)
            first.manager.restore()
            first.signOut()
            first.die()
            start(disk, offline()).die()
            assertEquals(1, disk.kept.size, "$off: not asked yet")
            advanceTimeBy(later.days)
            val next = Run(this, disk).also { it.answer = { RevokeOutcome.NoAnswer() } }
            next.manager.restore()
            advanceTimeBy(60.minutes)
            assertEquals(1, next.told.size, "$off")
            assertTrue(disk.kept.isEmpty(), "$off")
            next.die()
        }
    }

    /** A process beside another one over the same slots, each with a session of its own. */
    private suspend fun TestScope.beside(disk: Disk) = Run(this, disk, offline(), vault = InMemoryTokenVault()).also {
        it.manager.restore()
        runCurrent()
    }

    @Test
    fun anotherProcessesDebtIsNotOverwritten() = runTest {
        val disk = Disk(null)
        val (one, two) = List(2) { beside(disk) }
        one.signIn("a")
        one.signOut()
        two.signIn("b")
        two.signOut()
        assertEquals(listOf("refresh-a-1", "refresh-b-1"), disk.kept)
        // No slot is left for a fifth: it is repeated from memory, and nobody's is taken for it.
        for (it in listOf("c", "d")) {
            one.signIn(it)
            one.signOut()
        }
        val three = Run(this, disk, offline(), slots = OwedSignOutVaults { index -> Late(disk.owed.slot(index)) }, vault = InMemoryTokenVault())
        three.manager.restore()
        runCurrent()
        three.signIn("e")
        three.signOut()
        assertEquals(listOf("a", "b", "c", "d").map { "refresh-$it-1" }, disk.kept)
        three.online()
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-e-1"), three.told)
        assertEquals(4, disk.kept.size)
    }

    /** Found empty at the start: the others wrote after that. */
    private class Late(private val vault: TokenVault) : TokenVault by vault {
        private var first = true

        override suspend fun read(): VaultRead = if (first) VaultRead.Empty.also { first = false } else vault.read()
    }

    @Test
    fun anotherProcessesDebtIsNotSwept() = runTest {
        val disk = Disk(null)
        val one = beside(disk)
        one.signIn("a")
        one.signOut()
        // The other one found it, told of it, and put a debt of its own into the slot.
        val two = beside(disk)
        two.online()
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1"), two.told)
        assertTrue(disk.kept.isEmpty())
        two.network.set(NetworkStatus.Offline)
        two.signIn("b")
        two.signOut()
        assertEquals("refresh-b-1", disk.slots[0]?.tokens?.refreshToken)
        one.online()
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1"), one.told)
        assertEquals(listOf("refresh-b-1"), disk.kept)
    }

    @Test
    fun settlingIsBounded() = runTest {
        val run = start(owing("a"), offline())
        assertFalse(run.manager.settleOwedSignOuts(), "offline")
        run.answer = { awaitCancellation() }
        run.online()
        val began = currentTime
        assertFalse(run.manager.settleOwedSignOuts(2.seconds))
        assertTrue(currentTime - began <= 2_000)
        assertTrue(start(Disk()).manager.settleOwedSignOuts(), "nothing owed")
    }

    @Test
    fun aStorageThatRefusesLeavesTheRepeatOfThisProcess() = runTest {
        for (hang in listOf(false, true)) {
            val disk = Disk().apply { refuse = !hang; this.hang = hang }
            val run = start(disk, offline())
            run.signOut()
            assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), run.manager.state.value)
            assertNull(disk.record)
            assertEquals(1, run.log.count { it.startsWith("Warn") && "not stored" in it }, "${run.log}")
            run.online()
            advanceTimeBy(1.minutes)
            assertEquals(listOf("refresh-a-1"), run.told)
            assertTrue(run.log.none { "refresh-a" in it }, "${run.log}")
        }
    }

    /** Locked again when a debt is to be written: nobody can say what is in the slots now, so none is touched. */
    @Test
    fun aSlotThatCannotBeReadBeforeAWriteIsNotOverwritten() = runTest {
        val disk = Disk(null)
        val (one, two) = List(2) { beside(disk) }
        one.signIn("a")
        one.signOut()
        two.signIn("b")
        two.signOut()
        val (slots, writes) = disk.slots.toList() to disk.steps.count { it == "owe" }
        disk.locked = true
        one.signIn("c")
        one.signOut()
        assertEquals(slots, disk.slots.toList())
        assertEquals(writes, disk.steps.count { it == "owe" })
        assertEquals(1, one.log.count { it.startsWith("Warn") && "not stored" in it }, "${one.log}")
        assertFalse(one.manager.settleOwedSignOuts(), "still owed")
        one.online()
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1", "refresh-c-1"), one.told.sorted())
        assertEquals(slots, disk.slots.toList(), "nor emptied")
        disk.locked = false
        one.front.returns.emit(Unit)
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-b-1"), disk.kept)
    }

    /** Locked at the start: read when the person is back. */
    @Test
    fun aSlotThatCannotBeReadIsReadLater() = runTest {
        val disk = owing("a").apply { locked = true }
        val run = start(disk)
        advanceTimeBy(1.minutes)
        assertTrue(run.told.isEmpty())
        assertFalse(run.manager.settleOwedSignOuts())
        disk.locked = false
        run.front.returns.emit(Unit)
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1"), run.told)
    }

    @Test
    fun whenThereAreTooManyTheOldestIsNotStored() = runTest {
        val disk = Disk(null)
        val run = start(disk, offline())
        for (it in listOf("a", "b", "c", "d", "e")) {
            run.signIn(it)
            run.signOut()
            advanceTimeBy(1.seconds)
        }
        assertEquals(listOf("b", "c", "d", "e").map { "refresh-$it-1" }, disk.kept)
        run.online()
        advanceTimeBy(60.minutes)
        assertEquals(5, run.told.distinct().size)
        assertEquals(5, run.told.size)
        assertTrue(disk.kept.isEmpty())
    }

    @Test
    fun aGuestsSignOutIsOwedToo() = runTest {
        val disk = Disk(StoredSession(tokens("guest"), SessionKind.Anonymous))
        val run = start(disk, offline())
        run.signOut()
        run.die()
        val next = start(disk)
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-guest-1"), next.told)
    }

    /** A vault of the app's own without a binding for the debts: today's repeat, and the log says so once. */
    @Test
    fun withoutSlotsNothingOutlivesTheProcess() = runTest {
        val run = Run(this, Disk(), offline(), slots = null)
        run.manager.restore()
        run.signOut()
        run.signIn("b")
        run.signOut()
        assertEquals(1, run.log.count { "OwedSignOuts is not bound" in it }, "${run.log}")
        assertTrue(run.disk.kept.isEmpty())
        run.online()
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1", "refresh-b-1"), run.told)

        // A vault that forgets on purpose is no reason to warn.
        val kiosk = Run(this, Disk(), offline(), slots = null, vault = InMemoryTokenVault())
        kiosk.manager.restore()
        kiosk.signIn("a")
        kiosk.signOut()
        assertTrue(kiosk.log.none { "not bound" in it })
    }

    /** What is stored opens nothing, says no more than whose it was, and is printed nowhere. */
    @Test
    fun whatIsKeptIsNoCredentialToSignInWith() = runTest {
        val disk = owing("a")
        val kept = disk.slots.filterNotNull().single()
        assertEquals("a", jwtAccountId(kept.tokens.accessToken))
        assertTrue(kept.tokens.accessToken.endsWith("."), "no signature")
        val claims = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).decode(kept.tokens.accessToken.split('.')[1]).decodeToString()
        assertFalse("example.com" in claims, claims)
        assertNull(OwedSignOut.from(StoredSession(tokens("a"), SessionKind.Authenticated), virtualTimeClock().now()), "a sign-in is no debt")

        val run = start(disk)
        advanceTimeBy(1.minutes)
        assertEquals(1, run.told.size)
        assertTrue(run.refreshed.isEmpty())
        assertNull(run.manager.currentTokens())
        assertNull(run.manager.accessToken())
        assertIs<SessionState.Unauthenticated>(run.manager.state.value)
        val debt = OwedSignOut.of(tokens("a"), "a", 1, virtualTimeClock().now())
        for (text in run.log + debt.toString() + kept.toString()) assertFalse("refresh-a" in text || "example.com" in text, text)
    }

    /** The app is closed while the server is being asked: the next start is signed out, erases the pair and tells the server. */
    @Test
    fun anAppClosedInTheMiddleOfASignOutStartsSignedOut() = runTest {
        val disk = Disk()
        val marks = Marks()
        val run = start(disk, marks = marks)
        val session = run.generation
        run.scope.launch { run.manager.signingOut(session) { awaitCancellation() } }
        runCurrent()
        run.die()
        assertEquals("refresh-a-1", disk.record?.tokens?.refreshToken)
        assertEquals(1, marks.texts.size, "the mark stays")

        val next = start(disk, marks = marks)
        assertEquals(SessionState.Unauthenticated(null), next.manager.state.value)
        assertNull(disk.record)
        assertTrue(marks.texts.isEmpty())
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1"), next.told)
        assertTrue(disk.kept.isEmpty())
    }

    /** Only who asked is gone, not the app: signed out here as after a restart, and the server is told. */
    @Test
    fun aSignOutWhoseCallerIsCancelledIsCarriedThrough() = runTest {
        for (fault in Marks.Fault.entries) {
            val disk = Disk()
            val marks = Marks()
            val run = start(disk, marks = marks)
            marks.fault = fault
            var farewells = 0
            run.manager.registerFarewellHook { farewells++ }
            val session = run.generation
            val screen = launch { run.manager.signingOut(session) { awaitCancellation() } }
            advanceTimeBy(20.seconds)
            assertEquals("a", run.account, "$fault: the person's requests are still under way")
            screen.cancel()
            advanceTimeBy(1.minutes)
            assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), run.manager.state.value, "$fault")
            assertNull(run.manager.currentTokens(), "$fault")
            assertNull(disk.record, "$fault")
            assertEquals(1, farewells, "$fault")
            assertEquals(listOf("refresh-a-1"), run.told, "$fault")
            assertTrue(disk.kept.isEmpty(), "$fault")
            assertTrue(marks.texts.isEmpty(), "$fault")
            run.signIn("b")
            assertEquals("b", run.account, "$fault")
            run.die()
        }
    }

    /** A block that ends by itself, also by a time limit of its own, has not signed anybody out. */
    @Test
    fun aSignOutThatDidNotGoOnLeavesTheSession() = runTest {
        val ends = listOf<suspend () -> Unit>({ }, { error("no") }, { withTimeout(1.seconds) { awaitCancellation() } })
        for (fault in Marks.Fault.entries) for ((n, end) in ends.withIndex()) {
            val case = "$fault $n"
            val disk = Disk()
            val marks = Marks()
            val run = start(disk, marks = marks)
            marks.fault = fault
            runCatching { run.manager.signingOut(run.generation) { end() } }
            advanceTimeBy(1.minutes)
            assertEquals("a", run.account, case)
            assertEquals(tokens("a"), run.manager.currentTokens(), case)
            assertEquals("refresh-a-1", disk.record?.tokens?.refreshToken, case)
            assertTrue(run.told.isEmpty(), "$case: ${run.told}")
            assertTrue(disk.kept.isEmpty(), case)
            assertTrue(run.manager.settleOwedSignOuts(), case)
            run.die()
            val next = start(disk, marks = marks.apply { this.fault = Marks.Fault.None })
            assertEquals("a", next.account, case)
            advanceTimeBy(1.minutes)
            assertTrue(next.told.isEmpty(), case)
            next.die()
        }
    }

    /** No mark can be written: the pair leaves the device before the first request, and the sign-out has it in memory. */
    @Test
    fun withoutAMarkThePairLeavesTheVaultBeforeTheServerIsAsked() = runTest {
        for (fault in listOf(Marks.Fault.Throws, Marks.Fault.Hangs)) {
            val disk = Disk()
            val marks = Marks()
            val run = start(disk, marks = marks)
            marks.fault = fault
            var seen: String? = null
            run.manager.registerFarewellHook { seen = run.manager.accessToken() }
            var sent: TokenPair? = null
            val session = run.generation
            run.scope.launch {
                run.manager.signingOut(session) {
                    run.manager.farewell()
                    sent = run.manager.currentTokens()
                    awaitCancellation()
                }
            }
            advanceTimeBy(20.seconds)
            assertEquals(tokens("a"), sent, "$fault: the server's sign-out")
            assertEquals(tokens("a").accessToken, seen, "$fault: the farewell hooks")
            assertTrue(disk.steps.indexOf("owe") in 0 until disk.steps.indexOf("erase"), "$fault: ${disk.steps}")
            assertNull(disk.record, "$fault")
            assertTrue(run.told.isEmpty(), "$fault: not beside the sign-out's own request")
            run.die()

            val next = start(disk, marks = marks)
            assertNull(next.account, "$fault")
            advanceTimeBy(1.minutes)
            assertEquals(listOf("refresh-a-1"), next.told, "$fault")
            next.die()
        }
    }

    /** The server heard of it: nothing is owed, here or at the next start. */
    @Test
    fun aSignOutTheServerHeardOwesNothingWithoutAMark() = runTest {
        val disk = Disk()
        val marks = Marks()
        val run = start(disk, marks = marks)
        marks.fault = Marks.Fault.Throws
        val session = run.generation
        run.manager.signingOut(session) { run.manager.logout(session) }
        advanceTimeBy(1.minutes)
        assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), run.manager.state.value)
        assertTrue(run.told.isEmpty())
        assertTrue(disk.kept.isEmpty())
        assertTrue(run.manager.settleOwedSignOuts())
    }

    /** The pair rotates on the way out: the newest one is owed, and stored again when the sign-out is called off. */
    @Test
    fun theNewestPairIsOwedWithoutAMark() = runTest {
        for (calledOff in listOf(false, true)) {
            val disk = Disk()
            val marks = Marks()
            val run = start(disk, marks = marks)
            marks.fault = Marks.Fault.Throws
            run.renewed = tokens("a", 2)
            val session = run.generation
            val answered = CompletableDeferred<Unit>()
            run.scope.launch {
                run.manager.signingOut(session) {
                    run.manager.refresh()
                    answered.await()
                }
            }
            runCurrent()
            assertEquals(listOf("refresh-a-2"), disk.kept, "calledOff=$calledOff")
            assertNull(disk.record, "calledOff=$calledOff")
            if (calledOff) {
                answered.complete(Unit)
                runCurrent()
                assertEquals("refresh-a-2", disk.record?.tokens?.refreshToken)
                assertTrue(disk.kept.isEmpty())
                assertTrue(run.told.isEmpty())
            }
            run.die()
            val next = start(disk)
            advanceTimeBy(1.minutes)
            assertEquals(if (calledOff) "a" else null, next.account)
            assertEquals(if (calledOff) emptyList() else listOf("refresh-a-2"), next.told)
            next.die()
        }
    }

    /** Neither the mark nor the deletion works, and the pair rotates on the way out: the server is told of the newest one. */
    @Test
    fun theNewestPairIsOwedWhenTheVaultKeepsTheOldOneToo() = runTest {
        val disk = Disk()
        val marks = Marks()
        val run = start(disk, marks = marks)
        marks.fault = Marks.Fault.Throws
        disk.eraseFails = true
        run.renewed = tokens("a", 2)
        val session = run.generation
        run.scope.launch {
            run.manager.signingOut(session) {
                run.manager.refresh()
                run.manager.logout(session, revokeLater = true)
            }
        }
        advanceTimeBy(1.minutes)
        assertEquals(SessionState.Unauthenticated(SessionEnd.Logout, Erasure.Failed), run.manager.state.value)
        assertEquals(listOf("refresh-a-2"), run.told)
    }

    /** The vault does not answer the deletion: the sign-out ends, the next person signs in, and keeps their pair when it does answer. */
    @Test
    fun aVaultThatHangsHoldsNobodyUp() = runTest {
        for (fault in Marks.Fault.entries) {
            val disk = Disk()
            val marks = Marks()
            val run = start(disk, marks = marks)
            marks.fault = fault
            val gate = CompletableDeferred<Unit>()
            disk.erasing = gate
            val out = run.scope.launch { run.signOut() }
            advanceTimeBy(1.minutes)
            assertTrue(out.isCompleted, "$fault")
            assertIs<SessionState.Unauthenticated>(run.manager.state.value, "$fault")
            run.signIn("b")
            assertEquals("b", run.account, "$fault")
            gate.complete(Unit)
            runCurrent()
            assertEquals("refresh-b-1", disk.record?.tokens?.refreshToken, "$fault: the late deletion")
            run.die()
        }
    }

    /** Called off while the vault still deletes: the session goes on, and its pair is stored again. */
    @Test
    fun aLateDeletionDoesNotTakeThePairOfASignOutThatWasCalledOff() = runTest {
        val disk = Disk()
        val marks = Marks()
        val run = start(disk, marks = marks)
        marks.fault = Marks.Fault.Throws
        val gate = CompletableDeferred<Unit>()
        disk.erasing = gate
        run.manager.signingOut(run.generation) { }
        assertEquals("a", run.account)
        gate.complete(Unit)
        runCurrent()
        assertEquals("refresh-a-1", disk.record?.tokens?.refreshToken)
        assertTrue(disk.kept.isEmpty())
    }

    /** The former person's deletion lands while the next one's sign-out is under way, and that one is called off. */
    @Test
    fun aLateDeletionDuringTheNextPersonsSignOutDoesNotTakeTheirPair() = runTest {
        val disk = Disk()
        val marks = Marks()
        val run = start(disk, marks = marks)
        val gate = CompletableDeferred<Unit>()
        disk.erasing = gate
        run.signOut()
        run.signIn("b")
        assertEquals("refresh-b-1", disk.record?.tokens?.refreshToken)
        run.manager.signingOut(run.generation) {
            gate.complete(Unit)
            runCurrent()
            assertNull(disk.record, "the late deletion took it")
        }
        assertEquals("b", run.account)
        run.die()
        val next = start(disk, marks = marks)
        assertEquals("b", next.account, "after a restart")
    }

    /** A start finds the pair of somebody who signed out, and the vault does not answer. */
    @Test
    fun aStartDoesNotWaitForAVaultThatHangs() = runTest {
        val disk = Disk()
        val marks = Marks()
        val first = start(disk, marks = marks)
        first.scope.launch { first.manager.signingOut(first.generation) { awaitCancellation() } }
        runCurrent()
        first.die()
        disk.erasing = CompletableDeferred()
        val next = Run(this, disk, marks = marks)
        next.manager.restore()
        assertEquals(SessionState.Unauthenticated(null, Erasure.Pending), next.manager.state.value)
        next.signIn("b")
        assertEquals("b", next.account)
        advanceTimeBy(1.minutes)
        assertEquals(listOf("refresh-a-1"), next.told)
    }
}
