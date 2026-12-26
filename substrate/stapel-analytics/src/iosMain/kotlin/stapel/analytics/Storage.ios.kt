package stapel.analytics

import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.sdkDeviceOnlyDirectory

@OptIn(InternalStapelApi::class)
public actual fun platformAnalyticsStorage(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    namespace: String,
): AnalyticsStorage = FileAnalyticsStorage(sdkDeviceOnlyDirectory(namespace), dispatchers.io)
