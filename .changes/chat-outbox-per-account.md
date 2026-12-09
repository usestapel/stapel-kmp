---
level: patch
modules: [stapel-chat]
---
The chat outbox is the signed-in account's, read from the cache every time.

- It was read once and kept in memory: a thread opened before the session named the account (a reload, a cold
  start on a deep link) kept an empty outbox for the process, never showed or sent the stored entries, and the
  next send overwrote them; after a switch of account the previous account's entries stayed in memory and were
  written into the next account's partition.
