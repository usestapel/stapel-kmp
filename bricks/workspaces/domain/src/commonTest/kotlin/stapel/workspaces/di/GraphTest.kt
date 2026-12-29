@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.workspaces.di

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.core.Koin
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.cache.session.di.cacheSessionModule
import stapel.di.stapelKoin
import stapel.mvi.PresenterContext
import stapel.network.SessionMode
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.di.networkModule
import stapel.result.state.Resource
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.WorkspaceRefusalRule
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.WorkspaceChangeReason
import stapel.workspaces.model.WorkspaceList
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.presentation.WorkspacesPresenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** `workspacesModule()` on the substrate it needs, over the real network pipeline and a fake wire. */
class GraphTest {
    /** The answer to a call of another library (`GET /workspaces/api/v1/roles` stands in for one). */
    private var other: () -> WireOutcome = { json(200, """{"roles":[]}""") }
    private val wire = FakeTransport().apply {
        fallback = { request ->
            when {
                request.path().endsWith("/roles") -> other()
                request.path() == "/workspaces/api/v1/" -> json(200, LIST)
                else -> json(200, """{"preferred_workspace_id":"b"}""")
            }
        }
    }

    private fun WireRequest.path(): String = "/" + url.substringAfter("://").substringAfter('/').substringBefore('?')

    private fun json(status: Int, body: String) = WireOutcome.Response(status, listOf("Content-Type" to "application/json"), body.encodeToByteArray())

    private fun refusal(status: Int, code: String, params: String = "{}") = json(status, """{"localizable_error":"$code","error":"x","params":$params}""")

    private fun headerOfRoles(): List<String?> = wire.requests.filter { it.path().endsWith("/roles") }.map { r -> r.headers.firstOrNull { it.first == "X-Workspace-Id" }?.second }

