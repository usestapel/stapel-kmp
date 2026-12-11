---
level: minor
modules: [stapel-chat-ui]
---
Chat: apps add their own actions to the message menu. `ChatThreadSlots` gains `messageActions`, a list of
`ChatMessageAction` (id, label, icon, destructive, per-message `visible(message, mine)`, `onClick(message)`),
drawn after the built-in items in every skin and also in a closed or write-forbidden room; a new event
`chat.message.action_chosen` and `ChatTestTags.menuAction(id)`. Binary-incompatible only: the
`ChatThreadSlots` constructor gains a trailing defaulted parameter, so a build against the old artifact must be recompiled.
