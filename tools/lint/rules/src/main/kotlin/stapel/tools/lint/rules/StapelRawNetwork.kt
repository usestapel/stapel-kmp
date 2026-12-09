package stapel.tools.lint.rules

import dev.detekt.api.Config

/**
 * `StapelRawNetwork` (twin of `stapel/no-raw-fetch`): HTTP goes through `stapel-network`'s client
 * (`StapelHttp` / the generated brick clients), which carries the error envelope, the session's
 * authenticator, the 401 refresh, locale and telemetry. A Ktor `HttpClient(…)`, an OkHttp client, an
 * `NSURLSession` or a `java.net` connection anywhere else bypasses all of it. The owning modules are
 * exempt through the project overlay.
 */
public class StapelRawNetwork(config: Config) : SeamRule(
    config,
    "Direct HTTP outside the network seam.",
    defaultImports = listOf("io.ktor.client", "okhttp3", "java.net.HttpURLConnection", "javax.net.ssl.HttpsURLConnection", "platform.Foundation.NSURLSession", "platform.Foundation.NSURLConnection"),
    defaultCalls = listOf("HttpClient", "OkHttpClient", "HttpURLConnection", "openConnection"),
    defaultReferences = listOf("NSURLSession", "NSURLConnection"),
) {
    override val fix: String = "Requests go through stapel-network (the brick's generated client, or StapelHttp from the graph): " +
        "it signs with the session, refreshes on 401 once and maps errors to StapelError."
}
