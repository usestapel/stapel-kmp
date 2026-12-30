package stapel.workspaces.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp
import stapel.app.di.stapelApp
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavCommand
import stapel.navigation.NavPolicy
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.navContribution
import stapel.navigation.resolveNav
import stapel.network.SessionMode
import stapel.runtime.PlatformContext
import stapel.network.HttpTransport
import stapel.network.WireOutcome
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.FakeTransport
import stapel.testing.testEnvironment
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.wire.ApiTransport
import stapel.wire.WireJson
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.WorkspaceRefusalRule
import stapel.workspaces.api.model.PreferredWorkspaceResponse
import stapel.workspaces.api.model.WorkspaceListResponse
import stapel.workspaces.api.model.WorkspaceResponse
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.ui.di.SwitcherPlace
import stapel.workspaces.ui.di.WorkspaceNavigationReset
import stapel.workspaces.ui.di.WorkspacesBrick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Serializable
private data object TasksRoute : Route

@Serializable
private data class TaskRoute(val id: String) : Route

/** `WorkspacesBrick()` is the whole workspace wiring of an app. */
@OptIn(ExperimentalTestApi::class)
class WorkspacesBrickTest {
    private fun row(id: String) = WorkspaceResponse(
        id = id, name = id, slug = id, type = "team", ownerId = "o", settings = JsonObject(emptyMap()), storageUsedBytes = 0, storageLimitBytes = 0,
        memberCount = 1, myRole = "member", createdAt = "2026-01-01T00:00:00Z", updatedAt = "2026-01-01T00:00:00Z",
    )

