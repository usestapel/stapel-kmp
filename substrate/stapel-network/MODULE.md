# stapel-network — module map

## Provides
- `StapelTransport(deps, config, authenticator, verification, plugins, transport): ApiTransport` —
  the pipeline. `NetworkDependencies`, `NetworkConfig`, `RetryPolicy`, `TimeoutPolicy`, `ConnectionPolicy`,
  `CertificatePins`.
- Seams: `RequestAuthenticator` (+ `RefreshVerdict`; implemented by `stapel-session`),
  `VerificationHandler` (+ `VerificationOutcome`; implemented by the auth domain), `NetworkPlugin`
  (+ `RequestContext`, `Recovery`, `CallEvent`; optional capabilities such as `stapel-captcha`).
- The wire: `HttpTransport`, `WireRequest`, `WireBody`, `WirePart`, `WireOutcome`, `FailureCause`;
  `platformTransport(pins, cookieOrigins, connections, clock)`.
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
- **Deferred writes.** `DeferredWrite` (`stapel-wire`) is a write kept to be sent later, with the account and the workspace it
  was made in; its storage is a `local` cache entry (`stapel-cache`), and `accountId` is that entry's `BoundEntry.accountId`.
  `deliver { … }` sends it as those two and answers `Delivery.Settled(result)`, or `Delivery.Held(error)`: the session is not
  the maker's (nothing was sent), or the server said so. A held write is kept as it is and tried again when its maker is
  back; it is neither refused nor dropped.
- `ExpectedAccount(header, mismatchCode, services, whenUnknown)` (`NetworkConfig.expectedAccount`; null = off), and
  `ExpectedAccountSupport` (bind your own in Koin to answer for a service otherwise than by its version address; looked up with the first question, so it may need the bare transport or the session): see "Whose request it is".
- `ExpectedAccountServices` (bound by `networkModule()`): the one switch per service of the header and of the sockets' query
  parameter; `states: StateFlow<Map<String, ExpectedAccountState>>` shows it (`Active`, `InactiveNotReported`,
  `InactiveUnknown`, `InactiveCrossOrigin`, `ForcedOn`, `ForcedOff`, `HostHeaderRemoved`), for the app's own capabilities screen.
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
  engine default turns it on; the stale keep-alive test shows the default re-sends a POST). OkHttp's own repetition after a 503
  with `Retry-After: 0` is off too: the header is taken away, and the call fails without `retryAfter`. A 3xx is
  returned, never followed (it would carry the bearer elsewhere). One exception, in a browser only, where a redirect is an
  opaque status 0 that nobody can follow by hand: a `GET` download with `WireRequest.browserFollowsRedirects` lets
  `fetch` follow (any other method is refused). It is never sent with `credentials: "include"`: in cookie mode the page's
  own origin gets the cookies, an origin the redirect leads to gets none, and with an API on another origin than the
  page's the redirect stays unfollowed. A current browser drops `Authorization` when a redirect leaves the
  origin (`BrowserTransportTest` reads what the second origin received, in Chrome 141); older ones kept it (reported to be
  dropped since Chrome 119, Firefox 111 and Safari 16.1). With an API on another origin than the page's, a redirect to a third origin
  arrives with `Origin: null`: that server must answer `Access-Control-Allow-Origin: *`. Android, iOS and the desktop ignore the flag.
