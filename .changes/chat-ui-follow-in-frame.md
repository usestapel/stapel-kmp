---
level: patch
modules: [stapel-chat-ui]
---
Chat: the thread's follow-the-newest scroll after a send or an arrival no longer runs inside a measure pass
(Compose's "performMeasureAndLayout called during measure layout" crash when the list was not exactly at
the newest message); it waits for a frame callback first.
