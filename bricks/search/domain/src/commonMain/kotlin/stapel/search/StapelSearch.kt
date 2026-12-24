package stapel.search

import stapel.runtime.systemClock
import stapel.search.api.SearchApi
import stapel.search.repo.SearchRepository
import kotlin.time.Clock

/**
 * The search library's façade: everything a project wires, built from plain values
 * (`di.searchModule()` is one way to call it).
 *
 * @param api the generated client. Searching and suggesting are public; its health and reindex operations
 *   need a session.
 * @param clock stamps when an answer arrived.
 */
public class StapelSearch(
    /** The generated client. */
    public val api: SearchApi,
    /** The clock. */
    public val clock: Clock = systemClock(),
) {
    /** The searches. */
    public val results: SearchRepository = SearchRepository(api)
}
