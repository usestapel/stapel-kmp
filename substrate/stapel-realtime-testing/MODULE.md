# stapel-realtime-testing — MODULE.md

Test kit; never a main dependency.

- `FakeRealtimeServer` implements `RealtimeTransport`. `open()` suspends until the test takes the attempt
  with `nextConnection()` (or `pendingConnection()` to assert that none was made) and answers it: `accept()`,
  `reject(status)` (a backend closing before `accept`), `fail()` (no answer).
- `FakeConnection`: `request` (URL, headers, `bearer`), `push(text)`, `close(code, reason)`
  (`null` = died without a close frame), `awaitFrame()` / `awaitHello()` / `pendingFrame()` for what the
  client sent, `closedByClient`.
- `ServerFrames` writes frames exactly as the backend substrate does: journal frames carry `seq`,
  signals and protocol frames do not.

Invariants: single-threaded use (a test dispatcher); no timers of its own — time is the test's.
Do not: script protocol behaviour here that the backend does not have; a fake that is kinder than the
server makes the client look correct.
