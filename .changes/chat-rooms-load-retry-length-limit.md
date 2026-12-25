---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-ui, stapel-ui-material3]
---
Upgrade:

- Dialogs: nothing breaks. Content taller than the window no longer pushes the buttons out, it is cut off; pass `StapelDialog(scrollContent = true)` to scroll plain content (leave it off for content with a lazy list or a scroll of its own). A `Dialog` slot of your own must honour `DialogSpec.scrollContent`: draw it with `DialogColumn`.
- New `ThreadIntent.Reload`: an exhaustive `when` over `ThreadIntent` needs the case.
- `ThreadViewState.canSend` is false while the text is over `maxBodyLength`. A screen of your own around `ChatComposer` passes `maxLength`.
- A `group`, a kind unknown to the library or a `membership=scope` room is drawn as a room even with two people in it, in the inbox row as in the header: its title (initials in the row, a room glyph in the header), no picture of the other person, no presence. A `direct` conversation, and a `support` one of two, show the person as before. `ChatThreadSlots.headerAvatar` draws your own.

New: `ChatThread.reload()`, `ThreadViewState.maxBodyLength` / `bodyLength` / `bodyTooLong`, `ChatThreadSlots.headerAvatar`, `ChatComposer(maxLength = )`, test tags `THREAD_ERROR` / `LENGTH_COUNTER` / `TOO_LONG`, the event `chat.thread.reload_tapped`, `scrollContent` on `StapelDialog` / `DialogSpec`, `DialogColumn` (for a skin of your own that draws a dialog).

Chat: a thread whose first load failed shows the error with a retry under a neutral title. The composer counts near `max_body_length` and above it says why nothing is sent; the text is never cut. A system line that arrives live gets the server's words by one re-read of its row.

Dialogs (Foundation, Glass, Material 3): the title, footer and actions stay on screen whatever the content's height. The library's own dialogs with plain content scroll it.
