---
level: minor
modules: [stapel-realtime, stapel-chat]
---
realtime: a socket is never opened without the credential that is due; before, a browser could open one as whoever its cookies were of

- **What was possible.** A browser attaches the origin's cookies to every WebSocket handshake. A socket sent without its
  credential was therefore signed in by those cookies, possibly as another person (another web app on the same origin, an
  account signed in from another tab).
- **Who was exposed.** Web targets only: one in bearer mode, when the session ended while a subscription was open or before it
  connected; and, in the standard cookie mode, a `RealtimeClient.subscribe` made while no account was known, a chat thread
  opened then included. Bearer mode on the web is `SessionConfig(mode = BearerTokens)`, or a `SessionManager(…)` created
  without a mode, or a hand-built `ClientInfo` of another platform: check these three (from this release on only the first is
  bearer mode in a browser, see "in a browser a bearer session is an explicit choice of the host"). Android, iOS and desktop attach no
  cookies; there the same handshake was only refused.
- **What to do.** Nothing with `sessionModule()` and `realtimeModule()` when the page and the API share an origin and the
  server is current. **If a web app's API is on another origin, or its server does not report the check, the account is not
  named to it by itself**, and it cannot refuse cookies that another tab has changed. First the server checks the
  account and has `X-Stapel-Expected-Account` in its `Access-Control-Allow-Headers` (without it the browser refuses every
  request that names the account), then set `NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("chat" to true)))`; sockets then carry
  `?expected_account=`. `ExpectedAccountServices.states` shows what is on.
- If you subscribe yourself, handle `StreamState.Refused` with `RealtimeRefusal.Session`: it now also comes at once, without a
  handshake, while nobody is signed in. A cookie subscription made before the account was known opens by itself once it is, and one whose account signed out
  once that account is back; after a new sign-in with bearer tokens call `reconnect()` or subscribe again.
- A `RequestAuthenticator` of your own: "no credential" no longer opens an anonymous socket, bind `RequestAuthenticator.None` for
  an app without sessions; and a `SessionCredential.Cookies` must carry its `accountId`, without one no socket opens.
- A bearer subscription belongs to the account it was made as (`SessionCredential.Bearer.accountId`): left open across a change
  of accounts it ends as `Refused(Session)`, and no longer reconnects with the next account's token. Subscribe again.
- A `RealtimeTransport` that throws ends the stream as `Refused(Protocol)` and is logged as an error; the exception used to reach
  the app's scope and the stream stayed `Connecting`. `RealtimeDependencies` has a new last parameter, `logger` (default: none;
  `realtimeModule()` passes the app's).
- `KtorRealtimeTransport` throws in a browser when it is given a bearer, which it could only drop. Use
  `platformRealtimeTransport()` there. With cookies it works as before.
- A bearer at its expiry is refreshed after a failed handshake, before the next attempt: a browser never says that the server
  refused it, and the client went on offering the expired one. A refresh without a verdict signs nobody out.
- Chat: a thread that was still loading when its account signed out or changed opens no socket; it connects when the same account
  is back while it is still open. A host that builds `ChatConfig` itself passes `viewerChanges` for that.
