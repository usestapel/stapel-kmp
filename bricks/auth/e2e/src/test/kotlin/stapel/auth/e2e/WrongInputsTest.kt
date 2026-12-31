package stapel.auth.e2e

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import stapel.auth.api.model.AnonymousAuth
import stapel.auth.api.model.EmailAuthRequest
import stapel.auth.api.model.EmailAuthVerify
import stapel.auth.api.model.PasswordLogin
import stapel.auth.api.model.PasswordOtpMethod
import stapel.auth.api.model.PasswordOtpRequest
import stapel.auth.api.model.PasswordOtpVerify
import stapel.auth.api.model.TOTPChallengeResponse
import stapel.auth.api.model.TOTPChallengeVerify
import stapel.auth.api.model.TOTPSetupConfirm
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.session.SessionKind
import stapel.session.TokenPair
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** How many wrong inputs a guest (a live session) has before the server locks: each is one request. */
class WrongInputsTest {
    private fun <T> StapelResult<T, StapelError>.value(): T = when (this) {
        is StapelResult.Ok -> value
        is StapelResult.Err -> error("refused: ${error.code.value}")
    }

    private suspend fun guest(d: Device) {
        val pair = d.api.anonymous(AnonymousAuth(d.deviceId)).value().tokens
        d.sessions.adopt(TokenPair(pair.access, pair.refresh), SessionKind.Anonymous)
    }

    /** Repeats a wrong input until the server says "locked" and compares the inputs with the requests they cost. */
    private suspend fun untilLocked(kind: String, d: Device, operationId: String, input: suspend () -> StapelResult<*, StapelError>) {
        val before = d.log.count(operationId)
        val codes = mutableListOf<String>()
        while (codes.size < 12) {
            codes += assertIs<StapelResult.Err<StapelError>>(input()).error.code.value
            if (codes.last().startsWith("error.423.") || codes.last().startsWith("error.422.")) break
        }
        val requests = d.log.count(operationId) - before
        println("MEASURED $kind inputs=${codes.size} requests=$requests codes=$codes")
        assertEquals(codes.size, requests, "$kind: one request per input")
    }

    private fun totp(secret: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val bits = secret.trimEnd('=').uppercase().toList().joinToString("") { alphabet.indexOf(it).toString(2).padStart(5, '0') }
        val key = bits.chunked(8).filter { it.length == 8 }.map { it.toInt(2).toByte() }.toByteArray()
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
        val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(System.currentTimeMillis() / 30_000).array())
        val offset = hash.last().toInt() and 0xf
        return ((ByteBuffer.wrap(hash, offset, 4).int and Int.MAX_VALUE) % 1_000_000).toString().padStart(6, '0')
    }

    /** An account with a password; its e-mail address. */
    private suspend fun member(d: Device, password: String): String {
        val email = Stand.email()
        signInByEmail(d, email)
        Thread.sleep(2_500) // the stand's resend cooldown also covers this code
        d.api.passwordChangeOtpRequest(PasswordOtpRequest(PasswordOtpMethod.Email)).value()
        d.api.passwordChangeOtpVerify(PasswordOtpVerify(PasswordOtpMethod.Email, Stand.MOCK_CODE, password)).value()
        return email
    }

    @Test
    fun `a wrong password costs one attempt`(): Unit = runBlocking {
        val email = Device("wrong-password-setup").use { member(it, "right-password-1") }
        Device("wrong-password").use { d ->
            guest(d)
            untilLocked("password", d, "auth_api_v1_password_login_create") { d.api.passwordLogin(PasswordLogin(email, "wrong-password-1")) }
        }
    }

    @Test
    fun `a wrong e-mail code costs one attempt`(): Unit = runBlocking {
        Device("wrong-code").use { d ->
            guest(d)
            val email = Stand.email()
            d.api.emailRequest(EmailAuthRequest(email = email)).value()
            untilLocked("email-code", d, "auth_api_v1_email_verify_create") { d.api.emailVerify(EmailAuthVerify(email = email, code = "9999")) }
        }
    }

    @Test
    fun `a wrong authenticator code costs one attempt`(): Unit = runBlocking {
        val email = Device("wrong-totp-setup").use { member(it, "right-password-1") }
        // The password change ended the session it was made in.
        Thread.sleep(2_500)
        Device("wrong-totp-enrol").use { d ->
            signInByEmail(d, email)
            withTimeout(30.seconds) {
                val secret = d.api.totpSetup().value().secret
                d.api.totpSetupConfirm(TOTPSetupConfirm(totp(secret))).value()
            }
        }
        Device("wrong-totp").use { d ->
            guest(d)
            val challenge = assertIs<TOTPChallengeResponse>(d.api.passwordLogin(PasswordLogin(email, "right-password-1")).value()).challengeToken
            untilLocked("totp", d, "auth_api_v1_totp_challenge_verify_create") { d.api.totpChallengeVerify(TOTPChallengeVerify(challenge, code = "000000")) }
        }
    }
}
