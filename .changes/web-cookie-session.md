---
level: minor
modules: [stapel-network, stapel-session, stapel-realtime, stapel-realtime-testing, stapel-auth]
---
The web session: httpOnly cookies, and the realtime client in the browser.

- network: `SessionMode` (`BearerTokens` on Android, iOS and desktop; `HttpOnlyCookies`, the default for
  `ClientPlatform.Web`) and `SessionCredential` (`Bearer(token)` / `Cookies(rotation)`, each with a `stamp`).
  `RequestAuthenticator.credential()` (new, defaults to the bearer); the pipeline sends `Authorization` for a
  bearer only, and a 401 names the credential's stamp to `refresh`. `platformTransport(pins, cookieOrigins)`:
  in a page, `credentials: "include"` for the listed origins and `"omit"` for every other; Android, iOS and
  desktop refuse a non-empty set. `cookieScopedTransport(origins, withCookies, withoutCookies)` routes by
  origin and adds `X-Requested-With: XMLHttpRequest` to mutations to those origins (the backend's CSRF rule
  for a cookie-only credential). `networkModule()` builds the transport for the bound `SessionMode`;
  `di.apiOrigins(environment)`.
- session: `SessionConfig.mode` (null: the environment's platform decides in `sessionModule()`, bearer in
  the plain factory) and `SessionConfig.cookieProbe` (`WhenHinted` | `Always` | `Never`);
  `SessionDependencies.hint` (`SessionHint`, `platformSessionHint()`: the page's readable `stapel_auth_hint`).
  In cookie mode the manager keeps no token and never touches the vault; it reads kind, account and expiry
  from the claims of the pair the answer's body held, refreshes through `TokenRefresher.refreshCookies()`
  (new, default `Transient`), and a hinted start probes the refresh endpoint. Every rule holds (single-flight,
  compare-before-rotate on the rotation, three outcomes, proactive refresh, the logout order).
- auth: `AuthTokenRefresher.refreshCookies()` posts `/token/refresh/` without a body; sign-in, guest,
  logout and refresh of the user work in both modes.
- realtime (breaking): `SocketRequest(url, headers: Map<String, String>)` → `SocketRequest(url, bearer:
  String? = null)`; each transport chooses the channel (a header on OkHttp and iOS, the `bearer` subprotocol
  pair in a page; a cookie session sends nothing and the browser attaches the cookie). The browser transport
  is a real `WebSocket`: close codes and reasons reach the client; a refused upgrade is `Failed`.
- realtime-testing: `FakeRealtimeServer` reads `SocketRequest.bearer`.
