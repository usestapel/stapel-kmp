package stapel.session

/** No browser cookie jar on this platform: a cookie session is never hinted. */
public actual fun platformSessionHint(): SessionHint = SessionHint.Absent

internal actual val inBrowser: Boolean = false

internal actual fun pageOrigin(): String? = null
