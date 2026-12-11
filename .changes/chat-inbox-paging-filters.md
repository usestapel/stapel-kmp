---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat: the conversation list keeps more than its first page and can be narrowed. `ChatInbox.loadMore(filter)`
and `paging(filter)` append the next page by the server's anchor; `ConversationFilter` (pinned, membership,
unread, search: the list operation's own parameters) with `ChatInbox.conversations(filter)`; a signal
refetches observed filtered lists. `ChatInbox.stop()` now clears the session's read markers, anchors and
observed filters. `ConversationListState` gains `filter`, `hasMore`, `loadingMore`; `ConversationListIntent`
gains `LoadMore` and `SetFilter` (an exhaustive `when` over the intents must handle them); the list screen
asks for the next page near its end.
