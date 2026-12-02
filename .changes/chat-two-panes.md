---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat: two panes, first unread, avatars. The thread is a drilled entry of `chat.conversations`
(`?c=<id>`), so from the tablet breakpoint it opens in the detail pane beside the conversation list and
on a phone over it; the list highlights the open conversation (`ConversationListScreen(selected = …)`,
`ChatScreens.ConversationList` takes `selected`), another row replaces the open thread instead of
stacking, and the thread's back arrow follows the pane rule. `ThreadViewState.firstUnreadSeq`: a thread
opens with the oldest message unread at open in view. The bare thread header shows the conversation's
avatar (`ChatPeople`, fallback ladder). Swipe-to-reply consumes only the pull toward the start, so the
host's swipe back works on bubbles; the picture viewer turns swipe back off while open.
