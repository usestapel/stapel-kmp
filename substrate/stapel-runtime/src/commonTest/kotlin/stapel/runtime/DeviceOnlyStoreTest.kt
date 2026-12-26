package stapel.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import stapel.result.InternalStapelApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalStapelApi::class)
class DeviceOnlyStoreTest {
    private class Died : Exception("the process died here")

    private class MapStore(var full: Boolean = false) : DeviceOnlyStore {
        val values = mutableMapOf<String, String>()
        var writes = 0

        override suspend fun read(key: String): String? = values[key]

        override suspend fun write(key: String, value: String?) {
            if (full) error("disk full")
            writes++
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private val store = MapStore()
    private var old: String? = null

    private suspend fun move(removeOld: () -> Unit = { old = null }) = moveToDeviceOnly(store, "k", { old }, removeOld)

    @Test
    fun nothingAnywhereIsNothing() = runTest {
        assertNull(move { error("nothing to remove") })
        assertEquals(0, store.writes)
    }

    @Test
    fun anOldValueMovesOnceAndIsRemoved() = runTest {
        old = "id-1"
        assertEquals("id-1", move())
        assertNull(old)
        assertEquals("id-1", move { error("the second run has nothing to remove") })
        assertEquals(1, store.writes)
    }

    @Test
    fun aMoveThatDiedAfterTheCopyIsFinishedByTheNext() = runTest {
        old = "id-1"
        assertFailsWith<Died> { move { throw Died() } }
        // What was written since is newer than the old value left behind.
        store.values["k"] = "id-1 and more"
        assertEquals("id-1 and more", move())
        assertNull(old, "the old value is still where a backup takes it")
        assertEquals("id-1 and more", store.values["k"])
    }

    @Test
    fun aCopyThatCannotBeWrittenLosesNothing() = runTest {
        old = "id-1"
        store.full = true
        assertEquals("id-1", move { error("removed the only copy") })
        store.full = false
        assertEquals("id-1", move())
        assertNull(old)
        assertEquals("id-1", store.values["k"])
    }

    @Test
    fun aCallerThatReadTheNewPlaceBeforeAnotherFilledItGetsTheSameValue() = runTest {
        old = "id-1"
        val readEmpty = CompletableDeferred<Unit>()
        val otherIsDone = CompletableDeferred<Unit>()
        var reads = 0
        val slow = object : DeviceOnlyStore by store {
            override suspend fun read(key: String): String? = store.read(key).also {
                if (reads++ == 0) {
                    readEmpty.complete(Unit)
                    otherIsDone.await()
                }
            }
        }
        val late = async { moveToDeviceOnly(slow, "k", { old }, { old = null }) }
        readEmpty.await()
        assertEquals("id-1", move())
        otherIsDone.complete(Unit)
        assertEquals("id-1", late.await(), "the second caller saw no value and would make another id")
    }

    @Test
    fun aNameOfTheSdksIsRefusedToAnApp() {
        for (taken in listOf("stapel", "stapel-push", "stapel.session", "stapel-audio/x", "Stapel-push")) {
            assertFailsWith<IllegalArgumentException>(taken) { requireAppDirectoryName(taken) }
        }
        assertFailsWith<IllegalArgumentException> { requireAppDirectoryName("../stapel-push") }
        assertEquals("orders/stapel", requireAppDirectoryName("orders/stapel"))
    }

    @Test
    fun anyKeyIsOneFileNameOfItsOwn() {
        val keys = listOf("a", "A.b_c-1", "a/b", "a%2f.b", "..", "ä", "a b", "a.txt", "a.txt.tmp")
        val names = keys.map(::fileNameOf)
        assertEquals(keys.size, names.toSet().size, "$names")
        assertTrue(names.all { '/' !in it && it != ".." && it.endsWith(".txt") }, "$names")
        assertFalse(names.any { a -> names.any { b -> a == "$b.tmp" } }, "a temporary file is another key's file: $names")
        assertFailsWith<IllegalArgumentException> { fileNameOf("") }
    }

    @Test
    fun aNameThatLeavesTheRootIsRefused() {
        for (bad in listOf("", ".", "..", "../x", "a/../../x", "/etc", "a//b")) {
            assertFailsWith<IllegalArgumentException>(bad) { requireDirectoryName(bad) }
        }
        assertEquals("stapel.session", requireDirectoryName("stapel.session"))
        assertEquals("a/b", requireDirectoryName("a/b"))
    }
}
