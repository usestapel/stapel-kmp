---
level: patch
modules: [stapel-chat]
---
Chat: `ChatInbox.stop()` cancels the status collector `start()` launched, so the closed subscription's final
status can no longer overwrite `ChatInbox.stream` after a logout and a new login.
