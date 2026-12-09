package stapel.analytics

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.dsl.module
import stapel.analytics.di.analyticsModule
import stapel.di.contribute
import stapel.di.stapelKoin
import stapel.runtime.Analytics
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.testing.RecordingLogger
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StorageAndGraphTest {
    @Test
    fun theModuleBindsOneHubAsAnalyticsAndControlFromContributedSinks() = runTest {
        val logger = RecordingLogger()
        val app = stapelKoin(
            listOf(
                runtimeModule(object : PlatformContext {}),
                analyticsModule(),
                module {
                    single<AnalyticsStorage> { InMemoryAnalyticsStorage() }
                    contribute<AnalyticsSink>("analytics.log") { LogSink(get()) }
                    contribute<AnalyticsSink>("analytics.other") { LogSink(get(), id = "other") }
                },
            ),
            overrides = listOf(
                testOverridesModule(appScope = backgroundScope, dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)), logger = logger),
            ),
            global = false,
        )
        val analytics = app.koin.get<Analytics>()
        val control = app.koin.get<AnalyticsControl>()
        assertSame<Any>(analytics, control)
        assertEquals(listOf("log", "other"), control.sinks.value.map { it.id })
        control.setConsent(Consent(ConsentState.Granted))
        analytics.track("graph.ok")
        control.flush()
        assertTrue(logger.contains("stapel.analytics event track graph.ok"))
        assertTrue(logger.contains("stapel.analytics collection log false"))
        app.close()
    }
}
