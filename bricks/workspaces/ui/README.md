# stapel-workspaces-ui

The workspace switcher of Stapel clients (Compose Multiplatform, Material-free): the current workspace in the
top bar, the list to pick from, creating a workspace, and the screens shown when there is none to work in.

Coordinates: `io.github.usestapel:stapel-workspaces-ui` (depends on `stapel-workspaces`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)
    bricks(
        AuthBrick(),
        WorkspacesBrick(
            create = true,                                   // off by default
            switcher = setOf(SwitcherPlace.TopBar),          // default: the top bar and the account section
            // only if the app's backend asks for a second factor per workspace: its error key, and the app's step
            refusals = mapOf("error.403.<your key>" to WorkspaceRefusalRule { WorkspaceRefusal.SecondFactorRequired }),
            onSecondFactor = { navigator -> /* the app's step, then StapelWorkspaces.refresh() */ },
        ),
    )
}

// Around the screens that need a workspace:
WorkspaceGate(workspaces, none = { /* the app's own "no workspace" */ }) { TaskList() }
```

Replace one screen: `object MyScreens : WorkspacesScreens by DefaultWorkspacesScreens { override fun Switcher(…) }`,
passed as `WorkspacesBrick(screens = MyScreens)`.

Stories of every state: `bricks/workspaces/demo` (in the showcase gallery).
