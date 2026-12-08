package stapel.result

import stapel.result.text.ClientErrorCatalog
import stapel.result.text.ErrorTextResolver
import stapel.result.text.LocaleTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The one choke point every error surface reads ([ErrorTextResolver] over [ClientErrorCatalog]): the
 * "check your connection" sentence is said exactly when no response was received, and a session that is
 * gone (`Unauthenticated`, with or without the server's envelope) reads as "sign in again" in every locale.
 */
class ConnectionWordingTest {
    private val resolver = ErrorTextResolver(emptyList())
    private val locales = ClientErrorCatalog.locales.map(::LocaleTag)

    private fun envelope(status: Int, code: String = "error.$status.test") = ErrorEnvelope(ErrorCode(code), status)

    private val failures: List<TransportFailure> = listOf(
        TransportFailure.Offline(),
        TransportFailure.Timeout(TimeoutPhase.Socket),
        TransportFailure.ConnectionFailed(),
        TransportFailure.TlsRejected(pinMismatch = false),
        TransportFailure.Unauthenticated(null),
        TransportFailure.Unauthenticated(envelope(401, "error.401.token_not_valid")),
        TransportFailure.Unauthenticated(ErrorEnvelope.synthesized(401)),
        TransportFailure.VerificationRequired(VerificationChallenge("c1"), envelope(403)),
        TransportFailure.RateLimited(5.seconds, envelope(429)),
        TransportFailure.Unavailable(envelope(503)),
        TransportFailure.ServerFault(envelope(500)),
        TransportFailure.HttpStatus(ErrorEnvelope.synthesized(418)),
        TransportFailure.ContractViolation("op", "bad body", 200),
        TransportFailure.Unexpected("bug"),
    )

    @Test
    fun theConnectionSentenceMeansNoResponseAndNothingElse() {
        for (locale in locales) {
            val connection = resolver.message(TransportFailure.ConnectionFailed(), locale)
            for (failure in failures) {
                val said = resolver.message(failure, locale) == connection
                assertEquals(failure is TransportFailure.NoResponse, said, "$locale: $failure reads \"${resolver.message(failure, locale)}\"")
            }
        }
    }

    @Test
    fun aSessionThatIsGoneAsksToSignInAgainAndRemediatesSo() {
        for (locale in locales) {
            val signIn = ClientErrorCatalog.template(CoreErrorCodes.http(401), locale)!!
            for (failure in failures.filterIsInstance<TransportFailure.Unauthenticated>()) {
                assertEquals(Remediation.Reauthenticate, failure.remediation)
                // A backend code nobody translated falls to the 401 floor; the server's own text wins only in its language.
                val text = resolver.message(failure, locale)
                assertTrue(text == signIn || text == failure.envelope?.serverText, "$locale: $failure reads \"$text\"")
            }
        }
    }

    @Test
    fun anAnsweredServerFailureReadsAsTheServerAndNotTheConnection() {
        val answered = listOf(
            TransportFailure.RateLimited(7.seconds, envelope(429)),
            TransportFailure.Unavailable(envelope(503)),
            TransportFailure.Unavailable(envelope(502)),
            TransportFailure.ServerFault(envelope(500)),
        )
        for (locale in locales) {
            for (failure in answered) {
                val own = ClientErrorCatalog.template(CoreErrorCodes.http(failure.status), locale)!!
                assertEquals(own, resolver.message(failure, locale), "$locale: $failure reads as its status")
            }
        }
    }
}
