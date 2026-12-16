---
level: minor
modules: [stapel-chat-ui]
---
Chat: `ChatThreadSlots.systemLineAction` — from a system line's marker, what tapping it does (a notice that
names something the app can open). A marker it answers is a button (accent colour, `Role.Button`); null, or no
slot, keeps the line plain text as before. Every system line is tagged `ChatTestTags.systemLine(messageId)`.
Source-compatible; the slot class's constructor gains a defaulted parameter (binary change).
