---
level: minor
modules: [stapel-network, stapel-session, stapel-chat]
---
Upgrade:

- New value for an exhaustive `when`: `ExpectedAccountState.HostHeaderRemoved`. No new required members.
- **An app that sets `X-Stapel-Expected-Account` itself must stop.** The library takes the header off every call and sends its own, on writes and in a cookie session on reads too, to the services that are told. It now says so: one warning a service, and `HostHeaderRemoved` in `ExpectedAccountServices.states` in place of the service's own state. Remove the header, then read the state: where it is one of the `Inactive` ones, `ExpectedAccount(services = mapOf("chat" to true))` turns the check on, for an API on another origin only after its `Access-Control-Allow-Headers` names the header.
- **Do not call the bare transport (`NetworkQualifiers.Bare`) inside `deliver { }` or `withContext(CallAccount(…))`.** It has no session, so the call is not sent, as before. To ask there whose the session is, call `SessionManager.recheck()`, or nothing at all: every write is already sent as its maker or held.
- **`deliver { }` answers `Delivery.Settled` where it answered `Held`** when such a bare call fails in it: `Settled(Err)` with `TransportFailure.Unexpected`. A queue of your own that deletes an entry on any `Settled` would lose the write. Keep the entry on `Unexpected`, mark it failed and tell the person: the write was not sent.

Network: a call that needs or may carry a credential, made on a transport without a session inside `CallAccount`, fails at once with `TransportFailure.Unexpected` naming the call and what to use, and is logged as an error. As `Unauthenticated` it was held, and a queue whose delivery asked such a question first waited for ever. Nothing is sent in either case.

Session: `SessionManager.recheck()` works inside `deliver { }`. Its question was refused there like a call of the write's account, and the session stayed as it was.

Chat: a queued message or recording that fails with `TransportFailure.Unexpected` (an error of the app's own) is marked failed and can be sent again by the person, instead of being tried again without end.
