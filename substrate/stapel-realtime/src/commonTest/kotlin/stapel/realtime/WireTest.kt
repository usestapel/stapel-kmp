package stapel.realtime

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WireTest {
    @Test
    fun theTwoSequencesAreDifferentFields() {
        val frame = RealtimeWire.decode("""{"v":1,"type":"live","stream":"chat:conv:7","payload":{"seq":12,"rev_seq":19},"seq":19}""")!!
        assertEquals(19L, frame.envelopeSeq)
        assertEquals(12L, frame.payloadSeq)
        assertTrue(frame.journal)
        assertFalse(frame.signal)
    }

    @Test
    fun aFrameWithoutSeqIsEphemeralAndAnUnknownTypeIsASignal() {
        val frame = RealtimeWire.decode("""{"v":1,"type":"chat.activity","stream":"s","payload":{"state":"typing"}}""")!!
        assertNull(frame.envelopeSeq)
        assertFalse(frame.journal)
        assertTrue(frame.signal)
    }

    @Test
    fun anythingThatIsNotAV1EnvelopeIsRefused() {
        assertNull(RealtimeWire.decode("not json"))
        assertNull(RealtimeWire.decode("[1]"))
        assertNull(RealtimeWire.decode("""{"v":2,"type":"live","payload":{}}"""))
        assertNull(RealtimeWire.decode("""{"v":"1","type":"live","payload":{}}"""))
        assertNull(RealtimeWire.decode("""{"v":1,"payload":{}}"""))
        assertNull(RealtimeWire.decode("""{"v":1,"type":"live","payload":[]}"""))
        assertNull(RealtimeWire.decode("""{"v":1,"type":"live","payload":{},"seq":"x"}"""))
        assertNull(RealtimeWire.decode("""{"v":1,"type":"live","payload":{},"stream":5}"""))
    }

    @Test
    fun aSeqSerializedAsAStringIsStillACursor() {
        assertEquals(42L, RealtimeWire.decode("""{"v":1,"type":"live","payload":{},"seq":"42"}""")!!.envelopeSeq)
    }

    @Test
    fun helloCarriesTheCursorAndNeverANegativeOne() {
        val hello = RealtimeWire.decode(RealtimeWire.hello("s", -5))!!
        assertEquals("hello", hello.type)
        assertEquals("s", hello.stream)
        assertEquals(JsonPrimitive(0L), hello.payload["last_seq"])
        assertEquals(JsonObject(mapOf("last_seq" to JsonPrimitive(7L))), RealtimeWire.decode(RealtimeWire.hello("s", 7))!!.payload)
    }

    @Test
    fun closeCodesHaveThreeDispositions() {
        assertEquals(CloseDisposition.Reauthenticate, CloseCodes.disposition(4401))
        listOf(4403, 4404, 4410).forEach { assertEquals(CloseDisposition.Terminal, CloseCodes.disposition(it)) }
        listOf(null, 1000, 1006, 1011, 1012, 4400, 4408, 4413, 4503).forEach {
            assertEquals(CloseDisposition.Reconnect, CloseCodes.disposition(it))
        }
    }

    @Test
    fun backoffIsFullJitterUnderAnExponentialCap() {
        val policy = BackoffPolicy(base = 1.seconds, max = 30.seconds)
        val ones = object : Random() {
            override fun nextBits(bitCount: Int): Int = -1 ushr (32 - bitCount)
            override fun nextDouble(): Double = 0.999999
        }
        assertEquals(1.seconds, policy.delay(1, ones))
        assertEquals(2.seconds, policy.delay(2, ones))
        assertEquals(16.seconds, policy.delay(5, ones))
        assertEquals(30.seconds, policy.delay(6, ones))
        assertEquals(30.seconds, policy.delay(500, ones))
        val zeros = object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
            override fun nextDouble(): Double = 0.0
        }
        assertEquals(1.milliseconds, policy.delay(3, zeros))
        val draws = (1..200).map { policy.delay(4, Random(it)) }
        assertTrue(draws.all { it in 1.milliseconds..8.seconds })
        assertTrue(draws.toSet().size > 50, "the draw spreads over the window")
    }

    @Test
    fun socketUrlFollowsTheHttpScheme() {
        assertEquals("wss://api.example.test/ws/chat/7", socketUrl("https://api.example.test/chat/api/v1/", "/ws/chat/7"))
        assertEquals("ws://127.0.0.1:8000/ws/chat/inbox", socketUrl("http://127.0.0.1:8000", "ws/chat/inbox"))
        assertEquals("wss://h/ws/x?next=https://o/", socketUrl("https://h", "/ws/x?next=https://o/"))
    }

    @Test
    fun aSocketPathThatIsNotAPathIsRefused() {
        for (path in listOf("wss://other/ws/x", "WSS://h/ws/x", "wss://h/ws/x", "https://h/ws/x", "//other/ws/x", "/\\other/ws/x", "wss:other")) {
            assertNull(socketUrlOrNull("https://h", path), path)
            assertFailsWith<IllegalArgumentException>(path) { socketUrl("https://h", path) }
        }
        assertNull(socketUrlOrNull("h/api", "/ws/x"))
    }

    @Test
    fun aRefusedUpgradeIsReadFromTheEngineMessage() {
        assertEquals(403, handshakeStatus(IllegalStateException("Expected HTTP 101 response but was '403 Forbidden'")))
        assertEquals(401, handshakeStatus(RuntimeException("Handshake exception, expected status code 101 but was 401")))
        assertEquals(403, handshakeStatus(RuntimeException("wrapped", IllegalStateException("Unexpected status code: 403"))))
        assertNull(handshakeStatus(RuntimeException("Connection refused")))
    }
}
