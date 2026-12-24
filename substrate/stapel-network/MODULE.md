# stapel-network — module map

## Provides
- `StapelTransport(deps, config, authenticator, verification, plugins, transport): ApiTransport` —
  the pipeline. `NetworkDependencies`, `NetworkConfig`, `RetryPolicy`, `TimeoutPolicy`, `CertificatePins`.
- Seams: `RequestAuthenticator` (+ `RefreshVerdict`; implemented by `stapel-session`),
  `VerificationHandler` (+ `VerificationOutcome`; implemented by the auth domain), `NetworkPlugin`
  (+ `RequestContext`, `Recovery`, `CallEvent`; optional capabilities such as `stapel-captcha`).
- The wire: `HttpTransport`, `WireRequest`, `WireBody`, `WirePart`, `WireOutcome`;
  `platformTransport(pins, cookieOrigins)`.
- **Picture client:** `platformImageClient(pins, sameOriginCookies = false): io.ktor.client.HttpClient`, the
  transport's engine and pins with no session: no authenticator, no `Authorization`, no cookie store; redirects
  followed. `networkModule()` binds it under `di.NetworkQualifiers.Images` (`config.pins`). In a browser under
  `SessionMode.HttpOnlyCookies` it keeps `fetch`'s same-origin credentials, so the page's own pictures get the
  session cookie; a cross-origin media host gets none (`ImageClientWireTest`, `ImageClientPinsTest`,
  `BrowserTransportTest`).
- **Credential origins:** `CredentialOrigins(origins, allowCleartext = false)` is the set of origins that receive the
  session's credentials; `di.apiOrigins(environment, modules, extraOrigins)` builds the default, the environment's own
  endpoints, and `extraOrigins` names a media or realtime host the environment has no module for. `target(url)` is the
  one decision (exact scheme, host and port of the parsed URL; userinfo, backslashes, control characters, trailing
  dots, percent-escaped or non-ASCII hosts are never a target; an `http://` origin needs `allowCleartext`, which
  `apiOrigins` sets for `Posture.Prototype` only, and a local host), and the `CredentialTarget` it returns is the only
  thing that builds a credential header (lint `StapelCredentialHeader`). Its `url` is what is sent;
  `redirectedTo(location)` keeps the credentials on the same origin only. `resolveUrl(base, reference)` resolves a
  relative link first (`CredentialOriginsTest`). The pipeline, the cookie transport, the workspace header, `ImageAuth`,
  `AudioAuth` and the realtime client all ask it.
- `ActiveWorkspace` + `WorkspaceHeaderPlugin` (order 300) and the opt-in `di.workspaceHeaderModule(headerName = "X-Workspace-Id")`:
  the app binds `ActiveWorkspace` (null = no selection); the header goes only to the environment's own endpoints (`WorkspaceHeaderPlugin(workspace, origins, headerName)`, `extraOrigins` adds more; a call to any other host never carries it) and is settled once per call, when it is made
  (`NetworkPlugin.begin`): every attempt carries it, "none" included, and a switch applies to the next call; never over a header the call set itself (`RequestContext.header` also reports the call's own header parameters) (`PipelineTest`). Off unless installed.
- `CallWorkspace(id)` (`stapel-wire`), a coroutine context element: calls made under it are about that workspace, not the selected one.
  `DeferredWrite` (`stapel-wire`) is a write kept to be sent later, with the workspace it was made in; `deliver { … }` sends
  it as that workspace. Its storage is a `local` cache entry (`stapel-cache`).
- `di.networkModule(environment, config)`; `di.NetworkQualifiers.Bare`; `di.noSessionsModule()`;
  `di.sessionAuthenticator(requiredBy)` (the bound authenticator or a named failure); `SessionSupport`.

## Session modes
- `SessionMode` (bound by `sessionModule()`), `SessionCredential` (`RequestAuthenticator.credential()`:
  `Bearer` → the pipeline sends `Authorization`; `Cookies(rotation)` → it sends nothing, the browser does;
  the 401 recovery names the credential's `stamp`), `platformTransport(pins, cookieOrigins)`,
  `cookieScopedTransport(origins, withCookies, withoutCookies)`, `di.apiOrigins(environment)`.
- **Cookie mode is scoped to the app's own API.** In `SessionMode.HttpOnlyCookies` the browser transport
  fetches the environment's endpoint origins with `credentials: "include"` and everything else with
  `"omit"`; a mutation to the API carries `X-Requested-With: XMLHttpRequest` (the backend's CSRF rule for a
  cookie-only credential, as `@stapel/auth-react` sends it). Proven in the browser against Karma's server and
  a second local origin whose CORS admits credentials (`BrowserTransportTest`: the httpOnly cookie is stored,
  sent back, unreadable by the page, cleared by the server; the second origin gets no cookie and no CSRF
  header; inversion: with `include` it would). Android, iOS and desktop refuse a non-empty `cookieOrigins`.

## Invariants (each has a test)
- **No cookie ever leaves the client** (bearer mode) (the backend reads a cookie before the bearer header):
  OkHttp has `CookieJar.NO_COOKIES`, Darwin has no cookie storage and `HTTPShouldHandleCookies =
  false`, `Set-Cookie` is dropped from every response. Proven per engine against a real loopback
  server (`src/engineTest`, runs on jvm and in the iOS simulator), with inversions showing the
  harness sees a cookie when a client keeps one.
- **Engine retries and redirects are off.** OkHttp's `retryOnConnectionFailure` is forced off (Ktor's
  engine default turns it on; the stale keep-alive test shows the default re-sends a POST). A 3xx is
  returned, never followed (it would carry the bearer elsewhere).
- **Upload progress reaches the caller.** `OperationCall.onProgress` travels as `WireRequest.onUpload`
  to Ktor's body progress; a multipart upload reports up to the whole body (`EngineWireTest`, per
  engine) and the pipeline hands the listener over (`PipelineTest`).
