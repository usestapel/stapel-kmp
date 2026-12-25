package stapel.network

internal actual fun browserPageOrigin(): String? = pageOrigin()

@JsFun("() => (globalThis.location && globalThis.location.origin) || ''")
private external fun pageOrigin(): String
