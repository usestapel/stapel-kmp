package stapel.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import stapel.wire.WireJson

/** Whether a service checks the expected account. */
public fun interface ExpectedAccountSupport {
    /**
     * What the service of [module] says at [url], its `<prefix>api/version/` address; null when it did not say
     * (no answer, or the address is not public there). Asked by [ExpectedAccountServices], one question a service at a
     * time, and cancelled when it takes too long.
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

/** Reads the flag `capabilities.expected_account` from a service's version address, without a token and without the header. */
internal class ServiceVersions(private val transport: HttpTransport) : ExpectedAccountSupport {
    override suspend fun checks(module: String, url: String): Boolean? {
        val outcome = transport.send(WireRequest("GET", url, listOf("Accept" to "application/json")))
        val response = (outcome as? WireOutcome.Response)?.takeIf { it.status == 200 } ?: return null
        val body = try {
            WireJson.parseToJsonElement(response.body.decodeToString()) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        val flags = body["capabilities"] as? JsonObject ?: return false
        return (flags[ExpectedAccount.CAPABILITY] as? JsonPrimitive)?.booleanOrNull == true
    }
}
