package stapel.session

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import stapel.di.StapelQualifiers
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.defaultDispatchers
import stapel.runtime.di.runtimeModule
import stapel.runtime.sdkDeviceOnlyStore
import stapel.session.di.sessionModule
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The installation id on the simulator's files and NSUserDefaults: where it lives and how an earlier build's moves over. */
@OptIn(ExperimentalForeignApi::class, InternalStapelApi::class, ExperimentalCoroutinesApi::class)
class IosInstallationIdentityTest {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val namespace = "stapel.test.identity"
    private val key = "$namespace.installation-id"
    private val store = sdkDeviceOnlyStore(PlatformContext(), defaultDispatchers(), "stapel-session")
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
    fun theSessionModuleMovesTheSdksIdsWhenItStarts() = runTest {
        val keys = SDK_NAMESPACES.map(::installationIdKey)
        try {
            // Test executables share the simulator's home: an app another module's tests built leaves its id here, and
            // an id already in the store wins over the preferences.
            keys.forEach { store.write(it, null) }
            keys.forEach { defaults.setObject("id of $it", it) }
            defaults.setObject("the app's own", key)
            val scope = module {
                single<CoroutineScope>(StapelQualifiers.AppScope) { backgroundScope }
                single<StapelDispatchers> {
                    object : StapelDispatchers by defaultDispatchers() {
                        override val io = StandardTestDispatcher(testScheduler)
                    }
                }
            }
            val app = koinApplication {
                allowOverride(true)
                modules(runtimeModule(PlatformContext()), sessionModule(), scope)
            }
            runCurrent()
            for (k in keys) {
                assertNull(defaults.stringForKey(k), "$k waits for the first deviceId() where a backup takes it")
                assertEquals("id of $k", store.read(k))
            }
            assertEquals("the app's own", defaults.stringForKey(key), "a key that is not the SDK's was taken")
            app.close()
        } finally {
            for (k in keys) {
                defaults.removeObjectForKey(k)
                store.write(k, null)
            }
        }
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
