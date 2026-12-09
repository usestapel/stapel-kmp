package stapel.session

import kotlinx.coroutines.test.runTest
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import stapel.session.vault.StoredSession
import stapel.session.vault.VaultRead
import stapel.session.vault.platformTokenVault
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

@JsFun("(k) => localStorage.getItem(k)")
private external fun rawRead(key: String): String?

@JsFun("() => localStorage.length")
private external fun storageSize(): Int

@JsFun("() => localStorage.clear()")
private external fun clearStorage()

class BrowserSessionStoresTest {
    private val platform = PlatformContext()

    @AfterTest
    fun clean() = clearStorage()

    @Test
    fun theInstallationIdIsCreatedOnceAndKeptPerOrigin() = runTest {
        var n = 0
        val ids = IdGenerator { "id-${++n}" }
        val first = platformInstallationIdentity(platform, defaultDispatchers(), ids, "test.ns")
        assertEquals("id-1", first.deviceId())
        assertEquals("id-1", rawRead("test.ns.device"))
        val again = platformInstallationIdentity(platform, defaultDispatchers(), ids, "test.ns")
        assertEquals("id-1", again.deviceId(), "a new page of the same origin reads the stored id")
        assertEquals(1, n)
    }

    @Test
    fun theTokenVaultKeepsNothingAndRefusesToWrite() = runTest {
        val vault = platformTokenVault(platform, defaultDispatchers())
        assertIs<VaultRead.Empty>(vault.read())
        val e = assertFailsWith<UnsupportedOperationException> {
            vault.write(StoredSession(TokenPair("access", "refresh"), SessionKind.Authenticated))
        }
        assertEquals(stapel.session.vault.WEB_SESSION_UNSUPPORTED, e.message)
        assertEquals(0, storageSize(), "no token reached web storage")
        assertIs<VaultRead.Empty>(vault.read())
        vault.clear()
        assertNull(rawRead("stapel.session"))
    }
}
