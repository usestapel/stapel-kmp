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
  without a mode, or a hand-built `ClientInfo` of another platform: check these three. Android, iOS and desktop attach no
  cookies; there the same handshake was only refused.
- **What to do.** Nothing with `sessionModule()` and `realtimeModule()`. If you subscribe yourself, handle
  `StreamState.Refused` with `RealtimeRefusal.Session`: it now also comes at once, without a handshake, while nobody is
  signed in. A cookie subscription made before the account was known opens by itself once it is; after a new sign-in with
  bearer tokens call `reconnect()` or subscribe again.
- A `RequestAuthenticator` of your own: "no credential" no longer opens an anonymous socket, bind `RequestAuthenticator.None` for
  an app without sessions; and a `SessionCredential.Cookies` must carry its `accountId`, without one no socket opens.
- `KtorRealtimeTransport` throws in a browser when it is given a bearer, which it could only drop. Use
  `platformRealtimeTransport()` there. With cookies it works as before.
- A bearer at its expiry is refreshed after a failed handshake, before the next attempt: a browser never says that the server
  refused it, and the client went on offering the expired one. A refresh without a verdict signs nobody out.
- Chat: a thread that was still loading when its account signed out or changed opens no socket.
