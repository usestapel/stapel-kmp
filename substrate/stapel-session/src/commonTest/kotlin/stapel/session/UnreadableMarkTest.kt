package stapel.session

import kotlinx.coroutines.test.runTest
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.NotTextException
import stapel.runtime.randomIdGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A sign-out mark whose bytes are no text is treated as one that cannot be read. */
@OptIn(InternalStapelApi::class)
class UnreadableMarkTest {
    @Test
    fun aMarkThatIsNoTextIsLikeOneThatCannotBeRead() = runTest {
        for (failure in listOf(IllegalStateException("locked"), NotTextException("not UTF-8 text", "1"))) {
            val written = mutableListOf<String?>()
            val told = mutableListOf<Throwable>()
            val store = object : DeviceOnlyStore {
                override suspend fun read(key: String): String? = throw failure

                override suspend fun write(key: String, value: String?) {
                    written += value
                }
            }
            val marks = SignOutMarks(store, "mark", shared = false, randomIdGenerator()) { told += it }
            assertNull(marks.read(), "it cannot be said")
            marks.forget("a token")
            assertEquals(emptyList(), written)
            assertTrue(marks.add(listOf("a token")), "a sign-out writes its mark all the same")
            assertEquals(1, written.size)
            assertEquals(listOf<Throwable>(failure, failure, failure), told)
        }
    }
}
