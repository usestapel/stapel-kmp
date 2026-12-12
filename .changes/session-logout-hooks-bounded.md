---
level: minor
modules: [stapel-session, stapel-cache-session]
---
Session: logout hooks run concurrently under one budget. `SessionConfig.logoutHookTimeout` (3 s) bounds all
`LogoutHook`s together: a hook that hangs is cancelled (or abandoned if it ignores cancellation) and the
sign-out goes on, where one hanging hook used to hold every later hook and the state change forever. The order is
now: tokens dropped, vault cleared, hooks (concurrent), state published, `SessionEvent.Ended`; the next `adopt`
waits for the teardown, and a rotation of an ended session never joins another session's refresh. Hooks that
relied on running in registration order must not (the cache wipe is one such hook, independent of the others);
hooks must cancel in-flight work, not wait for it (MODULE.md).
