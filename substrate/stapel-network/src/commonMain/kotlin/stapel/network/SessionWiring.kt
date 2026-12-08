package stapel.network

import stapel.di.SessionRequirement

/**
 * How the app answers "who signs requests": declared once per graph, never inferred from an absent
 * binding. `sessionModule()` (stapel-session) declares [Sessions]; `noSessionsModule()` (this
 * library) declares [NoSessions]. A graph with `networkModule()` and neither fails at start.
 */
public enum class SessionSupport {
    /** A session signs requests and refreshes on a 401 (`sessionModule()`). */
    Sessions,

    /** The app has no sessions: no request carries a token, nothing refreshes (`noSessionsModule()`). */
    NoSessions,
}

/**
 * The start-time verdict on a graph's session wiring; null when it is whole. [support] is the
 * declared [SessionSupport] (null = none declared), [required] every [SessionRequirement] contributed.
 */
internal fun sessionWiringProblem(support: SessionSupport?, required: List<SessionRequirement>): String? {
    val names = required.map { it.toString() }.sorted()
    return when (support) {
        SessionSupport.Sessions -> null
        null -> buildString {
            append("networkModule(): the graph declares no session wiring, so requests would carry no token and nothing would refresh on a 401. ")
            if (names.isNotEmpty()) append("Needed by: ${names.joinToString(", ")}. ")
            append("Add sessionModule() (stapel-session; stapelApp { } installs it) for an app with sign-in, ")
            append("or noSessionsModule() (stapel-network; stapelApp { withoutSessions() }) to declare an app without sessions.")
        }
        SessionSupport.NoSessions -> if (names.isEmpty()) {
            null
        } else {
            "noSessionsModule(): the app declares no sessions, but ${names.joinToString(", ")} " +
                "need a session (every such call would fail as signed out without a request). " +
                "Install sessionModule() with the brick that owns sign-in (AuthBrick / authModule()), or remove those libraries."
        }
    }
}
