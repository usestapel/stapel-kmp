package stapel.runtime

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class BrowserTimeZoneRulesTest {
    @Test
    fun namedZonesResolveWithTheirRules() {
        val instant = Instant.parse("2026-07-01T12:00:00Z")
        assertEquals(LocalDateTime(2026, 7, 1, 15, 0), instant.toLocalDateTime(TimeZone.of("Europe/Istanbul")))
        // Daylight saving: New York is UTC-4 in July, UTC-5 in January.
        assertEquals(LocalDateTime(2026, 7, 1, 8, 0), instant.toLocalDateTime(TimeZone.of("America/New_York")))
        assertEquals(LocalDateTime(2026, 1, 1, 7, 0), Instant.parse("2026-01-01T12:00:00Z").toLocalDateTime(TimeZone.of("America/New_York")))
    }
}
