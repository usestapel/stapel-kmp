---
level: minor
modules: [stapel-tasks, stapel-tasks-ui]
---
Upgrade: nothing to change in an app that does not use the brick, and no required member is added to an existing public
type. A host that builds `StapelTasks` itself passes the signed-in account as `TasksConfig(viewer = )`, null only for a
session that names none: a write stamped with another account than the session's is refused as `SignedOut`.

The tasks brick: kanban boards.

- tasks (new): the client generated from stapel-tasks 0.5.1; `StapelTasks.boards` (`TasksRepository`: reads and
  writes kept apart by workspace), the board rules (`assembleBoard`, `applyMove`, `comparePositions`,
  `columnKey`), `BoardsPresenter`, `BoardPresenter` (optimistic moves, cards read again on a timer, refusals),
  `TaskPresenter`, `tasksModule()`. The workspace is the bound `ActiveWorkspace`: with the workspaces brick a move is
  followed at once, and a save made before it is still sent, as the workspace it was made in.
  Another account starts the screens over too, and a write is sent under a session of the account that made it or not at
  all.
- tasks-ui (new): `TasksBrick(permission, slots, callbacks, …)` with `/tasks` and
  `/tasks/:boardId`, equal to the web pair's manifest; one column at a time on a phone, side by side otherwise;
  a card is moved from its sheet. Names, the people picker, the back slot, the failure view and board fields are
  the host's (`TasksSlots`).