- **Kept connections** (`KeptConnectionsTest`, on real sockets, desktop and Android host; the whole app in
  `AssembledConnectionsTest`, stapel-app). Two limits, both in `NetworkConfig.connections`:
  - `keepIdle`, 30 s: how long a connection waits for a read. Under the common server limits of 60, 65 and 75 s. A server that
    closes sooner costs a read one lost attempt, not an error: when an exchange fails, every idle connection of the pool is
    dropped, so the repetition is never sent on one that was idle at that moment, and the first one after a closed kept
    connection does not wait. A host whose server keeps connections longer may raise it.
  - `keepIdleForWrites`, 4 s: how long a connection may have been idle and still carry anything but a `GET` or `HEAD` over HTTP/1. Under
    the shortest common server limit (5 s). A write is not repeated, so it must not meet a closed connection. The price is a
    new connection (TCP and TLS, two round trips) for the first write after a pause; a host whose server keeps
    connections longer may raise it, below the server's limit.
  - Over HTTP/2 `keepIdle` applies to writes too: a server that closes says so (GOAWAY), and the client hears it while idle.
  - What no limit excludes: the server closes while the request is on its way, or the connection went silent (a NAT forgot it, no
    GOAWAY, no FIN; `KeptHttp2Test`). A read goes again, but over HTTP/2 it can meet the same dead connection while parallel
    calls still use it, and then fails too; a write ends as `ConnectionFailed` or, after `TimeoutPolicy.socket`,
    `Timeout`, which the person sees, and is never sent twice.
  - The pool's timer stands still while the device sleeps: when the injected `Clock` shows such a pause, the pool is emptied.
  - **iOS and the browser** pool by themselves and take no setting; `NSURLSession` leaves a closed connection alone, repeats a
    read lost to the close by itself, and reports a lost write as `ConnectionFailed` without repeating it (`KeptConnectionsIosTest`). The picture client keeps OkHttp's own pool and retries (it only reads).
- **A lost connection is not a repeated write.** A request written to a connection the server had closed looks exactly like
  one whose answer was lost, so a write (the token refresh included) then fails once and is not repeated. "Provably not
  sent" on OkHttp is the event listener's word: writing the request never began.
- **"Offline" is said by a call that gave up**, once, not by an attempt: without an OS observer (desktop) the report marks the
  device offline, and the call's own next attempt would be refused. On a desktop a name that does not resolve, or a missing route, while no
  interface has an address beyond the device itself is `Offline` at once, without another attempt (not on Android, where that is also
  the moment between Wi-Fi and mobile); a virtual interface with
  an address (a VPN, a container bridge) hides that, and the call makes all its attempts. A kept connection that turned out to be closed or silent is
  not reported at all.
- **The cause of a failed attempt is in the log**: `StapelLogger`, tag `stapel.network`, `<operation id>: attempt <n> failed, …:
  <exception>: <message> (kept connection | new connection | connection unknown)`; Info when the call goes on, Warn when it gives up. URLs in a
  message are cut after the host, and the message of anything but an I/O fault is left out (it may quote a header), as is a protocol error's (it quotes the server).
- **Upload progress reaches the caller.** `OperationCall.onProgress` travels as `WireRequest.onUpload`
  to Ktor's body progress; a multipart upload reports up to the whole body (`EngineWireTest`, per
  engine) and the pipeline hands the listener over (`PipelineTest`).
- **Recover once.** Per logical call each recovery fires at most once: refresh on a 401 that
  carried a token, step-up on a 403 with a `verification.challenge_id`, each plug-in. A second 401
  is `Unauthenticated`. A refresh that reached no server (`RefreshVerdict.Unavailable`) fails the call
  as `ConnectionFailed`; one the server answered without renewing (`RefreshVerdict.Deferred`: 5xx, 429)
  fails it with that answer (`Unavailable`/`ServerFault`/`RateLimited` with its `retryAfter`), never as a
  connection problem; any other answer to the refresh (a 404 of a wrong address) is not the call's own and fails it as
  `Unexpected`, naming the status; none of them signs out or replays the call. Recoveries do not consume transport attempts.
- **What a person typed is never sent twice** (`Refused401Test`, `Cases401Test`). The code of a 401 decides: a refused credential
  (`error.401.unauthorized`, `sign_in_required`, `qr_auth_required`; the server says so before it reads the body) renews the session and
  repeats the call once, a refused proof (`invalid_credentials` and the like) never does. With no code or an unknown one an operation marked
  `OperationSpec.checksProof` is not repeated and any other is; the caller gets the server's own code and the session stays.
  Nor is a marked operation repeated after a lost answer (a timeout, a drop, a 5xx, a 429), a `GET` with a one-time token included:
  the caller gets that transport failure, not "invalid link", and does not know whether the token was used. Only what surely never
  left goes again. The known codes are held to `contracts/*/errors.json` (`Known401CodesTest`): a renamed or new 401 code fails there.
