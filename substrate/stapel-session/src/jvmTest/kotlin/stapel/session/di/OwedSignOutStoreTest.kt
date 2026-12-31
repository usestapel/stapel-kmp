package stapel.session.di

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.dsl.module
import stapel.config.ClientInfo
import stapel.config.ClientPlatform
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.di.stapelKoin
import stapel.network.di.networkModule
import stapel.runtime.Connectivity
import stapel.runtime.NetworkStatus
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.di.runtimeModule
import stapel.runtime.randomIdGenerator
import stapel.session.RefreshOutcome
import stapel.session.RevokeOutcome
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.platformInstallationIdentity
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.session.vault.TokenVaultConfig
import stapel.session.vault.defaultVaultDirectory
import stapel.testing.FakeConnectivity
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private fun tokens(account: String, n: Int = 1): TokenPair {
    val claims = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"$account","exp":4000000000}""".encodeToByteArray())
    return TokenPair("h.$claims.s", "refresh-$account-$n")
}

/** The desktop's real files under a home of the test's own: the vault, the slots, the mark and the installation id. */
class OwedSignOutStoreTest {
    private val home: Path = Files.createTempDirectory("owed-sign-out")
    private val earlierHome: String = System.getProperty("user.home")
    private var namespace = ""

    @BeforeTest
    fun moveHome() {
        System.setProperty("user.home", home.toString())
        // Also where the data directory is named by the environment, nobody's files are touched.
        namespace = "stapel.test.${UUID.randomUUID()}"
    }

    @AfterTest
    fun restoreHome() {
        directories().forEach { it.toFile().deleteRecursively() }
        System.setProperty("user.home", earlierHome)
        home.toFile().deleteRecursively()
    }

    private fun directories() = (0 until 4).map { defaultVaultDirectory("$namespace.owed-$it") } + defaultVaultDirectory(namespace)

    private fun owed() = (0 until 4).map { defaultVaultDirectory("$namespace.owed-$it").resolve("session.json") }.filter { Files.exists(it) }

    /** One process: the composition root an app has. */
    private inner class Process(online: Boolean, own: TokenVault? = null) : AutoCloseable {
        val told: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val app = stapelKoin(
            modules = listOf(
                runtimeModule(PlatformContext()),
                networkModule(
                    StapelEnvironment.single(
                        "test", "https://api.example.com/", Posture.Prototype,
                        ClientInfo("com.example.app", "1", "1", ClientPlatform.Desktop, "macOS", "15", null, "0"),
                    ),
                ),
                sessionModule(vault = TokenVaultConfig(namespace)),
                module {
                    single<TokenRefresher> {
                        object : TokenRefresher {
                            override suspend fun refresh(current: TokenPair): RefreshOutcome = RefreshOutcome.Transient("not asked")

                            override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
                                told += ended!!.refreshToken
                                return RevokeOutcome.Revoked
                            }
                        }
                    }
                },
            ),
            overrides = listOf(
                module {
                    single<Connectivity> { FakeConnectivity(if (online) NetworkStatus.Online() else NetworkStatus.Offline) }
                    if (own != null) single<TokenVault> { own }
                },
            ),
            global = false,
        )
        val session = app.koin.get<SessionManager>()

        suspend fun signOut(revokeLater: Boolean) =
            session.logout((session.state.value as SessionState.Authenticated).generation, revokeLater)

        /** As an app reads it: from the store, not from an object that remembers it. */
        suspend fun deviceId(): String =
            platformInstallationIdentity(PlatformContext(), app.koin.get<StapelDispatchers>(), randomIdGenerator(), namespace).deviceId()

        override fun close() = app.close()
    }

    @Test
    fun theInstallationIdStaysThroughEveryEnd() = runBlocking<Unit> {
        val id = Process(online = true).use { it.deviceId() }
        val vault = defaultVaultDirectory(namespace).resolve("session.json")
        val ends = mapOf<String, suspend (Process) -> Unit>(
            "online" to { it.signOut(revokeLater = false) },
            "offline" to { it.signOut(revokeLater = true) },
            "failed erase" to {
                Files.delete(vault)
                Files.createDirectories(vault.resolve("in the way"))
                it.signOut(revokeLater = true)
                vault.toFile().deleteRecursively()
            },
            "switch" to { it.session.adopt(tokens("b"), SessionKind.Authenticated) },
            "ended by itself" to { it.session.sessionLost(SessionEnd.Expired) },
        )
        for ((name, end) in ends) {
            Process(online = name == "online").use {
                it.session.restore()
                it.session.adopt(tokens("a"), SessionKind.Authenticated)
                end(it)
                assertEquals(id, it.deviceId(), name)
            }
            Process(online = true).use {
                it.session.restore()
                assertEquals(id, it.deviceId(), "$name, after a restart")
            }
        }
    }

    @Test
    fun theDebtOutlivesTheProcessInAFileOfItsOwn() = runBlocking<Unit> {
        Process(online = false).use {
            it.session.restore()
            it.session.adopt(tokens("a"), SessionKind.Authenticated)
            it.signOut(revokeLater = true)
            assertTrue(it.told.isEmpty())
        }
        assertFalse(Files.exists(defaultVaultDirectory(namespace).resolve("session.json")))
        assertEquals(1, owed().size)
        Process(online = true).use {
            it.session.restore()
            it.session.adopt(tokens("b"), SessionKind.Authenticated)
            withTimeout(20.seconds) { while (owed().isNotEmpty()) delay(20) }
            assertEquals(listOf("refresh-a-1"), it.told.toList())
            assertEquals(tokens("b"), it.session.currentTokens())
        }
    }

    /** An app that chose where its tokens are gets no file with one from us. */
    @Test
    fun besideAVaultOfTheAppsOwnNothingIsStored() = runBlocking<Unit> {
        val memory = InMemoryTokenVault()
        val own = object : TokenVault by memory {}
        Process(online = false, own = own).use {
            it.session.restore()
            it.session.adopt(tokens("a"), SessionKind.Authenticated)
            it.signOut(revokeLater = true)
        }
        assertTrue(owed().isEmpty())
    }
}
