package stapel.push.ui

/** An Android browser: installing the web app comes first (desktop browsers are offered push directly). */
internal actual fun installFirstByDefault(): Boolean = androidUserAgent()

@JsFun("() => typeof navigator !== 'undefined' && /Android/i.test(navigator.userAgent || '')")
private external fun androidUserAgent(): Boolean
