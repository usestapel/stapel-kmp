# stapel-tasks — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.tasks.api`,
  `stapel.tasks.api.model`, `stapel.tasks.api.error`. Inputs: `contracts/tasks/` (pin to stapel-tasks 0.5.1,
  contract profile 2, cache plan, ratchet; no overlay). Regenerate with `./gradlew :stapel-tasks:stapelGenerate`;
  `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `TasksApi`; the workspace only through `stapel-network`'s `ActiveWorkspace`, `CallWorkspace`
  and `DeferredWrite.deliver`, and `stapel-cache`'s partitions. A brick never depends on another: `stapel-workspaces` is
  behind those seams, and only the tests know it (`WorkspacesLibraryTest`). Ports the headless half of `@stapel/tasks-react` 0.4.0.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.tasks` | `StapelTasks` façade, `TasksConfig`, `TasksPermission` |
| `stapel.tasks.board` | pure rules: `assembleBoard`, `applyMove`, `comparePositions`, `filterByText`, `checklistProgress`, `columnKey` |
| `stapel.tasks.error` | `TasksError` with the typed `TasksErrorReason`; `isAccessRefusal` |
| `stapel.tasks.repo` | `TasksRepository`: every read and write, addressed by `BoardAddress` (workspace + board) |
| `stapel.tasks.presentation` | `BoardsPresenter`, `BoardPresenter`, `TaskPresenter` |
| `stapel.tasks.di` | `tasksModule()` (the only Koin import) |
| `stapel.tasks.internal` | cache keys with the workspace in them, refusals, write order |

## Invariants (each has a test)

- The workspace is not chosen here: `TasksConfig.workspace` is the bound `ActiveWorkspace`, the value in the header.
  It is part of every cache key. A switch empties the screen before anything of the new workspace is read, and shows no
  error; a read of the old one is not sent any more, or its answer is dropped (`WorkspaceChanged`).
- A write is sent as the workspace it was made in (`StartedWrite`, a `DeferredWrite`), also when it waited for an earlier
  save and another workspace is selected by then; it is never sent by another account. What it answers is written through
  an entry bound before the request: into the data of its own workspace or nowhere.
- An unsent write is held in memory only, so no cache entry here is `local`: a failed save is shown on its field.
- 403 and 404 refuse a board: its cached data is removed, every screen of it is emptied, the open card is closed
  and reported (`BoardEffect.OpenTaskRefused`), the timer stops. It comes back when both of its reads answer.
- 401, no connection, 429 and 5xx keep what was read and set `staleError`.
- A refused write is not a refused board.
- A move is shown at once and taken back when it was denied or not saved. One move at a time. While it is under
  way the timer rests, and a read that started before it never puts the card back.
- `canReorderCards` only when no filter hides cards and none were left out: elsewhere a place on the screen is not
  the place on the server.
- Saves of one card are sent one at a time in order, and outlive the screen that made them.
- Positions are compared as decimals of any length, never as `Double`.
- `View` changes nothing; `Edit` changes cards; `Manage` also boards and columns. An archived card is read-only
  for everyone.

## What the host overrides

- `tasksModule(permission, cardsPollEvery, isPollPaused)`.
- The workspace: with `workspacesModule()` a move is followed at once (`TasksRepository.workspaces` observes an entry the
  cache asks for again in the partition it moved to). An app that binds its own `ActiveWorkspace` and has no workspace
  partitions, or lists `tasks` as account-wide, is followed at the next tick, intent or return to the screen.
- Another base path: `StapelEnvironment.endpoints["tasks"]`, as for every module.
- Without Koin: `StapelTasks(api, cache, config, scope)`, then the presenters by constructor.

## Differs from the web pair

- `columnKey` gives a non-ASCII column name a key too; the web pair's is empty for it and the column cannot be made.
- There is no filter by column: the server answers an unknown column with 404, which reads as a refused board.
- The reason of a denied move (`reason_key` of the 409) is not known: the pipeline decodes only error envelopes of
  a refused call, so `MoveAnswer.Denied.reasonKey` is null for it.

## Not here (v0)

Reading a card's sub-cards and origin, realtime updates, deleting or renaming a column (the backend has neither).
