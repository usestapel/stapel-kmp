package stapel.analytics

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.application
import stapel.runtime.deviceOnlyDirectory

public actual fun platformAnalyticsStorage(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    namespace: String,
): AnalyticsStorage = FileAnalyticsStorage(deviceOnlyDirectory(platform.application, namespace), dispatchers.io)
