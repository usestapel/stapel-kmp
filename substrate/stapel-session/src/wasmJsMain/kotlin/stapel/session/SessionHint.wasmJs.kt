package stapel.session

@JsFun(
    """(name) => { try { return document.cookie.split(';').some((c) => c.trim().startsWith(name + '=')); } catch (e) { return false; } }""",
)
private external fun hasCookie(name: String): Boolean

/** The page's [AUTH_HINT_COOKIE] (a plain `document.cookie` read: the hint is readable by design). */
public actual fun platformSessionHint(): SessionHint = SessionHint { hasCookie(AUTH_HINT_COOKIE) }

internal actual val inBrowser: Boolean = true
