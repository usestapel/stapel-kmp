package stapel.realtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/**
 * When the credential a socket was opened with stops being accepted. The server closes an accepted socket
 * with 4401 at its first heartbeat check after that moment and processes no frame sent after it (there is
 * no in-band refresh and no leeway), so the client renews the socket before it: a fresh credential from
 * the session's single-flight refresh and a reconnect that resumes from the cursor ([RealtimeConfig.renewBeforeExpiry]).
 *
 * [Jwt] (the default) reads the bearer's `exp` claim; [None] turns renewal off, leaving the reactive
 * 4401 path alone.
 */
public fun interface CredentialExpiry {
    /** The moment [credential] expires, or null when it is unknown (no renewal is scheduled). */
    public fun expiresAt(credential: String): Instant?

    /** The two stock answers. */
    public companion object {
        /**
         * The `exp` claim of a JWT bearer, read WITHOUT verifying the signature (the client only schedules
         * with it; the server is the judge). Null for anything that is not a three-part JWT with a numeric `exp`.
         */
        public val Jwt: CredentialExpiry = CredentialExpiry(::jwtExpiry)

        /** Never known: sockets are renewed only after the server closed them with 4401. */
        public val None: CredentialExpiry = CredentialExpiry { null }
    }
}

private val claimsJson = Json { ignoreUnknownKeys = true }

private fun jwtExpiry(token: String): Instant? {
    val parts = token.split('.')
    if (parts.size != 3) return null
    val claims = try {
        val text = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(parts[1]).decodeToString()
        claimsJson.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: return null
    val seconds = (claims["exp"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return null
    return Instant.fromEpochSeconds(seconds)
}
