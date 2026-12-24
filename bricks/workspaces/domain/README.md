# stapel-workspaces

Workspaces domain library: the generated client of the `stapel-workspaces` backend (`WorkspacesApi`, models,
typed errors, cache keys), the workspaces of the signed-in person, the active one that every request names,
and moving between them. No Compose, no platform SDK.

Coordinates: `io.github.usestapel:stapel-workspaces` (provisional group).

```kotlin
// Koin: runtimeModule(platform), networkModule(env), sessionModule(), cacheModule(), the cache session binding,
// workspacesModule().
val workspaces: StapelWorkspaces = koin.get()

workspaces.active.collect { state ->
    when (state) {
        is ActiveWorkspaceState.Active -> state.workspace
        is ActiveWorkspaceState.None -> { /* no workspace to work in */ }
        is ActiveWorkspaceState.SecondFactorRequired -> { /* confirm it, then workspaces.refresh() */ }
        is ActiveWorkspaceState.Failed, ActiveWorkspaceState.Loading, ActiveWorkspaceState.SignedOut -> {}
    }
}

workspaces.select(id)                  // the person's choice: kept on the server
if (workspaces.openFromLink(id) is LinkOutcome.Opened) { /* this window only; now open the linked page */ }
workspaces.changes.collect { /* from, to, reason */ }
```
