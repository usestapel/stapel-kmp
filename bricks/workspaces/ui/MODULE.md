# stapel-workspaces-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `WorkspaceChip`, `WorkspacePicker`, `WorkspacesPageScreen`, `CreateWorkspaceDialog`,
  `WorkspaceBlockedScreen` take the domain presenter's state and `WorkspacesActions`. `WorkspacesScreens` is the
  override table.
- **Bound:** `WorkspaceSwitcher`, `WorkspacesPage`, `WorkspaceGate`; for a host's own place, no brick needed.
- **What the host overrides:** `WorkspacesBrick(create, switcher, onSecondFactor, reset, accountWide,
  headerName, extraOrigins, refusals, screens)`.
- **Creating** is offered only when the app turns it on and the server lets this person create one.
- **`WorkspaceNavigationReset`:** when a workspace is left every tab returns to its root (`TabRoots`,
  `NavCommand.StartOver`), before the new workspace's data is shown; `Keep` leaves the screens to the app. The
  first workspace after a start resets nothing, so an opened link stays open.
- **`WorkspaceGate`** is the host's to place: the library covers no screen by itself.
- **A refused workspace** stays in the list, says so (a suspended membership with its reason), and can be picked again.
- **Events and test tags:** `WorkspacesUiEvents` (no event names a workspace) and `WorkspacesTestTags`.
- **Strings:** `WorkspacesUiBundle` (en, ru), the web pair's key names; `workspaces.ui.*` is this library's own.
- **Navigation:** `workspacesNavContribution`: `workspaces.list` and the embed `workspaces.switcher`
  (`topbar.start`), equal to the web manifest (`WebParityTest`).
- **Do not:** add Material; write literal user-facing text; navigate from a screen.
- **Not here (v0):** Russian error texts (the backend's `errors.ru.json` is not generated in yet), settings,
  members, invitations and the audit log.
