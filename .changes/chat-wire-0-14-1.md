---
level: minor
modules: [stapel-chat]
---
Chat: pinned to backend stapel-chat 0.14.1, REST schema and the new socket contract `wire.json`
together. The socket payloads and tables are generated (`stapel.chat.api.wire`: `MessagePayload`,
`ChatReadPayload`, `ErrorSendPayload`, …, and `ChatWire` with frame types, error codes, close codes, kick
reasons, socket routes and stream keys) instead of declared by hand. A socket `error` frame carrying an
outbox entry's `client_msg_id` marks that entry failed (`unavailable` keeps it waiting). stapel-codegen
emits the socket half for any brick that pins a `wire.json`.
