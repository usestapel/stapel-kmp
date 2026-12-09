package shop

import stapel.runtime.PlatformContext

/** The platform handle in tests (jvm, the iOS simulator and headless Chrome; this app has no Android host tests). */
expect fun testPlatformContext(): PlatformContext

/** `desktop` on the JVM, `ios` on the simulator, `web` in the browser. */
expect val testTarget: String
