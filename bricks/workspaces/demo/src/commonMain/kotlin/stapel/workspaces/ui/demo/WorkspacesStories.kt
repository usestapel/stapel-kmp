package stapel.workspaces.ui.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelTheme
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceList
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.presentation.WorkspacesState
import stapel.workspaces.ui.CreateWorkspaceDialog
import stapel.workspaces.ui.WorkspaceBlockedScreen
import stapel.workspaces.ui.WorkspaceChip
import stapel.workspaces.ui.WorkspacePicker
import stapel.workspaces.ui.WorkspacesActions
import stapel.workspaces.ui.WorkspacesPageScreen
import stapel.workspaces.ui.WorkspacesUiBundle
import stapel.workspaces.ui.workspacesErrorCatalogs

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))

private fun story(id: String, title: String, screen: String, states: List<StoryState> = ru, content: @Composable StoryScope.() -> Unit): Story =
    Story(id, title, "Workspaces", StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen(screen)), content = content)

/** A story of a layer over the page: its height is the canvas's, a layer has none to measure. */
private fun layer(id: String, title: String, screen: String, content: @Composable StoryScope.() -> Unit): Story = Story(
    id, title, "Workspaces", StoryKind.Component,
    states = ru, covers = setOf(StoryTarget.Screen(screen)), canvas = CanvasOptions(padding = 0.dp, height = 640.dp), content = content,
)

private val garden = Workspace("garden", "Garden", role = "owner", memberCount = 12)
private val library = Workspace("library", "Library of the old town and its reading rooms", role = "member", memberCount = 3)
private val workshop = Workspace("workshop", "Workshop", role = "viewer", memberCount = 1)
private val all = WorkspaceList(listOf(garden, library, workshop), preferredId = "garden", canCreate = true)
private val ready = WorkspacesState(ActiveWorkspaceState.Active(garden), all, loading = false)
private val offline = WorkspacesError.of(TransportFailure.Offline("demo"))
private val failed = WorkspacesState(ActiveWorkspaceState.Failed(offline), loading = false, loadError = offline)
private val none = WorkspacesState(ActiveWorkspaceState.None(canCreate = true, isGuest = false), WorkspaceList(emptyList(), canCreate = true), loading = false)
private val secondFactor = WorkspacesState(
    ActiveWorkspaceState.SecondFactorRequired(garden), all.copy(unavailable = mapOf("garden" to WorkspaceRefusal.SecondFactorRequired)), loading = false,
)
private val suspended = WorkspacesState(
    ActiveWorkspaceState.None(canCreate = false, isGuest = false),
    WorkspaceList(listOf(garden), unavailable = mapOf("garden" to WorkspaceRefusal.Suspended("no_mfa"))), loading = false,
)

private val notAdmitted = WorkspacesState(
    ActiveWorkspaceState.None(canCreate = false, isGuest = false),
    WorkspaceList(listOf(garden), unavailable = mapOf("garden" to WorkspaceRefusal.NotAdmitted)), loading = false,
)

private fun StoryScope.actions(create: Boolean = true) = WorkspacesActions(
    onIntent = { event(it.toString()) },
    onChoose = { event("choose") },
    onCreate = if (create) ({ event("create") }) else null,
    onSecondFactor = { event("second factor") },
)

private val stories: List<Story> = listOf(
    story("switcher", "Switcher in its states", "Switcher") {
        Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            for (state in listOf(ready, ready.copy(active = ActiveWorkspaceState.Active(library)), secondFactor, WorkspacesState(), failed, none)) {
                WorkspaceChip(state, actions())
            }
        }
    },
    layer("picker", "The list over the page", "Picker") { WorkspacePicker(ready, actions(), { event("dismiss") }) },
    story("page.ready", "The list page", "Page") { WorkspacesPageScreen(ready, actions()) },
    story("page.switching", "The list page while it switches", "Page", emptyList()) {
        WorkspacesPageScreen(ready.copy(switchingTo = "library"), actions(create = false))
    },
    story("page.refused", "The list page with refusals", "Page") {
        val refused = mapOf("library" to WorkspaceRefusal.NotAdmitted, "workshop" to WorkspaceRefusal.Suspended("no_mfa"))
        WorkspacesPageScreen(ready.copy(list = all.copy(unavailable = refused), error = offline), actions(create = false))
    },
    layer("create", "A new workspace", "Create") { CreateWorkspaceDialog(ready, { event(it.toString()) }, { event("dismiss") }) },
    story("blocked.loading", "The list is read", "Blocked", emptyList()) { WorkspaceBlockedScreen(WorkspacesState(), actions()) },
    story("blocked.failed", "The list could not be read", "Blocked") { WorkspaceBlockedScreen(failed, actions()) },
    story("blocked.none", "No workspace, one can be created", "Blocked") { WorkspaceBlockedScreen(none, actions()) },
    story("blocked.none.closed", "No workspace, none can be created", "Blocked") { WorkspaceBlockedScreen(none, actions(create = false)) },
    story("blocked.suspended", "The only membership is suspended", "Blocked") { WorkspaceBlockedScreen(suspended, actions(create = false)) },
    story("blocked.not_admitted", "The workspace does not admit the person", "Blocked") { WorkspaceBlockedScreen(notAdmitted, actions(create = false)) },
    story("blocked.second_factor", "The workspace asks for a second factor", "Blocked") { WorkspaceBlockedScreen(secondFactor, actions()) },
)

/** The stories of the workspace screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "workspaces",
    title = "Workspaces",
    stories = stories,
    environment = StoryEnvironment(
        bundles = listOf(WorkspacesUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(workspacesErrorCatalogs())) { content() }
        },
    ),
)
