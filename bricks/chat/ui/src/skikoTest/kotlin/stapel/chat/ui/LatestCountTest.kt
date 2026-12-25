package stapel.chat.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ThreadIntent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LatestCountTest {
    private fun messages(upTo: Long) = (1..upTo).map { message(it, if (it % 3 == 0L) ME else ANA, "line $it") }

    @Test
    fun messagesArrivingWhileScrolledUpAreCountedAndNotReportedViewed() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        var held by mutableStateOf(messages(40))
        harness { ThreadScreen(thread(held), intents.sink, {}) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.THREAD).performScrollToIndex(25)
        waitForIdle()
        val viewedBefore = intents.all.filterIsInstance<ThreadIntent.Viewed>().maxOf { it.uptoSeq }

        // Eight more from Ana while the person reads older messages.
        held = messages(40) + (41L..48L).map { message(it, ANA, "new $it") }
        waitForIdle()

        val viewedAfter = intents.all.filterIsInstance<ThreadIntent.Viewed>().maxOf { it.uptoSeq }
        assertEquals(viewedBefore, viewedAfter, "nothing below the viewport is reported read")
        val badge = hasText("8") and hasAnyAncestor(hasTestTag("test.root"))
        assertTrue(onAllNodes(badge).fetchSemanticsNodes().isNotEmpty(), "the button counts all eight")
    }

    @Test
    fun aBurstOfMessagesAtTheBottomIsFollowedToTheLastOne() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        var held by mutableStateOf(messages(20))
        harness { ThreadScreen(thread(held), intents.sink, {}) }
        waitForIdle()
        // Two messages a frame (a socket batch), faster than a follow can finish its scroll.
        mainClock.autoAdvance = false
        for (seq in 21L..28L step 2) {
            held = held + message(seq, ANA, "burst $seq") + message(seq + 1, ANA, "burst ${seq + 1}")
            mainClock.advanceTimeByFrame()
        }
        mainClock.autoAdvance = true
        waitForIdle()
        val newest = onNode(hasText("burst 28")).fetchSemanticsNode().boundsInRoot
        val composer = onNodeWithTag(ChatTestTags.COMPOSER_ROW).fetchSemanticsNode().boundsInRoot
        assertTrue(newest.bottom <= composer.top, "the newest message sits above the composer, not under it: $newest vs $composer")
        assertEquals(28L, intents.all.filterIsInstance<ThreadIntent.Viewed>().maxOf { it.uptoSeq })
    }

    @Test
    fun anOwnSendWhileScrolledUpFollowsToTheNewestWithoutCrashingTheMeasurePass() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        var held by mutableStateOf(thread(messages(40)))
        harness { ThreadScreen(held, intents.sink, {}) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.THREAD).performTouchInput { swipeDown(startY = centerY, endY = centerY + 60f, durationMillis = 100) }
        waitForIdle()

        val sent = OutboxEntry("p1", "c1", "sent from above", createdAt = NOW, accountId = "me")
        held = thread(messages(40), pending = listOf(sent))
        waitForIdle()

        val newest = onNode(hasText("sent from above")).fetchSemanticsNode().boundsInRoot
        val composer = onNodeWithTag(ChatTestTags.COMPOSER_ROW).fetchSemanticsNode().boundsInRoot
        assertTrue(newest.bottom <= composer.top, "the own send is on screen above the composer: $newest vs $composer")
    }
}
