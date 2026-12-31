package stapel.push

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.SessionMode
import stapel.push.testing.FakeDeviceRegistry
import stapel.push.testing.FakePushProvider
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ServerRefusal
import stapel.result.StapelResult
import stapel.runtime.AppPhase
import stapel.runtime.NetworkStatus
import stapel.session.InstallationIdentity
import stapel.session.OWED_SIGN_OUT_SLOTS
import stapel.session.OwedSignOutVaults
import stapel.session.RefreshOutcome
import stapel.session.RevokeOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeAppLifecycle
import stapel.testing.FakeConnectivity
import stapel.testing.TestClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A former person's token that could not be deleted at the sign-out. A process is an [App] over the same [Phone]. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwedTokenDeletionTest {
    private class Phone(record: PushRecord = PushRecord(enabled = true), platform: DevicePlatform = DevicePlatform.Android) {
        val store = InMemoryPushStore(record)
        val vault = InMemoryTokenVault()
        val slots = List(OWED_SIGN_OUT_SLOTS) { InMemoryTokenVault() }
        val vendor = FakePushProvider(platform = platform).also { it.osPermission = PushPermission.Granted }
        val journal = vendor.log
        var app: App? = null
        val registry = FakeDeviceRegistry(account = { app?.account }, journal = journal)

        /** What the stored record said when the provider was asked to delete. */
        val owedWhenAsked = mutableListOf<Boolean>()
        var deletionFails = false
        var deletionHangs = false

        /** The platform deletes after so long, whether or not anybody still waits. */
        var deletionTakes: Duration? = null

        /** The platform makes a new token by itself after such a deletion, and says so. */
        var announces = false
        lateinit var device: CoroutineScope
        var unregisterHangs = false

        val server: PushDeviceRegistry = object : PushDeviceRegistry by registry {
            override suspend fun unregister(installationId: String): StapelResult<Unit, RegistryError> {
                if (unregisterHangs) awaitCancellation()
                return registry.unregister(installationId)
            }
        }

        val provider: PushProvider = object : PushProvider by vendor {
            override suspend fun deleteToken(): StapelResult<Unit, PushError> {
                owedWhenAsked += store.record.tokenDeletionOwed
                if (deletionHangs) awaitCancellation()
                deletionTakes?.let { time ->
                    val landed = CompletableDeferred<StapelResult<Unit, PushError>>()
                    device.launch {
                        delay(time)
                        landed.complete(vendor.deleteToken())
                        if (announces) vendor.rotate()
                    }
                    return landed.await()
                }
                if (!deletionFails) return vendor.deleteToken()
                journal += "delete refused"
                return StapelResult.Err(PushError.Transient("no network"))
            }
        }

        fun connected(yes: Boolean) {
            deletionFails = !yes
            registry.failure = if (yes) null else registry.transportFailure()
        }

        /** Whether what the server sends to [account] is shown here. */
        fun shows(account: String): Boolean =
            vendor.currentToken != null && registry.rows.any { it.account == account && it.fingerprint == vendor.currentToken?.fingerprint }
    }

    private class App(val test: TestScope, val phone: Phone, network: NetworkStatus = NetworkStatus.Online()) {
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
        val connectivity = FakeConnectivity(network)
        val lifecycle = FakeAppLifecycle(AppPhase.Foreground)
        var revoke: suspend () -> RevokeOutcome = { if (phone.registry.failure == null) RevokeOutcome.Revoked else RevokeOutcome.NoAnswer() }
        val sessions = SessionManager(
            SessionDependencies(
                phone.vault, scope, TestClock(), connectivity, owedSignOuts = OwedSignOutVaults { phone.slots[it] },
            ),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome = RefreshOutcome.Transient("offline")

                override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
                    phone.journal += "revoke:${ended?.refreshToken}"
                    return this@App.revoke()
                }
            },
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        lateinit var controller: PushController
        val account: String? get() = (sessions.state.value as? SessionState.Authenticated)?.accountId

        suspend fun start(): App {
            phone.app = this
            phone.device = test.backgroundScope
            sessions.restore()
            controller = PushController(
                PushDependencies(
                    provider = phone.provider,
                    registry = phone.server,
                    sessions = sessions,
                    identity = object : InstallationIdentity {
                        override suspend fun deviceId() = "install-1"
                    },
                    store = phone.store,
                    scope = scope,
                    lifecycle = lifecycle,
                    clock = TestClock(),
                    connectivity = connectivity,
                ),
            )
            test.runCurrent()
            return this
        }

        suspend fun signIn(name: String) {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("{\"user_id\":\"$name\"}".encodeToByteArray())
            sessions.adopt(TokenPair("h.$payload.s", "refresh-$name"), SessionKind.Authenticated)
            test.runCurrent()
        }

        suspend fun signOut() {
            sessions.logout((sessions.state.value as SessionState.Authenticated).generation, revokeLater = true)
            test.runCurrent()
        }

        fun die() {
            scope.cancel()
            test.runCurrent()
        }
    }

    /** alice has push, signs out without a network, and the app is closed. */
    private suspend fun TestScope.signedOutOffline(phone: Phone = Phone()): Phone {
        val app = App(this, phone).start()
        app.signIn("alice")
        assertTrue(phone.shows("alice"))
        phone.connected(false)
        app.connectivity.set(NetworkStatus.Offline)
        app.signOut()
        app.die()
        assertTrue(phone.shows("alice"), "the phone still gets alice's pushes")
        assertTrue(phone.store.record.tokenDeletionOwed)
        phone.journal.clear()
        return phone
    }

    @Test
    fun signedOutOfflineAndClosedThenAnotherPersonSignsIn() = runTest {
        val phone = signedOutOffline()
        val old = phone.vendor.currentToken
        val app = App(this, phone, NetworkStatus.Offline).start()
        assertTrue(phone.shows("alice"), "still offline")
        phone.connected(true)
        app.connectivity.set(NetworkStatus.Unknown)
        phone.journal.clear()
        app.signIn("bob")
        advanceTimeBy(5.seconds)
        assertFalse(phone.shows("alice"))
        assertTrue(phone.shows("bob"))
        assertNotEquals(old, phone.vendor.currentToken)
        val (told, deleted, registered) = listOf("revoke:refresh-alice", "delete", "register:").map { what -> phone.journal.indexOfFirst { it.startsWith(what) } }
        assertTrue(told in 0 until registered && deleted in 0 until registered, "${phone.journal}")
        assertFalse(phone.store.record.tokenDeletionOwed)
        // It is bob's now, whatever comes back.
        phone.journal.clear()
        app.connectivity.set(NetworkStatus.Online())
        advanceTimeBy(10.minutes)
        assertTrue(phone.journal.none { it.startsWith("delete") }, "${phone.journal}")
        assertTrue(phone.shows("bob"))
    }

    @Test
    fun nobodySignsInAndTheNetworkComesBack() = runTest {
        val phone = signedOutOffline()
        val app = App(this, phone, NetworkStatus.Offline).start()
        advanceTimeBy(60.minutes)
        assertTrue(phone.shows("alice"))
        phone.connected(true)
        phone.journal.clear()
        app.connectivity.set(NetworkStatus.Online())
        runCurrent()
        assertNull(phone.vendor.currentToken)
        assertFalse(phone.shows("alice"))
        assertFalse(phone.store.record.tokenDeletionOwed)
        assertTrue(phone.journal.none { it.startsWith("register") || it == "token" }, "${phone.journal}")
        // Paid once.
        app.connectivity.set(NetworkStatus.Offline)
        app.connectivity.set(NetworkStatus.Online(metered = true))
        advanceTimeBy(60.minutes)
        assertEquals(1, phone.journal.count { it.startsWith("delete") })
    }

    /** With a network at the start, when the app is back in front, and by the retries of the process that signed out. */
    @Test
    fun aStartTheAppsReturnAndTheRetriesPayToo() = runTest {
        val started = signedOutOffline().also { it.connected(true) }
        App(this, started).start()
        assertNull(started.vendor.currentToken)

        val returned = signedOutOffline()
        val app = App(this, returned, NetworkStatus.Offline).start()
        advanceTimeBy(60.minutes)
        returned.connected(true)
        app.lifecycle.set(AppPhase.Background)
        runCurrent()
        assertTrue(returned.shows("alice"))
        app.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        assertNull(returned.vendor.currentToken)

        val phone = Phone()
        val same = App(this, phone).start()
        same.signIn("alice")
        phone.connected(false)
        same.signOut()
        phone.connected(true)
        advanceTimeBy(11.seconds)
        assertNull(phone.vendor.currentToken)
        assertFalse(phone.store.record.tokenDeletionOwed)
    }

    /** The app is closed while the provider is being asked: only what was stored before that is left. */
    @Test
    fun theDebtIsStoredBeforeTheProviderIsAsked() = runTest {
        val phone = Phone()
        val app = App(this, phone).start()
        app.signIn("alice")
        phone.owedWhenAsked.clear()
        phone.deletionHangs = true
        app.scope.launch { app.signOut() }
        runCurrent()
        assertEquals(listOf(true), phone.owedWhenAsked)
        app.die()
        assertTrue(phone.store.record.tokenDeletionOwed)
        // Confirmed: nothing is owed.
        phone.deletionHangs = false
        phone.vault.clear()
        val next = App(this, phone).start()
        assertNull(phone.vendor.currentToken)
        next.signIn("alice")
        next.signOut()
        assertFalse(phone.store.record.tokenDeletionOwed)
    }

    /** The sign-out was cut off before it ended anything, or another one was registered over it: the token is the present person's. */
    @Test
    fun theTokenOfThePresentPersonIsNeverDeleted() = runTest {
        val phone = Phone()
        val first = App(this, phone).start()
        first.signIn("alice")
        first.die()
        val token = phone.vendor.currentToken
        phone.store.save(phone.store.record.copy(tokenDeletionOwed = true))
        phone.journal.clear()
        val app = App(this, phone).start()
        assertEquals("alice", app.account)
        app.connectivity.set(NetworkStatus.Offline)
        app.connectivity.set(NetworkStatus.Online(metered = true))
        advanceTimeBy(60.minutes)
        assertTrue(phone.journal.none { it.startsWith("delete") }, "${phone.journal}")
        assertEquals(token, phone.vendor.currentToken)
        assertTrue(phone.shows("alice"))
        assertFalse(phone.store.record.tokenDeletionOwed)
        app.die()

        // The provider refuses, the registry answers: it takes the token from alice, and bob keeps it.
        val refusing = signedOutOffline()
        refusing.registry.failure = null
        val next = App(this, refusing).start()
        next.signIn("bob")
        assertTrue(refusing.shows("bob"))
        assertFalse(refusing.shows("alice"))
        assertFalse(refusing.store.record.tokenDeletionOwed)
        refusing.connected(true)
        next.connectivity.set(NetworkStatus.Offline)
        next.connectivity.set(NetworkStatus.Online(metered = true))
        advanceTimeBy(60.minutes)
        assertTrue(refusing.shows("bob"))
    }

    @Test
    fun aNextPersonWhoTurnedPushOffGetsNoneOfTheFormerOnes() = runTest {
        val phone = signedOutOffline(Phone(PushRecord(enabled = true, optedOut = setOf("bob"))))
        val app = App(this, phone, NetworkStatus.Offline).start()
        phone.connected(true)
        phone.journal.clear()
        app.signIn("bob")
        advanceTimeBy(5.seconds)
        assertNull(phone.vendor.currentToken)
        assertTrue(phone.journal.none { it.startsWith("register") }, "${phone.journal}")
    }

    @Test
    fun noSignInWaitsForWhatIsOwed() = runTest {
        val phone = signedOutOffline().also {
            it.connected(true)
            it.deletionHangs = true
        }
        val app = App(this, phone)
        app.revoke = { awaitCancellation() }
        app.start()
        val began = currentTime
        app.signIn("bob")
        assertEquals("bob", app.account)
        assertEquals(began, currentTime)
        // The rest of the start's deletion, the server's word, the deletion again: each has a bound.
        advanceTimeBy(11.seconds)
        assertTrue(phone.shows("bob"), "${phone.journal}")
    }

    @Test
    fun aConflictWithADeletionOwedIsRetriedOnceAndThenSaid() = runTest {
        val phone = signedOutOffline()
        val app = App(this, phone, NetworkStatus.Offline).start()
        phone.connected(true)
        val held: StapelResult.Err<RegistryError> = StapelResult.Err(RegistryError.HeldByAnotherAccount(ServerRefusal(ErrorEnvelope(ErrorCode("error.409.conflict"), 409))))
        repeat(2) { phone.registry.nextRegisterFailures += held }
        phone.journal.clear()
        app.signIn("bob")
        advanceTimeBy(5.seconds)
        val tokens = phone.journal.filter { it.startsWith("register:") }
        assertEquals(2, tokens.size, "${phone.journal}")
        assertEquals(2, tokens.distinct().size, "${phone.journal}")
        assertEquals(Registration.Failed, app.controller.state.value.registration)
    }

    /** Another tab has somebody signed in who is about to be registered: that tab pays. */
    @Test
    fun aTabWithNobodyLeavesTheTokenOfAnotherTabsPerson() = runTest {
        val phone = Phone(PushRecord(enabled = true, sessionAccount = "bob", tokenDeletionOwed = true), DevicePlatform.Web)
        App(this, phone).start()
        advanceTimeBy(1.minutes)
        assertTrue(phone.journal.none { it.startsWith("delete") }, "${phone.journal}")
        assertTrue(phone.store.record.tokenDeletionOwed)
    }

    /** The app is closed while the server is still being asked to unregister: the provider was never asked. */
    @Test
    fun aSignOutKilledWhileTheServerIsAskedIsOwed() = runTest {
        val phone = Phone()
        val app = App(this, phone).start()
        app.signIn("alice")
        phone.owedWhenAsked.clear()
        phone.unregisterHangs = true
        app.scope.launch { app.signOut() }
        runCurrent()
        assertTrue(phone.owedWhenAsked.isEmpty())
        assertTrue(phone.store.record.tokenDeletionOwed)
        app.die()
        assertTrue(phone.shows("alice"))
        // The next start is signed out.
        phone.unregisterHangs = false
        phone.vault.clear()
        App(this, phone).start()
        assertNull(phone.vendor.currentToken)
        assertFalse(phone.store.record.tokenDeletionOwed)
        assertNull(phone.store.record.registeredAccount)
    }

    /** No debt was noted, and the registration of somebody who is not signed in is still in the record. */
    @Test
    fun aRegistrationOfSomebodyWhoIsNotSignedInIsOwed() = runTest {
        val left = PushRecord(enabled = true, registeredFingerprint = "old", registeredAccount = "alice", sessionAccount = "alice")
        val phone = Phone(left)
        phone.vendor.token()
        App(this, phone).start()
        assertNull(phone.vendor.currentToken, "nobody is signed in")
        assertNull(phone.store.record.registeredAccount)

        // Another tab may have alice signed in.
        val tab = Phone(left, DevicePlatform.Web)
        tab.vendor.token()
        App(this, tab).start()
        assertTrue(tab.journal.none { it.startsWith("delete") }, "${tab.journal}")
        assertEquals("alice", tab.store.record.registeredAccount)

        // Bob is signed in and has push off.
        val off = Phone(PushRecord(enabled = true, optedOut = setOf("bob")))
        App(this, off).start().run {
            signIn("bob")
            die()
        }
        off.store.save(off.store.record.copy(registeredFingerprint = "old", registeredAccount = "alice"))
        off.vendor.token()
        val app = App(this, off).start()
        assertEquals("bob", app.account)
        assertNull(off.vendor.currentToken, "bob has push off")
        assertNull(off.store.record.registeredAccount)
    }

    /** Also for a person who has push off: no report of theirs says whose the token is. */
    @Test
    fun aSignOutThatIsCalledOffOwesNothing() = runTest {
        for (off in listOf(false, true)) {
            val phone = Phone(PushRecord(enabled = true, optedOut = if (off) setOf("alice") else emptySet()))
            val app = App(this, phone).start()
            app.signIn("alice")
            phone.vendor.token()
            val token = phone.vendor.currentToken
            phone.connected(false)
            app.sessions.farewell()
            runCurrent()
            assertTrue(phone.store.record.tokenDeletionOwed, "off=$off")
            phone.connected(true)
            phone.journal.clear()
            app.controller.resume()
            advanceTimeBy(60.minutes)
            assertFalse(phone.store.record.tokenDeletionOwed, "off=$off")
            assertEquals(token, phone.vendor.currentToken, "off=$off")
            assertEquals(!off, phone.shows("alice"), "off=$off")
            assertTrue(phone.journal.none { it.startsWith("delete") }, "off=$off: ${phone.journal}")
            app.die()
        }
    }

    /**
     * A 409 for every token: each is deleted, and the deletion that lands late, or the token the platform makes after it, does not
     * begin all over again.
     */
    @Test
    fun aServerThatRefusesEveryTokenDoesNotHaveThemDeletedForEver() = runTest {
        for ((takes, announced) in listOf(5.seconds to false, 20.seconds to false, 1.seconds to true)) {
            val case = "takes=$takes announced=$announced"
            val phone = Phone()
            val app = App(this, phone).start()
            phone.deletionTakes = takes
            phone.announces = announced
            phone.registry.failure = StapelResult.Err(RegistryError.HeldByAnotherAccount(ServerRefusal(ErrorEnvelope(ErrorCode("error.409.conflict"), 409))))
            app.signIn("bob")
            advanceTimeBy(60.minutes)
            val asked = phone.owedWhenAsked.size
            // The report, one more at once, and the three steps of the backoff.
            assertTrue(asked in 2..5, "$case: $asked deletions")
            assertEquals(Registration.Failed, app.controller.state.value.registration, case)
            advanceTimeBy(60.minutes)
            assertEquals(asked, phone.owedWhenAsked.size, "$case: it goes on")

            // The next occasion is a new report.
            phone.registry.failure = null
            app.lifecycle.set(AppPhase.Background)
            runCurrent()
            app.lifecycle.set(AppPhase.Foreground)
            advanceTimeBy(1.minutes)
            assertTrue(phone.shows("bob"), "$case: ${phone.journal}")
            assertEquals(asked, phone.owedWhenAsked.size, case)
            app.die()
        }
    }

    /** The platform goes on deleting after the controller stopped waiting, and takes the token the next person was registered with. */
    @Test
    fun aDeletionThatLandsLateIsFollowedByOneNewToken() = runTest {
        val phone = Phone()
        val app = App(this, phone).start()
        app.signIn("alice")
        val old = phone.vendor.currentToken
        phone.deletionTakes = 20.seconds
        app.signOut()
        assertTrue(currentTime < 10_000, "the sign-out waited for the deletion")
        phone.journal.clear()
        app.signIn("bob")
        advanceTimeBy(5.seconds)
        assertTrue(phone.shows("bob"), "${phone.journal}")
        assertEquals(old, phone.vendor.currentToken, "the deletion is still out")
        advanceTimeBy(15.seconds)
        assertTrue(phone.shows("bob"), "the late deletion took bob's token: ${phone.journal}")
        assertNotEquals(old, phone.vendor.currentToken)
        assertFalse(phone.shows("alice"))
        assertEquals(1, phone.owedWhenAsked.size, "asked once")
        advanceTimeBy(60.minutes)
        assertEquals(2, phone.journal.count { it.startsWith("register:") }, "${phone.journal}")
        assertTrue(phone.shows("bob"))
        assertFalse(phone.store.record.tokenDeletionOwed)
    }

    /** Bob wants push and the OS does not allow it: no registration of his takes the token over. */
    @Test
    fun aNextPersonTheSystemDeniesPushStillGetsNoneOfTheFormerOnes() = runTest {
        val phone = signedOutOffline()
        phone.vendor.osPermission = PushPermission.Denied
        phone.registry.failure = null
        val app = App(this, phone).start()
        app.signIn("bob")
        assertTrue(phone.store.record.tokenDeletionOwed)
        phone.connected(true)
        advanceTimeBy(60.minutes)
        assertNull(phone.vendor.currentToken)
        assertFalse(phone.store.record.tokenDeletionOwed)
    }
}
