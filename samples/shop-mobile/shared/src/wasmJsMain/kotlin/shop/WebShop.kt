package shop

import stapel.app.di.StapelApp
import stapel.runtime.PlatformContext

/** The web app's graph: the `web` base URL of the environment (or [baseUrl]); no push, no voice messages. */
fun createWebShopApp(baseUrl: String? = null): StapelApp = createShopApp(PlatformContext(), "web", baseUrl)
