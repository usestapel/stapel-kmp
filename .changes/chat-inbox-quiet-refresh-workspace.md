---
level: minor
modules: [stapel-chat]
---
Chat: `ChatInbox.refreshQuietly(filter)` refetches the head of a list and merges it with the pages already
loaded (no repeated rows, the tail and the paging anchor kept, rows the head proves gone dropped) for a refresh on
a tab return; `refresh()` still starts over. `noteRead` and `drop` act on every held filtered list (a read row
leaves an unread list), not only the unfiltered one. `ChatConfig.workspace` (bound by `chatModule()` from
stapel-network's `ActiveWorkspace` when the app binds one) puts the selected workspace into the conversation lists'
cache keys and paging slots, so a switch never shows the previous workspace's rooms; collect the list again after a
switch. `ChatSpecs` is internal; `stapel-chat` now depends on `stapel-network`.
