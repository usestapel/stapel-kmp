package stapel.runtime

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.posix.SEEK_END
import platform.posix.chmod
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputc
import platform.posix.fseek
import stapel.result.InternalStapelApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** On the simulator's file system: the exclusion mark as Foundation reads it back, and the files. */
@OptIn(ExperimentalForeignApi::class)
class IosDeviceOnlyStoreTest {
    private val manager = NSFileManager.defaultManager
    private val name = "device-only-test"
    private val root = "${NSHomeDirectory()}/Library/Application Support/$name"

    @BeforeTest
    @AfterTest
    fun clean() {
        manager.removeItemAtPath(root, null)
    }

    private fun excluded(path: String): Boolean =
        NSURL.fileURLWithPath(path).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)?.get(NSURLIsExcludedFromBackupKey) == true

    private fun makeDirectory(path: String) = assertTrue(manager.createDirectoryAtPath(path, true, null, null))

    @Test
    fun aFreshDirectoryIsExcluded() {
        assertEquals(root, deviceOnlyDirectory(name))
        assertTrue(excluded(root), "a new directory is in the backup")
    }

    @Test
    fun anAppCannotOpenTheSdksDirectories() {
        assertFailsWith<IllegalArgumentException> { deviceOnlyDirectory("stapel-push") }
        assertFailsWith<IllegalArgumentException> { deviceOnlyStore(PlatformContext(), defaultDispatchers(), "stapel-push") }
    }

    @Test
    fun aDirectoryThatExistedWithoutTheMarkGetsIt() {
        makeDirectory("$root/account-alice")
        assertFalse(excluded(root), "the test's own premise")
        deviceOnlyDirectory(name)
        assertTrue(excluded(root), "a directory of an earlier build is in the backup")
    }

    @Test
    fun aDirectoryMadeAgainIsMarkedByTheNextCall() {
        deviceOnlyDirectory(name)
        manager.removeItemAtPath(root, null)
        makeDirectory(root)
        assertFalse(excluded(root), "the mark is the directory's, not the path's")
        deviceOnlyDirectory(name)
        assertTrue(excluded(root))
    }

    @Test
    fun aNestedNameIsMarkedItself() {
        assertTrue(excluded(deviceOnlyDirectory("$name/a/b")))
    }

    @Test
    fun aTextIsReplacedWholeAndDeletedInAnExcludedDirectory() = runTest {
        fun open() = deviceOnlyStore(PlatformContext(), defaultDispatchers(), name)
        assertNull(open().read("k"))
        open().write("k", "one\nzwei ä")
        assertEquals("one\nzwei ä", open().read("k"))
        open().write("k", "two")
        assertEquals("two", open().read("k"))
        assertTrue(excluded(root))
        assertEquals(listOf<Any?>("k.txt"), manager.contentsOfDirectoryAtPath(root, null), "the temporary file stayed")
        open().write("k", null)
        open().write("k", null)
        assertNull(open().read("k"))
    }

    @Test
    fun anUnreadableTextIsNotReportedAsAbsent() = runTest {
        val store = deviceOnlyStore(PlatformContext(), defaultDispatchers(), name)
        store.write("k", "kept")
        chmod("$root/k.txt", 0u)
        assertFails { store.read("k") }
        chmod("$root/k.txt", 384u)
        assertEquals("kept", store.read("k"))
    }

    @OptIn(InternalStapelApi::class)
    @Test
    fun bytesThatAreNoTextAreToldFromAStoreThatCannotBeRead() = runTest {
        val store = deviceOnlyStore(PlatformContext(), defaultDispatchers(), name)
        store.write("k", CheckedText.wrap("kept"))
        chmod("$root/k.txt", 0u)
        assertFalse(assertFails { CheckedText.read { store.read("k") } } is NotTextException)
        chmod("$root/k.txt", 384u)
        val file = checkNotNull(fopen("$root/k.txt", "r+"))
        fseek(file, -1, SEEK_END)
        fputc(0xff, file)
        fclose(file)
        assertFailsWith<IllegalStateException> { store.read("k") }
        val damaged = assertIs<CheckedText.Damaged>(CheckedText.read { store.read("k") })
        assertTrue(damaged.raw.endsWith("kep\uFFFD"), damaged.raw)
    }
}
