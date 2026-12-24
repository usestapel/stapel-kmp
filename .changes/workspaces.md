---
level: minor
modules: [stapel-workspaces, stapel-workspaces-ui, stapel-cache, stapel-app, stapel-navigation]
---
The workspaces brick: the active workspace and the switcher.

- workspaces (new): the client generated from stapel-workspaces 0.44.0; `StapelWorkspaces` (`active`, `list`,
  `access`, `changes`, `select`, `openFromLink`, `create`, `refresh`, `onLeave`), `WorkspacesPresenter`,
  `workspacesModule()`. Every request names the active workspace (`WorkspaceHeaderPlugin`); an app that bound its
  own `ActiveWorkspace` removes it.
- workspaces-ui (new): `WorkspacesBrick(create, switcher, onSecondFactor, reset, …)` with the page `/workspaces`
  and the embed `workspaces.switcher`, equal to the web pair's manifest; `WorkspaceGate` for the screens that need a workspace.
- cache: `ManagedStapelCache.setWorkspace`, `WorkspacePartitions`, `WipeTarget.Workspaces`: user-scoped entries
  kept per workspace. Off unless a `WorkspacePartitions` is configured.
- app: `NavigatingBrick`: a `StapelBrick` that is handed the app's navigator (`attach`) once it exists.
- navigation: `NavCommand.StartOver`: every tab back to a new root, the shown tab stays shown.
