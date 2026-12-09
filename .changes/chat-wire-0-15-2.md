---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat follows stapel-chat 0.15.2 (`contracts/chat` re-pinned with `wire.json`). New generated operations:
hide, unhide and move a message, `PATCH` a room (title, description, open/closed, hidden, pinned), the list
filters `membership` / `subject`; new fields on the socket message (`hidden`, `hidden_at`, `hidden_by`,
`hide_reason`, `moved_from`, `moved_to`) and the room (`state`, `access_mode`, `can_post`, `hidden`,
`pinned`); the socket errors `room_closed`, `write_forbidden`, `hidden`, the kick reason `access_revoked`
and the signals `chat.room.updated` / `chat.inbox.room_updated`. Domain: a hidden message is held as a
placeholder at its place and an unhide restores it by revision order; a moved message is purged for good;
`ThreadState.access` (`ThreadAccess`: `Writable`, `RoomClosed`, `WriteForbidden`, `Ended(ChatKickReason)`)
makes a closed room read-only live, and the presenter refuses writes there; a send refused as room closed
or write forbidden is failed with its code (`OutboxEntry.refusal` → `SendRefusal`), never retried, and the
room is re-read; a kick ends the thread and releases its stream, and `access_revoked` also drops the
messages, the cached thread, the inbox row and the conversation's outbox. UI: the hidden placeholder
bubble and quote, a read-only line in place of the composer, the reason under a send refused by the room,
and a terminal state for revoked access (en + ru).