    private fun app(refusals: Map<String, WorkspaceRefusalRule> = emptyMap(), block: suspend TestScope.(Koin, StapelWorkspaces) -> Unit) = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}),
                networkModule(testEnvironment()),
                sessionModule(SessionConfig(mode = SessionMode.BearerTokens)),
                cacheModule(),
                cacheSessionModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                workspacesModule(refusals = refusals),
            ),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope,
                    dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = wire,
                    vault = InMemoryTokenVault(),
                ),
            ),
            global = false,
        )
        try {
            val sessions = app.koin.get<SessionManager>()
            sessions.restore()
            sessions.adopt(TokenPair("access", "refresh"), SessionKind.Authenticated)
            val workspaces = app.koin.get<StapelWorkspaces>()
            workspaces.active.first { it is ActiveWorkspaceState.Active }
            block(app.koin, workspaces)
        } finally {
            app.close()
        }
    }

    @Test
    fun theLibraryStartsWithTheAppAndItsRequestsNameTheActiveWorkspace() = app { koin, workspaces ->
        assertEquals("a", koin.get<WorkspacesPresenter> { parametersOf(PresenterContext(backgroundScope)) }.state.value.current?.id)
        workspaces.api.getRoles()
        workspaces.select("b")
        workspaces.api.getRoles()
        assertEquals(listOf<String?>("a", "b"), headerOfRoles())
        koin.get<SessionManager>().logout()
        runCurrent()
        assertEquals(ActiveWorkspaceState.SignedOut, workspaces.active.value)
        wire.fallback = { json(200, """{"roles":[]}""") }
        workspaces.api.getRoles()
        assertNull(headerOfRoles().getOrNull(2), "a request after the sign-out named the workspace")
    }

    @Test
    fun aRefusedAnswerOfAnyLibraryMovesTheAppOutOfTheWorkspace() = app { _, workspaces ->
        other = { refusal(403, "error.403.forbidden_workspace") }
        workspaces.api.getRoles()
        runCurrent()
        assertEquals("b", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
    }

    @Test
    fun aRefusalOfAnotherWorkspacesAddressLeavesTheAppWhereItIs() = app { _, workspaces ->
        wire.fallback = { r -> if (r.path() == "/workspaces/api/v1/") json(200, LIST) else refusal(403, "error.403.forbidden_workspace") }
        workspaces.api.retrieveByWorkspaceId("b")
        runCurrent()
        assertEquals("a", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
    }

    @Test
    fun aRefusalThatArrivesAfterARefreshIsDropped() = app { _, workspaces ->
        val before = workspaces.active.value
        other = {
            // The person asks again while the refused request is still on its way.
            backgroundScope.launch { workspaces.refresh() }
            runCurrent()
            refusal(403, "error.403.forbidden_workspace")
        }
        workspaces.api.getRoles()
        runCurrent()
        assertEquals(before, workspaces.active.value)
    }

    @Test
    fun aKeyOfTheAppsOwnBackendMeansWhatTheAppSays() {
        val gate = "error.403.space_closed"
        val own = mapOf(
            gate to WorkspaceRefusalRule { if (it["reason"] == "second_factor_required") WorkspaceRefusal.SecondFactorRequired else WorkspaceRefusal.NotAdmitted },
        )
        val params = """{"reason":"second_factor_required"}"""
        app(own) { _, workspaces ->
            other = { refusal(403, gate, params) }
            workspaces.api.getRoles()
            runCurrent()
            assertEquals("a", assertIs<ActiveWorkspaceState.SecondFactorRequired>(workspaces.active.value).workspace.id)
            workspaces.refresh()
            runCurrent()
            other = { refusal(403, gate) }
            workspaces.api.getRoles()
            runCurrent()
            assertEquals("b", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
        }
    }

    @Test
    fun aKeyNobodyMappedChangesNothing() = app { _, workspaces ->
        other = { refusal(403, "error.403.space_closed", """{"reason":"second_factor_required"}""") }
        workspaces.api.getRoles()
        runCurrent()
        assertEquals("a", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
    }

    @Test
    fun aSuspendedMembershipIsMarkedWithItsReason() = app { _, workspaces ->
        other = { refusal(403, "error.403.membership_suspended", """{"reason":"no_mfa"}""") }
        workspaces.api.getRoles()
        runCurrent()
        assertEquals("b", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
        val list = assertIs<Resource.Ready<WorkspaceList>>(workspaces.list.value).data
        assertEquals(mapOf<String, WorkspaceRefusal>("a" to WorkspaceRefusal.Suspended("no_mfa")), list.unavailable)
    }

    @Test
    fun aRefusedActionOfAPersonWhoIsLetInDoesNotCostThemTheWorkspace() = app { _, workspaces ->
        // An administrator who asks for what only an owner may do gets the key a stranger gets.
        wire.fallback = { r -> if (r.path() == "/workspaces/api/v1/") json(200, LIST) else refusal(403, "error.403.forbidden_workspace") }
        workspaces.api.destroy("a")
        runCurrent()
        assertEquals("a", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
        workspaces.api.retrieveByWorkspaceId("a")
        runCurrent()
        assertEquals("b", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
    }

    @Test
    fun aRefusalOfAWorkspaceThePersonIsNotInSaysNothingOfTheActiveOne() = app { _, workspaces ->
        wire.fallback = { r -> if (r.path() == "/workspaces/api/v1/") json(200, LIST) else refusal(403, "error.403.forbidden_workspace") }
        workspaces.api.retrieveByWorkspaceId("foreign")
        runCurrent()
        assertEquals("a", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
    }

    @Test
    fun onlyANotFoundThatNamesTheActiveWorkspaceCounts() = app { _, workspaces ->
        wire.fallback = { r -> if (r.path() == "/workspaces/api/v1/") json(200, LIST) else refusal(404, "error.404.workspace_not_found") }
        workspaces.api.retrieveByWorkspaceId("b")
        workspaces.api.getRoles()
        runCurrent()
        assertEquals("a", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
        workspaces.api.retrieveByWorkspaceId("a")
        runCurrent()
        assertEquals("b", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value).workspace.id)
    }

    @Test
    fun a401AndOtherRefusalsAreNotAboutTheWorkspace() = app { _, workspaces ->
        for ((status, code) in listOf(401 to "error.401.token_not_valid", 403 to "error.403.permission_denied", 503 to "error.503.busy")) {
            other = { refusal(status, code) }
            workspaces.api.getRoles()
            runCurrent()
            assertEquals("a", assertIs<ActiveWorkspaceState.Active>(workspaces.active.value, code).workspace.id, "$code ${WorkspaceChangeReason.AccessLost}")
        }
    }

    private companion object {
        fun row(id: String) = """{"id":"$id","name":"$id","slug":"$id","type":"team","owner_id":"o","settings":{},"storage_used_bytes":0,
            "storage_limit_bytes":0,"member_count":1,"my_role":"member","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}"""
        val LIST = """{"workspaces":[${row("a")},${row("b")}],"is_guest":false,"preferred_workspace_id":""}"""
    }
}
