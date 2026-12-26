package stapel.session

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import stapel.runtime.deviceOnlyStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The installation id on the simulator's files and NSUserDefaults: where it lives and how an earlier build's moves over. */
@OptIn(ExperimentalForeignApi::class)
class IosInstallationIdentityTest {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val namespace = "stapel.test.identity"
    private val key = "$namespace.installation-id"
    private val store = deviceOnlyStore(PlatformContext(), defaultDispatchers(), "stapel-session")
    private var made = 0

    private fun identity() = platformInstallationIdentity(PlatformContext(), defaultDispatchers(), IdGenerator { "new-${++made}" }, namespace)

    @BeforeTest
    @AfterTest
    fun clean() {
        defaults.removeObjectForKey(key)
        NSFileManager.defaultManager.removeItemAtPath("${NSHomeDirectory()}/Library/Application Support/stapel-session/$key.txt", null)
    }

    @Test
    fun aFreshInstallationKeepsItsIdWhereNoBackupTakesIt() = runTest {
        assertEquals("new-1", identity().deviceId())
        assertEquals("new-1", identity().deviceId(), "the id did not survive the process")
        assertNull(defaults.stringForKey(key), "the id is in the preferences, which a backup carries")
        assertEquals("new-1", store.read(key))
        val directory = NSURL.fileURLWithPath("${NSHomeDirectory()}/Library/Application Support/stapel-session")
        assertEquals(true, directory.resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)?.get(NSURLIsExcludedFromBackupKey))
    }

    @Test
    fun anUpdateKeepsTheIdAndTakesItOutOfThePreferences() = runTest {
        defaults.setObject("earlier", key)
        assertEquals("earlier", identity().deviceId())
        assertNull(defaults.stringForKey(key), "the id is still where a backup takes it")
        assertEquals("earlier", identity().deviceId())
        assertEquals(0, made)
    }

    @Test
    fun anUpdateThatDiedAfterTheCopyIsFinishedWithTheSameId() = runTest {
        store.write(key, "earlier")
        defaults.setObject("earlier", key)
        assertEquals("earlier", identity().deviceId())
        assertNull(defaults.stringForKey(key))
    }

    @Test
    fun aFullDiskLosesNoIdAndKeepsNobodyFromSigningIn() = runTest {
        val full = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = null

            override suspend fun write(key: String, value: String?): Unit = error("disk full")
        }
        defaults.setObject("earlier", key)
        assertEquals("earlier", installationIdentity(IdGenerator { "new" }, full, defaults, namespace).deviceId())
        assertEquals("earlier", defaults.stringForKey(key), "the only copy was removed")
        defaults.removeObjectForKey(key)
        val fresh = installationIdentity(IdGenerator { "new-${++made}" }, full, defaults, namespace)
        assertEquals("new-1", fresh.deviceId())
        assertTrue(fresh.deviceId() == "new-1", "one id per process")
    }
}
