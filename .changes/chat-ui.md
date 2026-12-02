---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat: the text UI library `stapel-chat-ui` (conversation list and thread: grouped bubbles with tails, day
chips, time and delivery in the bubble, replies by swipe or menu with a quote and a strip above the
composer, copy / edit / delete for own messages, pending and refused sends with retry and discard, the
scroll-to-latest button with the unread count below, typing and presence in the header, the transport's
named silence with reconnect, older history on scroll, pictures through `StapelAsyncImage`), the
`ChatBrick` descriptor and the chat skin extension (`ChatSkinKey`: palette, backdrop, floating chrome).
`stapel-chat`: `ThreadViewState` gains `replyTo`, `editing`, `viewer`, `realtime`; `ThreadIntent` gains
`ReplyTo`, `StartEdit`, `Reconnect` (a send carries `reply_to`; a send while editing saves the edit);
`ConversationListState` gains `viewer`.
