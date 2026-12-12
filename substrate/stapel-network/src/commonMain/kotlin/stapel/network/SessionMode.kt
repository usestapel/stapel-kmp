package stapel.network

import stapel.config.ClientPlatform

/**
 * How the session's credential travels between the client and the backend: one switch for the whole graph.
 * `sessionModule()` (stapel-session) binds it, the session manager keeps the credential the mode says, and
 * `networkModule()` builds the platform transport for it. Without a binding (`noSessionsModule()`) the
 * transport behaves as in [BearerTokens].
 */
public enum class SessionMode {
    /**
     * The client holds the token pair (the platform's secure vault) and the pipeline sends
     * `Authorization: Bearer`. No cookie is sent or stored by the transport. Android, iOS and desktop.
     */
    BearerTokens,

    /**
     * The backend's httpOnly cookies carry the session and the client holds no token: the browser stores the
     * `Set-Cookie` of a sign-in or refresh answer and sends the cookies to the app's own API origins only
     * (`credentials: "include"`), a mutation there carries `X-Requested-With: XMLHttpRequest` (the backend's
     * CSRF rule for cookie-authenticated calls), and every other origin is fetched with `credentials: "omit"`.
     * The web default; a platform without a browser cookie jar refuses it in `platformTransport`.
     */
    HttpOnlyCookies,
    ;

    /** Holder of [defaultFor]. */
    public companion object {
        /** [HttpOnlyCookies] for [ClientPlatform.Web], [BearerTokens] everywhere else. */
        public fun defaultFor(platform: ClientPlatform): SessionMode =
            if (platform == ClientPlatform.Web) HttpOnlyCookies else BearerTokens
    }
}

/** The session credential a request carries, as [RequestAuthenticator.credential] answers it. */
public sealed interface SessionCredential {
    /**
     * Names this credential to [RequestAuthenticator.refresh] when a request that carried it was answered 401,
     * so a refresh is skipped for a credential that was already replaced. Never printed.
     */
    public val stamp: String

    /**
     * The identity of the session this credential was issued under (the session's generation), or null
     * when the authenticator keeps none. A request is bound to it: a refresh or a retry is never
     * answered with another session's credential.
     */
    public val session: Long?

    /** A bearer token the pipeline sends as `Authorization: Bearer`. */
    public class Bearer(
        /** The access token. */
        public val token: String,
        override val session: Long? = null,
    ) : SessionCredential {
        override val stamp: String get() = token

        /** Redacted: tokens are never printed. */
        override fun toString(): String = "Bearer(***)"
    }

    /**
     * The browser's httpOnly session cookies, which the client cannot read: nothing is attached, the browser
     * sends them. [rotation] counts the refreshes of this session, so a 401 for a request sent before the
     * latest one is told apart from a 401 for the current cookies.
     */
    public class Cookies(
        /** The refresh count of the session when the request left. */
        public val rotation: Long,
        override val session: Long? = null,
    ) : SessionCredential {
        override val stamp: String get() = "$COOKIE_STAMP_PREFIX$rotation"

        /** The rotation only: there is nothing secret here. */
        override fun toString(): String = "Cookies($rotation)"
    }
}

/** The prefix of a [SessionCredential.Cookies] stamp. */
public const val COOKIE_STAMP_PREFIX: String = "cookies#"

/** `X-Requested-With`: the header a cookie-authenticated mutation carries (the backend's CSRF rule). */
public const val CSRF_HEADER: String = "X-Requested-With"

/** The value of [CSRF_HEADER]. */
public const val CSRF_HEADER_VALUE: String = "XMLHttpRequest"
