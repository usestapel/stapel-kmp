---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-ui, stapel-ui-material3]
---
Upgrade:

- New `ThreadIntent.Reload`: an exhaustive `when` over `ThreadIntent` needs the case.
- `ThreadViewState.canSend` is false while the text is over `maxBodyLength`. A screen of your own around `ChatComposer` passes `maxLength`.
- A dialog's content scrolls, so it is measured with unbounded height: give a lazy list or a nested vertical scroll inside a dialog a bounded height (`heightIn(max = …)`). A `Dialog` slot of your own keeps its old layout and needs the same scroll to keep its actions on screen.
- A conversation that is not direct is drawn as a room even with two people in it: its title, a room glyph in the header, no presence. `ChatThreadSlots.headerAvatar` draws your own.

New: `ChatThread.reload()`, `ThreadViewState.maxBodyLength` / `bodyLength` / `bodyTooLong`, `ChatThreadSlots.headerAvatar`, `ChatComposer(maxLength = )`, test tags `THREAD_ERROR` / `LENGTH_COUNTER` / `TOO_LONG`, the event `chat.thread.reload_tapped`, `Modifier.dialogGapAbove` (for a skin of your own that draws a dialog).

Chat: a thread whose first load failed shows the error with a retry under a neutral title. The composer counts near `max_body_length` and above it says why nothing is sent; the text is never cut. A system line that arrives live gets the server's words by one re-read of its row.

Dialogs (Foundation, Glass, Material 3): content taller than the window scrolls and the title, footer and actions stay on screen.
