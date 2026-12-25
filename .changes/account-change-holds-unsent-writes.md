---
level: minor
modules: [stapel-wire, stapel-auth, stapel-runtime, stapel-network, stapel-session, stapel-cache, stapel-cache-session, stapel-realtime, stapel-push, stapel-testing, stapel-chat, stapel-chat-ui, stapel-cdn, stapel-profiles, stapel-workspaces, stapel-notifications-push]
---
Upgrade: new required members of public types: `DeferredWrite.accountId` (stamp it with `cache.bind(spec).accountId`), `BoundEntry.accountId` and `SessionCredential.accountId` for your own implementations, and the `accountId` argument of `OutboxEntry`. `deliver { }` returns `Delivery` (`Settled(result)` or `Held(error)`). A custom `RequestAuthenticator` that serves deferred writes names the account on its `SessionCredential`. Writes name their account to the services that say they check it (`capabilities.expected_account` at `<prefix>api/version/`); where that address is not public, turn it on with `NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("chat" to true)))`, else nothing is sent. A web app whose API is on another origin must allow `X-Stapel-Expected-Account` there (`Access-Control-Allow-Headers`) before its services report the flag: otherwise the browser refuses every write. `expectedAccount = null` turns it off.

Session: a cookie session looks whose the browser's cookies are when the tab or window is back in front or the network returns (one status call, at most every `SessionConfig.returnProbePause`), and compares the account on every refresh, status call and `recheck()`. Another account ends the session with `AccountChanged`.

Network: a call belongs to the account that made it. A call that another account's sign-in overtakes is not sent, and `DeferredWrite.deliver` answers `Delivery.Held` instead of sending one account's write as another. Writes name their account in `X-Stapel-Expected-Account` (reads, sign-ins and the refresh do not); after `error.409.account_mismatch` the session is asked whose it is, and the write is repeated once only if it is still the same account.

Cache: when another account takes over, the `local` entries of the one before are kept for it (`WipeTarget.Account(id, keepLocal = true)`) and are back when it signs in again. `BoundEntry.accountId` says whose an entry is. `ManagedStapelCache.setAccountUnstored(id)` names an account whose partition does not open; `CacheSessionBinding` uses it, so what such an account queues is still sent as it.

Chat: unsent messages wait for their writer when another account takes over, and are sent as nobody else.

Realtime: a socket names its account in the query parameter `expected_account` (`RealtimeConfig.expectedAccountParameter`), and under a cookie session every failed open, as well as close codes 4409 and 4400, first asks the session whose it is: nothing is reopened as an account that is gone, and nothing before there is an answer. An open socket is closed when the session becomes another account's or nobody's.