- **A call is bound to the session it started under.** `SessionCredential.session` names the session (the
  session's generation) that issued a credential; the pipeline remembers it from the first attempt and sends
  no later attempt (a 401 recovery, a transport retry, a step-up or plug-in retry) under another one: a call
  whose session ended (sign-out, or another account signed in meanwhile) fails as `Unauthenticated`, its body
  never leaves under the new account's token. `RequestAuthenticator.refresh(SessionCredential)` carries the
  session to the implementation (`RefreshVerdict.SessionEnded` for an ended one); the `String` form is
  unbound (`PipelineSessionTest`, in stapel-session).
- **Whose request it is** (`CallIdentityTest`; `IdentityWatchTest` in stapel-session). `RequestAuthenticator.caller()` is asked
  when the call is made, before anything suspends; a cookie session answers it, because its credential changes hands
  without the client. In every mode `callerWhenReady()` is asked before the first credential, and no attempt of a call begun
  under a session carries another one's: it sends nothing (`Unauthenticated`, no envelope). What is open to a visitor
  (`Optional`) and was not sent yet goes on as nobody's: with a bearer without a token, on every attempt; under cookies a read
  only, without the header, and only while nobody follows the person (`isSucceeded()`: the next account is signed in, or is
  being named). A read open to a visitor that was sent and answered 401 (the access cookie ran out, and the call names its account) is
  renewed and repeated once; when the refresh is refused the session ends and the read goes on as nobody's in the same way; when the
  refresh gets no answer it fails as `ConnectionFailed`, which is transient. After `error.403.refresh_origin_unproven` or an offline
  sign-out the person's own leftover cookies may still travel with a public read: the browser attaches them. A visitor's call, begun with nobody signed in, goes on after a
  sign-in. The same account signed in over its own session (a guest who became a member and kept the id) is the same session here:
  `SessionCaller.session` stays. Under `CallAccount`
  (every deferred write) the credential's `accountId` must be that account, in both modes and also for an `Optional`
  operation, and the call first waits for an identity question that is open (`settleIdentity()`).
- **No bare calls under `CallAccount`.** A transport without a session (`NetworkQualifiers.Bare`, `noSessionsModule()`) cannot
  make a call as an account: it sends nothing and answers `TransportFailure.Unexpected` naming the call, logged as an error.
  It is not `Unauthenticated`, so `deliver { }` settles it instead of holding the write for a session that never comes.
  `AuthRequirement.None` calls go out as ever. To ask whose the cookies are inside a delivery, call `SessionManager.recheck()`:
  when they are another account's the session changes hands and the write is held. Without a verdict (a 5xx) nothing changes, and the write goes.
  A custom authenticator that never has a credential is not recognised as such: its deferred writes are answered `Held` for ever.
- **The expected account.** `X-Stapel-Expected-Account: <the account the call was begun under, as the server gave it>`, to the
  credential origins only. **Under cookies** every call begun under a known account carries it, reads and `Optional` operations
  included: the browser attaches the cookies when it sends, and only the server sees whose they are then. **With a bearer** the
  mutations under `CallAccount` and those that are `AuthRequirement.Required`; its reads do not, the token names its owner. **Never**
  the `Optional` operations of `auth` made at once: every sign-in, the token refresh and "who is signed in" are among them,
  and they are what changes the account. Whatever such an operation does **for the signed-in account** goes under `CallAccount`:
  `stapel-auth` does so when it proves a contact, and a call of your own to one of them must too. A sign-out goes under `CallAccount`, so it carries it. Without a known id nothing is sent. A call or a plug-in cannot set or change it: a header the app set itself is taken off,
  on any call and on the bare transport too, with one warning a service and `HostHeaderRemoved` in `ExpectedAccountServices.states`.
  The mark stands over the service's other state until the process ends and changes nothing about what is sent. A `StapelTransport`
  you build yourself without the app's `ExpectedAccountServices` (`expectedAccount = get()`) logs the warning, but its mark is not in the
  app's `states`. With a `header` name of your own, a header under the default name is not reported. With
  `expectedAccount = null` the header is the app's own and stays on calls to the API's origins. `error.409.account_mismatch` goes to
  `RequestAuthenticator.recheckIdentity` (the session asks whose it is, without the header): still this account, the call
  is repeated once; anything else, no answer included, ends it as `Unauthenticated` with the envelope.
  `error.400.expected_account_invalid` is the operation's own refusal. The sign-out of a cookie session that has ended here goes over the bare
  transport and names that account by the same rules; a mismatch there ends it as `Unauthenticated`, and nobody is asked.
  A 401 is refreshed and repeated with the same header.
- **Which services get it** (`ExpectedAccountServicesTest`). In a browser every service on the page's own origin, without asking:
  there is no preflight, and one that does not know the header ignores it. Outside a browser a service whose
  `GET <prefix>api/version/` says `capabilities.expected_account: true`. **A service on another origin than the page never gets it by itself** and is not asked: it
  needs `Access-Control-Allow-Headers: X-Stapel-Expected-Account` and then `ExpectedAccount(services = mapOf("chat" to true))`;
  only the host knows of the first, and without it the browser refuses every request there, reads included. `services` decides for a module
  either way without asking. `whenUnknown = true` adds the services that gave no answer, not the cross-origin ones.
- **Unread means not sent, and said so**: a 404 for a non-staff caller, no answer, or a module with a base URL of its own, whose
  version address cannot be derived, is `InactiveUnknown`, logged as a warning once a service (as `InactiveCrossOrigin` is).
- **What a call waits for.** The address is asked with the first call that would name an account, in the app's scope: once a
  process when it answers, again after a minute when it does not (5 s at most each, without a token or the header). That first
  write waits for the answer at most 1 s under a cookie session, and not at all with a bearer (it is whose it is), with
  `whenUnknown`, after an earlier question without an answer, or where the service is not asked. A write that did not get an
  answer in time goes without the header. A read never waits.
- **Your own optional writes.** With a bearer an `Optional` mutation made at once names nobody. One made for the signed-in
  person (an invitation's claim, an unsubscribe) goes under `withContext(CallAccount(accountId)) { … }`: as that account, or not sent.
- **A custom `RequestAuthenticator`** names the account on its `SessionCredential`, in bearer mode too: a deferred write (a queued
  chat message, a push token's report) is held for ever by a session that does not say whose it is.
- **One retry layer.** Transport faults: a request that provably never left is retried; a query is
  retried after a timeout/drop, 502/503/504, or a 429 whose wait ≤ `maxHonouredRetryAfter`; a
  mutation, and a query marked `checksProof`, is never re-sent once it may have arrived (no idempotency key on the backend yet).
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

## Known limits (identity)
- Between a change of the browser's cookies and the session's next look at them, a write is sent under the new cookies with
  the former account in `X-Stapel-Expected-Account`. Only a service that checks the header, and is
  sent it, refuses it: where the flag cannot be read or the service is on another origin than the page, and the host said
  nothing, that window is open; so it is for a first write whose service did not answer the version question within a second.
- **What stays open** where a service does not check the header (stapel-core before 0.108.0) or is not sent it (another origin that
  is not in `services`): everything a page does between the change of the browser's cookies and that page's next look at them is
  carried out as the account of the new cookies, writes included. The next look is the person's return to the page, a refused request or a refresh.
- **What no header is on**: pictures (`<img>`, Coil), sound and other downloads, links and navigation. The library ends a picture or
  recording when another account follows by the time it is sent; after a plain sign-out it is asked for as nobody's. Cookies that change after that are not seen.
- A service that does not check (stapel-core before 0.108.0, or one on another origin that is not in `services`) answers a read as
  whoever the cookies belong to. It is dropped with the partition when the session sees the change; answered while the session
  is asking (`settleIdentity()`: the person just came back), it is handed over after the verdict, 1 s later at most (`IdentityWatchTest`).
- Between a sign-in's answer, which sets the cookies, and the moment the account is named (the start hooks, the question whose the
  cookies are), a read made by nobody carries the new person's cookies and no header.
- A cache in front of the API: answers to requests with this header are a person's. One that keeps public answers by header
  (`Vary`) keeps one per person for a signed-in page.
- A custom `RequestAuthenticator` must name the account on its credentials (`SessionCredential.accountId`), or no deferred
  write of a named account is ever sent; and answers `callerWhenReady()` and `isSucceeded()` if its accounts change, or a call is bound to the
  first credential it gets.
