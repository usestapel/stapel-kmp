package stapel.config

import stapel.result.InternalStapelApi

/**
 * [url] as an exception or log message may name it: `scheme://host[:port]`, never userinfo, path, query or
 * fragment (any of them may hold a password or a token). A text that is not an absolute URL, or whose authority
 * cannot be told apart from the rest with certainty, is not repeated at all.
 */
@InternalStapelApi
public fun urlForMessage(url: String): String {
    val scheme = url.substringBefore("://", missingDelimiterValue = "")
    if (scheme.isEmpty() || !scheme.all { it in 'a'..'z' || it in 'A'..'Z' || it in "+.-" }) return UNNAMED
    val afterScheme = url.substring(scheme.length + 3)
    val authority = afterScheme.takeWhile { it !in "/?#\\" }
    // An '@' further on may mean the authority was cut inside a password.
    if ('@' in afterScheme.substring(authority.length)) return UNNAMED
    val address = authority.substringAfterLast('@')
    val port = address.substring(address.lastIndexOf(']') + 1).substringAfter(':', missingDelimiterValue = "")
    if (address.isEmpty() || !port.all { it in '0'..'9' }) return UNNAMED
    return "$scheme://$address"
}

private const val UNNAMED = "(URL not repeated)"
