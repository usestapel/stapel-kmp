package stapel.network

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import stapel.wire.WireJson
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Whether the service that answers a call checks the expected account. */
public fun interface ExpectedAccountSupport {
    /**
     * What the service of [module] says at [url], its `<prefix>api/version/` address; null when it did not say
     * (no answer, or the address is not public there).
     */
    public suspend fun checks(module: String, url: String): Boolean?
}

/**
 * The version address of the service that serves [path], or null when it cannot be told: a relative path, or a
 * module whose configured base URL stands in for the canonical mount.
 */
internal fun versionUrl(module: String, path: String, resolve: (module: String, path: String) -> String): String? {
    val prefix = MOUNT.find(path)?.value ?: return null
    val url = resolve(module, path)
    return if (url.endsWith(path)) url.removeSuffix(path) + prefix + "version/" else null
}

private val MOUNT = Regex("^/[^/]+/api/")

/**
 * Reads the flag `capabilities.expected_account` from each service's version address: once a process when it
 * answers, and again no sooner than a minute after when it did not. Sent without a token and without the header.
 */
internal class ServiceVersions(private val transport: HttpTransport, private val clock: Clock) : ExpectedAccountSupport {
    private class Read(val checks: Boolean?, val at: Instant)

    private val lock = Mutex()
    private val asking = mutableMapOf<String, Mutex>()
    private val known = mutableMapOf<String, Read>()

    override suspend fun checks(module: String, url: String): Boolean? = lock.withLock { asking.getOrPut(url) { Mutex() } }.withLock {
        val before = lock.withLock { known[url] }
        if (before != null && (before.checks != null || clock.now() - before.at < ASK_AGAIN)) return before.checks
        ask(url).also { answer -> lock.withLock { known[url] = Read(answer, clock.now()) } }
    }

    private suspend fun ask(url: String): Boolean? {
        val outcome = withTimeoutOrNull(PATIENCE) { transport.send(WireRequest("GET", url, listOf("Accept" to "application/json"))) }
        val response = (outcome as? WireOutcome.Response)?.takeIf { it.status == 200 } ?: return null
        val body = try {
            WireJson.parseToJsonElement(response.body.decodeToString()) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        val flags = body["capabilities"] as? JsonObject ?: return false
        return (flags[ExpectedAccount.CAPABILITY] as? JsonPrimitive)?.booleanOrNull == true
    }

    private companion object {
        val PATIENCE = 5.seconds
        val ASK_AGAIN = 1.minutes
    }
}
