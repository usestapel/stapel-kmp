package stapel.result

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** `remediation == Retry` implies `isTransient`: a host may classify by either without looping. */
class RetryMeansTransientTest {
    private fun envelope(status: Int) = ErrorEnvelope.synthesized(status)

    private fun cases(): List<TransportFailure> = listOf(
        TransportFailure.Offline(),
        TransportFailure.Timeout(TimeoutPhase.Request),
        TransportFailure.ConnectionFailed(),
        TransportFailure.TlsRejected(pinMismatch = false),
        TransportFailure.TlsRejected(pinMismatch = true),
        TransportFailure.Unauthenticated(),
        TransportFailure.Unauthenticated(envelope(401)),
        TransportFailure.VerificationRequired(VerificationChallenge("c"), envelope(403)),
        TransportFailure.RateLimited(1.seconds, envelope(429)),
        TransportFailure.Unavailable(envelope(503)),
        TransportFailure.ServerFault(envelope(500)),
        TransportFailure.ContractViolation("op", "bad"),
        TransportFailure.Unexpected("bug"),
    ) + (300..499).map { TransportFailure.HttpStatus(envelope(it)) }

    /** Fails to compile when a case is added: it belongs in [cases]. */
    private fun name(failure: TransportFailure): String = when (failure) {
        is TransportFailure.Offline -> "Offline"
        is TransportFailure.Timeout -> "Timeout"
        is TransportFailure.ConnectionFailed -> "ConnectionFailed"
        is TransportFailure.TlsRejected -> "TlsRejected"
        is TransportFailure.Unauthenticated -> "Unauthenticated"
        is TransportFailure.VerificationRequired -> "VerificationRequired"
        is TransportFailure.RateLimited -> "RateLimited"
        is TransportFailure.Unavailable -> "Unavailable"
        is TransportFailure.ServerFault -> "ServerFault"
        is TransportFailure.HttpStatus -> "HttpStatus"
        is TransportFailure.ContractViolation -> "ContractViolation"
        is TransportFailure.Unexpected -> "Unexpected"
    }

    private fun check(error: StapelError, what: String) {
        if (error.remediation == Remediation.Retry) assertTrue(error.isTransient, "$what asks to retry and is not transient")
    }

    @Test
    fun everyTransportCase() {
        assertEquals(12, cases().map(::name).toSet().size)
        cases().forEach { check(it, "${name(it)} ${it.status}") }
    }

    /** An error type that answers with its cause's members, as a library's own error does. */
    private class Wrapped(cause: StapelError) : StapelError by cause

    @Test
    fun aStoredSnapshotOfAnUnexpectedFailureThatAskedToRetryIsNotRetried() {
        val stored = ErrorSnapshot(CoreErrorCodes.Unknown.value, status = null, params = emptyMap(), remediation = Remediation.Retry, transient = false)
        assertFalse(stored.toError().isTransient)
    }

    @Test
    fun aStoredSnapshotAndAWrappingErrorOfEveryCase() {
        for (case in cases()) {
            check(case.snapshot().toError(), "snapshot of ${name(case)} ${case.status}")
            check(Wrapped(case), "wrapper of ${name(case)} ${case.status}")
        }
        assertTrue(TransportFailure.Offline().snapshot().toError().isTransient)
        assertFalse(TransportFailure.Unexpected("bug").snapshot().toError().isTransient)
        assertFalse(ServerRefusal(envelope(403)).isTransient, "a refusal stays permanent")
    }
}