    private fun app(
        brick: WorkspacesBrick,
        wire: FakeTransport? = null,
        rows: List<String> = listOf("a", "b"),
        canCreate: () -> Boolean = { false },
    ): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        session(SessionConfig(mode = SessionMode.BearerTokens))
        bricks(brick)
        overrides(module {
            single<TokenVault> { InMemoryTokenVault() }
            if (wire != null) single<HttpTransport> { wire } else single<ApiTransport> {
                FakeApiTransport().apply {
                    on("workspaces_api_v1_retrieve") { FakeAnswer.Value(WorkspaceListResponse(rows.map(::row), canCreateWorkspace = canCreate())) }
                    on("workspaces_api_v1_me_preferred_workspace_update") { FakeAnswer.Value(PreferredWorkspaceResponse("b")) }
                }
            }
            single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("test") } }
        })
        global(false)
    }

    private val screens = navContribution("test:tasks", "0") {
        destination<TasksRoute>(
            id = "tasks.list", path = "tasks", labelKey = "t", icon = NavIcons.Apps, codec = PathCodec.constant(TasksRoute), requiresAuth = true, order = 0,
        ) {}
        destination<TaskRoute>(
            id = "tasks.task", path = "t/:id", labelKey = "t", icon = NavIcons.Apps,
            codec = PathCodec({ p, _ -> p["id"]?.let(::TaskRoute) }, { RouteAddress(path = mapOf("id" to it.id)) }),
            placement = Placement.Submenu(DestinationId("tasks.list")), menuVisibleDefault = false, requiresAuth = true, order = 1,
        ) {}
    }

    private fun navigator(scope: CoroutineScope): StapelNavigator {
        val member = object : NavAuthSource {
            private val state = MutableStateFlow(NavAuthState.Member)
            override fun authState() = state
        }
        return StapelNavigator(resolveNav(listOf(screens.manifest)), NavPolicy(signIn = null), member, scope)
            .also { it.dispatch(NavCommand.Push(TaskRoute("7"))) }
    }

    @Test
    fun theDescriptorAloneWiresTheDomainNavigationAndStrings() {
        app(WorkspacesBrick()).use {
            assertNotNull(it.koin.getOrNull<StapelWorkspaces>())
            assertEquals(listOf(WORKSPACES_UI_ARTIFACT), it.contributions.map { c -> c.manifest.artifact })
            assertEquals(listOf("workspaces.switcher"), it.slots.filled[WorkspacesNavIds.SwitcherSlot]?.map { e -> e.value })
            assertTrue(it.strings.t(WorkspacesStrings.Title) != WorkspacesStrings.Title.key, "the bundle is registered")
        }
    }

    @Test
    fun theSwitchIsOfferedOnlyWhereTheAppSays() {
        for (places in listOf(emptySet(), setOf(SwitcherPlace.TopBar), setOf(SwitcherPlace.Page))) {
            app(WorkspacesBrick(switcher = places)).use {
                val manifest = it.contributions.single().manifest
                assertEquals(SwitcherPlace.Page in places, manifest.destinations.isNotEmpty(), "$places")
                assertEquals(SwitcherPlace.TopBar in places, manifest.embeds.isNotEmpty(), "$places")
            }
        }
    }

    @Test
    fun anOpenItemClosesToItsListWhenTheWorkspaceChangesUnlessTheAppKeepsIt() = runTest {
        for ((reset, shown) in listOf(WorkspaceNavigationReset.TabRoots to listOf(TasksRoute), WorkspaceNavigationReset.Keep to listOf(TasksRoute, TaskRoute("7")))) {
            val brick = WorkspacesBrick(reset = reset)
            app(brick).use { app ->
                val navigator = navigator(backgroundScope)
                brick.attach(BrickContext(app.koin, backgroundScope), navigator)
                app.koin.get<SessionManager>().run {
                    restore()
                    adopt(TokenPair("access", "refresh"), SessionKind.Authenticated)
                }
                val workspaces = app.koin.get<StapelWorkspaces>()
                workspaces.active.first { it is ActiveWorkspaceState.Active }
                assertEquals(listOf(TasksRoute, TaskRoute("7")), navigator.state.value.visible.map { it.route }, "the start closed an open page")
                workspaces.select("b")
                assertEquals(shown, navigator.state.value.visible.map { it.route })
            }
        }
    }

    @Test
    fun attachedAgainOnlyTheLastNavigatorIsReset() = runTest {
        val resets = mutableListOf<StapelNavigator>()
        val brick = WorkspacesBrick(reset = { navigator, _ -> resets += navigator })
        app(brick).use { app ->
            val (first, second) = navigator(backgroundScope) to navigator(backgroundScope)
            brick.attach(BrickContext(app.koin, backgroundScope), first)
            brick.attach(BrickContext(app.koin, backgroundScope), second)
            app.koin.get<SessionManager>().run {
                restore()
                adopt(TokenPair("access", "refresh"), SessionKind.Authenticated)
            }
            val workspaces = app.koin.get<StapelWorkspaces>()
            workspaces.active.first { it is ActiveWorkspaceState.Active }
            workspaces.select("b")
            assertEquals(listOf(second), resets, "a window that is gone is still reset, or a move resets twice")
        }
    }

    @Test
    fun theAppsOwnRefusalKeysReachTheWire() = runTest {
        fun json(status: Int, body: String) = WireOutcome.Response(status, listOf("Content-Type" to "application/json"), body.encodeToByteArray())
        val list = WireJson.encodeToString(WorkspaceListResponse.serializer(), WorkspaceListResponse(listOf(row("a"), row("b"))))
        val wire = FakeTransport().apply {
            fallback = { r -> if (r.url.endsWith("/roles")) json(403, """{"localizable_error":"error.403.closed","error":"x","params":{}}""") else json(200, list) }
        }
        app(WorkspacesBrick(refusals = mapOf("error.403.closed" to WorkspaceRefusalRule { WorkspaceRefusal.SecondFactorRequired })), wire).use { app ->
            app.koin.get<SessionManager>().run {
                restore()
                adopt(TokenPair("access", "refresh"), SessionKind.Authenticated)
            }
            val workspaces = app.koin.get<StapelWorkspaces>()
            workspaces.active.first { it is ActiveWorkspaceState.Active }
            workspaces.api.getRoles()
            assertTrue(workspaces.active.first { it !is ActiveWorkspaceState.Active } is ActiveWorkspaceState.SecondFactorRequired)
        }
    }

    @Test
    fun theBoundSwitcherMovesAndCloses() = switcher(create = true, allowed = true)

    @Test
    fun creatingIsNotOfferedByAnAppThatDoesNotTurnItOn() = switcher(create = false, allowed = true)

    @Test
    fun creatingIsNotOfferedToThoseTheServerRefuses() = switcher(create = true, allowed = false)

    private fun switcher(create: Boolean, allowed: Boolean) = runComposeUiTest {
        app(WorkspacesBrick(create = create)) { allowed }.use { app ->
            val workspaces = app.koin.get<StapelWorkspaces>()
            app.koin.get<SessionManager>().run {
                restore()
                adopt(TokenPair("access", "refresh"), SessionKind.Authenticated)
            }
            workspaces.active.first { it is ActiveWorkspaceState.Active }
            setContent { StapelTheme(skin = FoundationSkin, strings = app.strings) { WorkspaceSwitcher(workspaces, create) } }
            waitForIdle()
            onNodeWithTag(WorkspacesTestTags.SWITCHER).performClick()
            waitForIdle()
            assertEquals(create && allowed, exists(WorkspacesTestTags.CREATE), "create=$create, the server allows it=$allowed")
            onNodeWithTag(WorkspacesTestTags.item("b")).performClick()
            awaitUntil("the app did not move to the picked workspace") { (workspaces.active.value as? ActiveWorkspaceState.Active)?.workspace?.id == "b" }
            awaitUntil("the list stayed open after the pick") { !exists(WorkspacesTestTags.PICKER) }
        }
    }

    @Test
    fun theSwitcherOfASingleWorkspaceIsShownByDefault() = switcherIsShown(rows = listOf("a"), hideSingle = false, shown = true)

    @Test
    fun theSwitcherOfASingleWorkspaceIsHiddenWhereTheAppAsks() = switcherIsShown(rows = listOf("a"), hideSingle = true, shown = false)

    @Test
    fun theSwitcherOfTwoWorkspacesIsShownWhereTheAppHidesASingleOne() = switcherIsShown(rows = listOf("a", "b"), hideSingle = true, shown = true)

    private fun switcherIsShown(rows: List<String>, hideSingle: Boolean, shown: Boolean) = runComposeUiTest {
        app(WorkspacesBrick(), rows = rows).use { app ->
            val workspaces = app.koin.get<StapelWorkspaces>()
            app.koin.get<SessionManager>().run {
                restore()
                adopt(TokenPair("access", "refresh"), SessionKind.Authenticated)
            }
            workspaces.active.first { it is ActiveWorkspaceState.Active }
            setContent { StapelTheme(skin = FoundationSkin, strings = app.strings) { WorkspaceSwitcher(workspaces, hideSingle = hideSingle) } }
            waitForIdle()
            assertEquals(shown, exists(WorkspacesTestTags.SWITCHER), "$rows, hideSingle=$hideSingle")
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
}
