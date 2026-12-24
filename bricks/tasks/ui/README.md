# stapel-tasks-ui

The kanban screens of Stapel clients (Compose Multiplatform, Material-free): the boards of the workspace, one
board (a column at a time on a phone, side by side otherwise) and the card sheet.

Coordinates: `io.github.usestapel:stapel-tasks-ui` (depends on `stapel-tasks`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)
    bricks(
        AuthBrick(),
        WorkspacesBrick(),
        TasksBrick(permission = myPermission, slots = TasksSlots(people = MyPeople, assignees = MyPicker)),
    )
}
```

An app that selects the workspace itself leaves `WorkspacesBrick` out, binds its own `ActiveWorkspace` and installs
`workspaceHeaderModule()`.

Replace one screen: `object MyScreens : TasksScreens by DefaultTasksScreens { override fun Boards(…) }`, passed as
`TasksBrick(screens = MyScreens)`.

Stories of every state, and a board that works over an in-memory server: `bricks/tasks/demo` (in the showcase gallery).
