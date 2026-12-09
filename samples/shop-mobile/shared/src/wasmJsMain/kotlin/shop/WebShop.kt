package shop

import stapel.app.di.StapelApp
import stapel.cache.di.cacheIndexedDbModule
import stapel.runtime.PlatformContext

/**
 * The web app's graph: the `web` base URL of the environment (or [baseUrl]); no push. The cache is
 * durable in IndexedDB, so the threads, the inbox and the chat outbox survive a reload.
 */
fun createWebShopApp(baseUrl: String? = null): StapelApp =
    createShopApp(PlatformContext(), "web", baseUrl) { offline(cacheIndexedDbModule()) }
