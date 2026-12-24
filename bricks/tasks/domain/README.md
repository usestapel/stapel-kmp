# stapel-tasks

Kanban boards domain library: the generated client of the `stapel-tasks` backend (`TasksApi`, models, typed
errors, cache keys), the board rules, the repository and headless presenters. No Compose, no platform SDK.
Every call needs a session and is made in the selected workspace.

Coordinates: `io.github.usestapel:stapel-tasks` (provisional group).

```kotlin
// Koin: runtimeModule(platform), networkModule(env), sessionModule(), cacheModule(), the cache session binding,
// workspacesModule() (or the app's own ActiveWorkspace and workspaceHeaderModule()), tasksModule(permission = myPermission).
val tasks: StapelTasks = koin.get()

tasks.boards.boards(tasks.boards.workspace).collect { /* Resource<List<BoardResponse>> */ }

val board = BoardPresenter(tasks, PresenterContext(scope), boardId)
board.dispatch(BoardIntent.Visible(true))            // cards are read again while visible
board.dispatch(BoardIntent.Move(cardId, "done"))     // shown at once, taken back when refused
```
