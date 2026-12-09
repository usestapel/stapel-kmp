package stapel.permissions.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * [ComposeUiTest.waitUntil] without blocking the thread: between checks the test yields for real time, so
 * work on other dispatchers (fakes, the app's scope) runs; in the browser there is only one thread.
 */
@OptIn(ExperimentalTestApi::class)
internal suspend fun ComposeUiTest.awaitUntil(timeoutMillis: Long = 5_000, condition: () -> Boolean) {
    val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
    while (true) {
        awaitIdle()
        if (condition()) return
        if (deadline.hasPassedNow()) throw AssertionError("the condition was not met within $timeoutMillis ms")
        withContext(Dispatchers.Default) { delay(10) }
    }
}
