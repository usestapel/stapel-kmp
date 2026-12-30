package stapel.session

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import stapel.network.FailureCause
import stapel.network.HttpTransport
import stapel.network.NetworkDependencies
import stapel.network.RefreshVerdict
import stapel.network.StapelTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.result.DomainError
import stapel.result.ErrorEnvelope
import stapel.result.Remediation
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.runtime.Connectivity
import stapel.runtime.NetworkStatus
import stapel.session.vault.StoredSession
import stapel.testing.SequentialIdGenerator
import stapel.testing.testEnvironment
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.ErrorDecoder
import stapel.wire.OperationCall
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * A session whose refresh goes through the real pipeline, which tells [connectivity] what it met. Each of [losses] is the time
 * after which the next exchange, on a new connection, turns out to be lost; later ones are answered at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class RefreshOverTheNetwork(private val scope: TestScope, val connectivity: Connectivity, losses: List<Duration>) {
    private val start = Instant.fromEpochSeconds(1_800_000_000)
    private val toCome = ArrayDeque(losses)

    /** How far the wall clock is ahead of the timers: they stand still while the app is frozen. */
    var frozen = Duration.ZERO
    private val clock = object : Clock {
        override fun now(): Instant = start + scope.currentTime.milliseconds + frozen
    }

    /** When each request left. */
    val sentAt = mutableListOf<Duration>()

    /** Every status there was. */
    val statuses = mutableListOf<NetworkStatus>()
    private val wire = object : HttpTransport {
        override suspend fun send(request: WireRequest): WireOutcome {
            sentAt += scope.currentTime.milliseconds
            val lost = toCome.removeFirstOrNull() ?: return WireOutcome.Response(200, emptyList(), ByteArray(0))
            delay(lost)
            return WireOutcome.Failure(TransportFailure.ConnectionFailed("IOException"), true, FailureCause("IOException", "unexpected end of stream", false))
        }

        override fun close() = Unit
    }
    private val api = StapelTransport(
        NetworkDependencies(testEnvironment(), clock, SequentialIdGenerator(), connectivity = connectivity),
        transport = wire,
    )
    private val vault = RecordingVault(StoredSession(pair("A", start + 1.minutes), SessionKind.Authenticated))
    private val session = SessionManager(
        SessionDependencies(vault, scope.backgroundScope, clock, connectivity),
        TokenRefresher {
            when (api.execute(REFRESH, OperationCall())) {
                is StapelResult.Ok -> RefreshOutcome.Rotated(pair("B", clock.now() + 15.minutes))
                is StapelResult.Err -> RefreshOutcome.Transient("no answer")
            }
        },
        Bearer,
    )

    suspend fun refresh(): RefreshVerdict {
        scope.backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { connectivity.status.collect { statuses += it } }
        session.restore()
        return session.refresh(null)
    }
}

private class RefreshError(override val failure: TransportFailure) : TransportCarrier

private val REFRESH = OperationSpec<Unit, Unit, StapelError>(
    id = "refresh", module = "auth", method = "POST", path = "/auth/api/v1/token/refresh/", kind = OperationKind.Mutation, auth = AuthRequirement.None,
    bodyEncoding = BodyEncoding.None, body = null, responseKind = ResponseKind.Empty, success = mapOf(200 to null),
    errors = object : ErrorDecoder<StapelError> {
        override fun domain(envelope: ErrorEnvelope): StapelError = object : DomainError {
            override val envelope = envelope
            override val remediation get() = Remediation.Retry
        }

        override fun transport(failure: TransportFailure): StapelError = RefreshError(failure)
    },
)

/** The first loss of a refresh says nothing about the network, or the repetition would wait for a guess of its own making. */
internal suspend fun TestScope.aLostRefreshIsRepeatedAtOnce(connectivity: () -> Connectivity) {
    for (noticed in listOf(1.seconds, 4.seconds)) {
        val net = RefreshOverTheNetwork(this, connectivity(), listOf(noticed))
        assertIs<RefreshVerdict.Refreshed>(net.refresh(), "noticed after $noticed")
        assertEquals(listOf(noticed), net.sentAt.zipWithNext { a, b -> b - a }, "the pause before the repetition")
        assertEquals(false, NetworkStatus.Offline in net.statuses, "${net.statuses}")
    }
}

/** With no repetition to come, or that one lost too, the device is offline as after any other call. */
internal suspend fun TestScope.aRefreshLostForGoodIsReported(connectivity: () -> Connectivity) {
    for (losses in listOf(listOf(1.seconds, 1.seconds), listOf(9.seconds))) {
        val net = RefreshOverTheNetwork(this, connectivity(), losses)
        assertEquals(RefreshVerdict.Unavailable, net.refresh())
        assertEquals(losses.size, net.sentAt.size)
        assertEquals(NetworkStatus.Offline, net.connectivity.status.value, "$losses")
    }
}
