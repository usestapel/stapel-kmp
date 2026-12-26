package stapel.runtime

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidDeviceOnlyStoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun theDirectoryExistsUnderTheNoBackupDirectory() {
        val path = deviceOnlyDirectory(app, "held")
        assertEquals(File(app.noBackupFilesDir, "held").absolutePath, path)
        assertTrue(File(path).isDirectory)
    }

    @Test
    fun anAppCannotOpenTheSdksDirectories() {
        assertFailsWith<IllegalArgumentException> { deviceOnlyDirectory(app, "stapel-push") }
        assertFailsWith<IllegalArgumentException> { deviceOnlyStore(PlatformContext(app), defaultDispatchers(), "stapel-push") }
    }

    @Test
    fun aTextIsReplacedWholeAndDeletedInTheNoBackupDirectory(): Unit = runBlocking {
        fun open() = deviceOnlyStore(PlatformContext(app), defaultDispatchers(), "held")
        assertNull(open().read("k"))
        open().write("k", "one\nzwei ä")
        open().write("k", "two")
        assertEquals("two", open().read("k"))
        val files = File(app.noBackupFilesDir, "held")
        assertEquals(listOf("k.txt"), files.list().orEmpty().toList(), "the temporary file stayed")
        open().write("k", null)
        open().write("k", null)
        assertNull(open().read("k"))
    }
}
