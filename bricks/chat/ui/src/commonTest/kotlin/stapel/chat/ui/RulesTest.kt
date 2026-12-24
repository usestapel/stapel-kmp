package stapel.chat.ui

import kotlinx.datetime.TimeZone
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ThreadItem
import stapel.realtime.RealtimeDegradation
import stapel.realtime.RealtimeRefusal
import stapel.realtime.RealtimeState
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class RulesTest {
    private val t0 = Instant.parse("2026-11-30T10:00:00Z")

    private fun msg(seq: Long, sender: String?, at: Instant, kind: String = "text") =
        ThreadItem.Message(ChatMessage("m$seq", "c", sender, seq, seq, kind, "b$seq", createdAt = at), sender == "me", false)

    private fun pending(id: String, at: Instant) = ThreadItem.Pending(OutboxEntry(id, "c", "p", createdAt = at, accountId = "me"))

    @Test
    fun runsGroupOneSideOnOneDayAndEndInATail() {
        val items = listOf(
            msg(1, "ana", t0), msg(2, "ana", t0 + 1.minutes), msg(3, "me", t0 + 2.minutes), pending("p", t0 + 3.minutes),
            msg(4, "ana", t0 + 24.hours),
        )
        val rows = threadRows(items, TimeZone.UTC, hasOlder = false)
        val bubbles = rows.filterIsInstance<ThreadRow.Bubble>()
        assertEquals(listOf(false, true, false, true, false), bubbles.map { it.groupedAbove })
        assertEquals(listOf(false, true, false, true, true), bubbles.map { it.tail })
        assertEquals(2, rows.count { it is ThreadRow.Day }, "a chip before each day")
        assertTrue(rows.first() is ThreadRow.Day)
    }

    @Test
    fun theOldestLoadedDayHasNoChipWhileOlderHistoryExists() {
        val rows = threadRows(listOf(msg(1, "ana", t0), msg(2, "ana", t0 + 24.hours)), TimeZone.UTC, hasOlder = true)
        assertFalse(rows.first() is ThreadRow.Day, "the page above may continue that day")
        assertEquals(1, rows.count { it is ThreadRow.Day })
    }

    @Test
    fun aSystemLineBreaksARun() {
        val rows = threadRows(listOf(msg(1, "ana", t0), msg(2, null, t0 + 1.minutes, kind = "system"), msg(3, "ana", t0 + 2.minutes)), TimeZone.UTC, false)
        val bubbles = rows.filterIsInstance<ThreadRow.Bubble>()
        assertTrue(bubbles.all { !it.groupedAbove && it.tail })
        assertEquals(1, rows.count { it is ThreadRow.System })
    }

    @Test
    fun degradationNamesTheSilenceAndNeverPromisesPolling() {
        assertNull(degradationKey(StreamStatus("s", StreamState.Live), RealtimeState()))
        assertNull(degradationKey(StreamStatus("s", StreamState.Reconnecting), RealtimeState()), "a short reconnect is a header word, not a line")
        assertEquals(ChatStrings.TransportRevoked, degradationKey(StreamStatus("s", StreamState.Refused, refusal = RealtimeRefusal.Revoked), RealtimeState()))
        assertEquals(ChatStrings.TransportSignInRequired, degradationKey(StreamStatus("s", StreamState.Refused, refusal = RealtimeRefusal.Session), RealtimeState()))
        val never = RealtimeState(degradation = RealtimeDegradation(RealtimeDegradation.Kind.NeverConnected, t0, 3))
        assertEquals(ChatUiStrings.TransportNeverConnected, degradationKey(null, never))
        val long = RealtimeState(degradation = RealtimeDegradation(RealtimeDegradation.Kind.ReconnectingLong, t0, 9))
        assertEquals(ChatStrings.TransportReconnectingLong, degradationKey(StreamStatus("s", StreamState.Reconnecting), long))
        for (locale in listOf("en", "ru")) {
            val text = ChatUiBundle.locales.getValue(locale)().getValue(ChatUiStrings.TransportNeverConnected.key)
            assertFalse(text.contains("refresh", ignoreCase = true) || text.contains("обновля"), "no polling fallback exists: $text")
        }
    }

    @Test
    fun everyKeyHasRussianAndEveryMonthIsNamed() {
        val en = ChatUiBundle.locales.getValue("en")()
        val ru = ChatUiBundle.locales.getValue("ru")()
        assertEquals(en.keys, ru.keys)
        assertTrue(ChatUiStrings.Months.all { it.key in en })
    }

    @Test
    fun timeIsTwentyFourHourInTheGivenZone() {
        assertEquals("10:00", timeOfDay(t0, TimeZone.UTC))
        assertEquals("13:00", timeOfDay(t0, TimeZone.of("Europe/Istanbul")))
    }
}
