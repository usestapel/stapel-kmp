package stapel.session

@JsFun(
    """(name) => { try { return document.cookie.split(';').some((c) => c.trim().startsWith(name + '=')); } catch (e) { return false; } }""",
)
private external fun hasCookie(name: String): Boolean

/** The page's [AUTH_HINT_COOKIE] (a plain `document.cookie` read: the hint is readable by design). */
public actual fun platformSessionHint(): SessionHint = SessionHint { hasCookie(AUTH_HINT_COOKIE) }

internal actual val inBrowser: Boolean = true

@JsFun("() => { try { return globalThis.location ? globalThis.location.origin : null; } catch (e) { return null; } }")
private external fun locationOrigin(): String?

internal actual fun pageOrigin(): String? = locationOrigin()
