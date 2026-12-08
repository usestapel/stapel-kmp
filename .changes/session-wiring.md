---
level: minor
modules: [stapel-di, stapel-network, stapel-session, stapel-realtime, stapel-audio-platform, stapel-image-compose, stapel-app, stapel-auth, stapel-cdn, stapel-chat, stapel-notifications, stapel-profiles]
---
Session wiring is declared, never inferred: a graph that forgets it fails at start by name instead of sending
protected calls without a token.

- `stapel-di`: `GraphCheck` (contributed whole-graph rules; `stapelKoin` runs them before eager creation and
  closes the application when one fails), `SessionRequirement` and `Module.requiresSession(library)`.
- `stapel-network`: the authenticated `ApiTransport` takes the bound `RequestAuthenticator` or fails
  (`sessionAuthenticator(requiredBy)`); no silent `RequestAuthenticator.None`. `noSessionsModule()` declares an
  app without sessions; `SessionSupport`. `networkModule()` fails the start when neither `sessionModule()` nor
  `noSessionsModule()` is installed, and when `noSessionsModule()` sits beside a library that requires a session,
  naming the libraries. Breaking: a hand-wired graph with `networkModule()` adds one of the two.
- `stapel-session`: `sessionModule()` declares `SessionSupport.Sessions`; a graph without a `TokenRefresher`
  fails at start naming the sign-in brick or `noSessionsModule()`.
- `stapel-realtime`, `stapel-audio-platform` (with `authHosts`): the authenticator is the bound one or a named
  failure, never an anonymous fallback.
- `stapel-image-compose`: `stapelImageLoader`'s `auth` has no default (breaking): pass
  `ImageAuth(sessions.authenticator, hosts)`, or null for an app without sessions.
- `stapel-app`: `StapelAppBuilder.withoutSessions()`; the assembled-session gate `AssembledSessionTest` (every
  brick with protected calls: 401 → one refresh → retry; concurrency; upload re-send; refresh without an answer
  vs a rejected one).
- Bricks `auth`, `cdn`, `chat`, `notifications`, `profiles` declare `requiresSession`.
- A refresh the server answered without renewing (5xx, 429, another non-401 status) no longer reads as
  "check your connection": `RefreshVerdict.Deferred(failure)` (new, `stapel-network`; breaking for an exhaustive
  `when`), `RefreshOutcome.Transient.answer` (`stapel-session`), filled by `AuthTokenRefresher` (`stapel-auth`).
  The call fails with the server's answer (a 429 keeps its `retryAfter`); the session stays; the call is not
  replayed. A refresh that reached no server stays `Unavailable` → `ConnectionFailed`.
