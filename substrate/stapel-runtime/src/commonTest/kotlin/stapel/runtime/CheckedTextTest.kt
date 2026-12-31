package stapel.runtime

import kotlinx.coroutines.test.runTest
import stapel.result.InternalStapelApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(InternalStapelApi::class)
class CheckedTextTest {
    private val places = mutableMapOf<String, String>()

    private suspend fun find() = CheckedText.find("k", { it != "{}" }) { places[it] }

    /** What a store that decodes leniently answers for these bytes. */
    private suspend fun readBytes(bytes: ByteArray) = CheckedText.read { bytes.decodeToString() }

    @Test
    fun aTextComesBackAsItWasWritten() = runTest {
        for (text in listOf("", "a", "\n", "one\nzwei ä 🎙\r\n", "\uFEFFx", "1 abc\ntext")) {
            assertEquals(text, assertIs<CheckedText.Text>(CheckedText.read { CheckedText.wrap(text) }).text)
        }
        assertEquals(CheckedText.None, CheckedText.read { null })
    }

    /** The form on the disk: another one needs another version. */
    @Test
    fun theStoredFormIsPinned() {
        assertEquals("1 feeba3bd57fb9d7ac18530327aa67b87ba54bae719bf7d8ae05fb9f4fa8b04af\nhello", CheckedText.wrap("hello"))
    }

    @Test
    fun everyChangedByteIsNoticed() = runTest {
        val good = CheckedText.wrap("""{"title":"ä 🎙","n":10}""").encodeToByteArray()
        for (at in good.indices) for (with in listOf(0x00, 0x20, 0x30, 0x32, 0x0a, 0x41, 0xff)) {
            val bytes = good.copyOf()
            if (bytes[at] == with.toByte()) continue
            bytes[at] = with.toByte()
            assertIs<CheckedText.Damaged>(readBytes(bytes), "$with at $at")
        }
        for (length in good.indices) assertIs<CheckedText.Damaged>(readBytes(good.copyOf(length)), "cut to $length")
        assertIs<CheckedText.Damaged>(readBytes(good + 0x20))
    }

    @Test
    fun aTextThatWasNeverWrappedIsDamaged() = runTest {
        for (raw in listOf("", "\n", "{}", "1 \n", "1 2\n{}")) {
            assertEquals(raw, assertIs<CheckedText.Damaged>(CheckedText.read { raw }).raw)
        }
    }

    @Test
    fun halfOfAPairIsReplacedBeforeTheChecksum() = runTest {
        val stored = CheckedText.wrap("a\uD83Cb")
        assertEquals(stored, stored.encodeToByteArray().decodeToString())
        assertIs<CheckedText.Text>(readBytes(stored.encodeToByteArray()))
    }

    @Test
    fun whatCannotBeReadNowIsNotDamage() = runTest {
        assertFailsWith<IllegalStateException> { CheckedText.read { error("locked") } }
        val damaged = assertIs<CheckedText.Damaged>(CheckedText.read { throw NotTextException("not text", "ab") })
        assertEquals("ab", damaged.raw)
        assertTrue("ab" !in damaged.toString() && "ab" !in NotTextException("no", "ab").toString())
    }

    @Test
    fun anUndamagedTextOfANewerVersionIsRefused() = runTest {
        val sum = Sha256().apply { update("2\nx".encodeToByteArray()) }.hexDigest()
        assertFailsWith<IllegalStateException> { CheckedText.read { "2 $sum\nx" } }
        assertIs<CheckedText.Damaged>(CheckedText.read { "2 $sum\ny" })
    }

    @Test
    fun theWorkGoesOnBesideEveryDamagedText() = runTest {
        assertEquals(listOf("k", null, emptyList<String>()), find().run { listOf(key, text, damaged) })
        places["k"] = "first"
        assertEquals(listOf("k.1", null, listOf("first")), find().run { listOf(key, text, damaged) })
        places["k.1"] = CheckedText.wrap("work")
        assertEquals(listOf("k.1", "work", listOf("first")), find().run { listOf(key, text, damaged) })
        places["k.1"] = "second"
        places["k.2"] = CheckedText.wrap("{}")
        assertEquals(listOf("k.3", null, listOf("first", "second", "{}")), find().run { listOf(key, text, damaged) })
    }
}
