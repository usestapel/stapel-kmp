package stapel.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.koin.dsl.module
import stapel.di.stapelKoin
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.di.SessionQualifiers
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.session.vault.TokenVaultConfig
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** `SessionQualifiers.OtherTabs` in a real page: what the app binds is told instead of the origin's storage. */
class OtherTabsKeyTest {
    private suspend fun signInAndOut(namespace: String, bound: OtherTabs?) {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(PlatformContext()),
                sessionModule(Bearer, TokenVaultConfig(namespace)),
                module {
                    single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("not in this test") } }
                    if (bound != null) single<OtherTabs>(SessionQualifiers.OtherTabs) { bound }
                },
            ),
            overrides = listOf(module { single<TokenVault> { InMemoryTokenVault() } }),
            global = false,
        )
        try {
            val session = app.koin.get<SessionManager>()
            session.restore()
            session.adopt(named("a"), SessionKind.Authenticated)
            session.logout()
        } finally {
            app.close()
        }
    }

    @Test
    fun theKeyReplacesTheOriginsStorageAndNoneSwitchesItOff() = runTest {
        withContext(Dispatchers.Default) {
            signInAndOut("test.key.unbound", bound = null)
            assertNotNull(platformOtherTabs("test.key.unbound")!!.read(), "without the key the tabs are told")

            signInAndOut("test.key.none", OtherTabs.None)
            assertNull(platformOtherTabs("test.key.none")!!.read())

            var told: String? = null
            val own = object : OtherTabs {
                override val changes: Flow<Unit> = emptyFlow()

                override fun read(): String? = told

                override fun write(text: String) {
                    told = text
                }
            }
            signInAndOut("test.key.own", own)
            assertNotNull(told)
            assertNull(platformOtherTabs("test.key.own")!!.read())
        }
    }
}
