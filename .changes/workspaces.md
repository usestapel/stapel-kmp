---
level: minor
modules: [stapel-workspaces, stapel-workspaces-ui, stapel-cache, stapel-app, stapel-navigation, stapel-network, stapel-wire, stapel-chat, stapel-captcha]
---
The workspaces brick: the active workspace and the switcher.

- workspaces (new): the client generated from stapel-workspaces 0.44.1; `StapelWorkspaces` (`active`, `list`,
  `access`, `changes`, `select`, `openFromLink`, `create`, `refresh`, `onLeave`), `WorkspacesPresenter`,
  `workspacesModule()`. Every request names the active workspace (`WorkspaceHeaderPlugin`); an app that bound its
  own `ActiveWorkspace` removes it. Which error keys turn the person out of a workspace is data: the contract's own
  (`DefaultWorkspaceRefusals`) and the app's (`WorkspacesBrick(refusals = …)`), each mapped to not admitted, a second
  factor, suspended with its reason, or not found.
- workspaces-ui (new): `WorkspacesBrick(create, switcher, onSecondFactor, reset, …)` with the page `/workspaces`
  and the embed `workspaces.switcher`, equal to the web pair's manifest; `WorkspaceGate` for the screens that need a workspace.
- cache: `ManagedStapelCache.setWorkspace`, `WorkspacePartitions`, `WipeTarget.Workspaces`: user-scoped entries
  kept per workspace. Off unless a `WorkspacePartitions` is configured.
- app: `NavigatingBrick`: a `StapelBrick` that is handed the app's navigator (`attach`) once it exists.
- navigation: `NavCommand.StartOver`: every tab back to a new root, the shown tab stays shown.
- cache: `StapelCache.bind(spec)`: an entry of the partition open now; what is written through it later lands there or
  nowhere. `QuerySpec.local`: an entry only this device has, kept with the account through every move. `update` no longer
  writes into a partition opened while it ran; a wipe closes the open data before it lists and deletes.
- network: `NetworkPlugin.begin`, called once when a call is made, and `RequestContext.attributes`. The workspace header is
  settled there: a switch while a call waits for a credential, or between two attempts, no longer reaches it.
  `DeferredWrite.deliver { }`.
- wire: `CallWorkspace` (a coroutine context element: calls made under it are about that workspace) and `DeferredWrite`.
- chat: the outbox stays with the account when the workspace changes. `OutboxEntry.workspaceId` is where a message was
  written, and it is uploaded and sent as that workspace. A thread never stores itself in a workspace opened after it.