- **Recover once.** Per logical call each recovery fires at most once: refresh on a 401 that
  carried a token, step-up on a 403 with a `verification.challenge_id`, each plug-in. A second 401
  is `Unauthenticated`. A refresh that reached no server (`RefreshVerdict.Unavailable`) fails the call
  as `ConnectionFailed`; one the server answered without renewing (`RefreshVerdict.Deferred`: 5xx, 429)
  fails it with that answer (`Unavailable`/`ServerFault`/`RateLimited` with its `retryAfter`), never as a
  connection problem; neither signs out nor replays the call. Recoveries do not consume transport attempts.
- **A call is bound to the session it started under.** `SessionCredential.session` names the session (the
  session's generation) that issued a credential; the pipeline remembers it from the first attempt and sends
  no later attempt (a 401 recovery, a transport retry, a step-up or plug-in retry) under another one: a call
  whose session ended (sign-out, or another account signed in meanwhile) fails as `Unauthenticated`, its body
  never leaves under the new account's token. `RequestAuthenticator.refresh(SessionCredential)` carries the
  session to the implementation (`RefreshVerdict.SessionEnded` for an ended one); the `String` form is
  unbound (`PipelineSessionTest`, in stapel-session).
- **One retry layer.** Transport faults: a request that provably never left is retried; a query is
  retried after a timeout/drop, 502/503/504, or a 429 whose wait ≤ `maxHonouredRetryAfter`; a
  mutation is never re-sent once it may have arrived (no idempotency key on the backend yet).
  TLS rejections are never retried. Full-jitter exponential backoff.
- **Session wiring is declared, never inferred.** The authenticated `ApiTransport` takes the bound
  `RequestAuthenticator` or fails naming the fix; there is no silent `RequestAuthenticator.None`.
  `networkModule()` contributes a `GraphCheck`: a graph with no `SessionSupport` (`sessionModule()` or
  `noSessionsModule()`) fails `stapelKoin` at start, listing every library that declared
  `requiresSession(...)`; `noSessionsModule()` beside such a library fails the same way
  (`stapel-app`'s `AssembledSessionTest`, `stapel-audio-platform`'s graph test).
- `X-Request-ID` is the same on every attempt of one call; the echoed id ends up on the error.
- `Offline` (from `Connectivity`) short-circuits without sending; every outcome reports
  reachability back.

## What not to do
- Do not install Ktor `Auth`, `HttpRequestRetry`, `HttpCookies` or `ContentNegotiation` anywhere:
  the pipeline is the only place these decisions are made.
- A token refresher must use the bare transport (`NetworkQualifiers.Bare` / an authenticator-less
  `StapelTransport`), never the authenticated one.
- Do not add an `Idempotency-Key`; the backend has none (a contract gap, not a client feature).

## Not covered here (stated, not hidden)
- Certificate pinning is wired into both engines (OkHttp `CertificatePinner`, Ktor Darwin
  `CertificatePinner`) but **no test proves a mismatch on a real TLS socket** (the in-process
  test server has no TLS). Mismatch classification is by exception shape.
- Downloads are buffered in memory (`BinaryBody` over the whole body), not streamed.
- OkHttp on an Android device or emulator is not exercised (no system image on the workstation);
  the JVM run covers the same OkHttp code (one source set compiled for both).
