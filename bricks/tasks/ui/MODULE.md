# stapel-tasks-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `BoardsScreen`, `BoardScreen`, `TaskSheet` take the domain presenters' states and emit
  their intents; navigation leaves through callbacks. `TasksScreens` is the override table.
- **Navigation:** `tasksNavContribution`, equal to the web manifest (`WebParityTest`). `BoardRoute.taskId`
  (`?task=`) opens a card over the board, once. The open card is opened again with a new presenter (the system ended the
  process), however it was opened; one that was closed is not.
- **Descriptor:** `stapel.tasks.ui.di.TasksBrick(permission, slots, callbacks, cardsPollEvery,
  isPollPaused, screens)`.

## What the host overrides

| Seam | What |
|---|---|
| `permission` | `StateFlow<TasksPermission>`: `View`, `Edit`, `Manage`; controls the person may not use are not drawn |
| `TasksSlots.people` | `TasksPeople`: a name, and how a person is drawn; by default the first characters of the id |
| `TasksSlots.assignees` | `TasksAssigneePicker`; without it assignees are only read, and the sheet says so |
| `TasksSlots.back` | drawn before the board in place of the back button |
| `TasksSlots.failure` | `TasksErrorView`: the app's view of a failed read, or false to keep this library's |
| `TasksSlots.features` | `TasksFeatures`: the fields a board defines beyond the fixed ones |
| `TasksCallbacks` | `onBoardCreated`, `onOpenTaskChange`, `onOpenTaskRefused` |
| `screens` | `TasksScreens`, one screen at a time |

## Invariants

- **Moving:** the "Column" choice of the card sheet puts a card at the end of another column; the arrows beside it
  move it within its column. There is no drag: the SDK has no drag-and-drop canon.
- **Phone:** one column under a switcher, the card takes the whole window. Otherwise columns side by side with a
  horizontal scroll, the card is a dialog.
- **Text fields** of a card are saved when left, by "Save", and on closing. A text the person is typing is never
  replaced by a read. An empty title and an unfinished date are not saved.
- **A due date** is a calendar day (midnight UTC), typed as `YYYY-MM-DD`: the SDK has no date picker. A card is
  overdue from the day after, by the person's calendar.
- **Another workspace or account** closes the forms and questions of the one before and drops what was typed: screens are
  keyed by both, and the bindings drop an intent from a screen that still shows the one before. A project's own screen
  keeps its state under `key(state.workspace, state.viewer)`.
- **Enter** sends a comment (`Modifier.composerKeys`).
- **Events and test tags:** `TasksUiEvents` records what the server confirmed, not presses; `TasksTestTags`.
- **Strings:** `TasksUiBundle` (en, ru), the web pair's key names and texts; `TasksUiStrings` are this library's own.
  A column's `name_key` and a denied move's reason are looked up in the app's strings and never shown as keys.
- **Do not:** add Material; write literal user-facing text; navigate from a screen.
