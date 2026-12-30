# stapel-permissions — module map

## Provides
- `PermissionKind` — an open class, equal by id (`PermissionKind("acme.nfc")` for an app's own kind).
  The predefined kinds are not declared here: each is an extension on `PermissionKind.Companion` in its
  per-kind artifact (`stapel-permissions-{notifications,microphone,camera,photos,location,contacts,
  calendar,bluetooth,motion,tracking}`; `PhotosPick` in `stapel-permissions-platform`), which carries its
  platform handler — see stapel-permissions-platform's MODULE.md, "Linking per kind".
- `PermissionStatus` as data: `Granted(limits)` (`GrantLimit.LimitedSelection` / `Approximate` /
  `Provisional` / `WriteOnly`), `CanAsk`, `Denied` (only the settings help), `Restricted` (policy),
  `Unsupported(reason)` (`NotNeeded` / `NoSuchPermission` / `Undetectable`; `allowsUse` is true), and
  `Misconfigured(missing)` — the app lacks the declaration the system needs before it may ask (an iOS
  usage string, an Android manifest entry): nothing is asked, the missing keys are named; `Unknown`: the
  system did not answer in time. Neither a refusal nor "not asked yet": nothing is shown, ask again later.
- `PermissionScenario` (id, kind, `ScenarioPurpose`, `PromptTexts` string keys per `PromptStep`, icon
  id, `PromptCooldowns` — 24 h each by default —, `maxAsks`, `explain`).
- The pure machine `decide(scenario, status, record, now, afterRefusal)` →
  `Show(step)` / `AskSystem` / `Proceed` / `Suppressed(reason)`, and `reconcile(record, status)`.
- Persisted state: `ScenarioRecord` (last shown per step, ask count, refusal-step count, never),
  `PermissionPromptState` (records per scenario + the system's last refusal per kind, `SystemAnswer`;
  a tolerant text form `encode`/`decode`), `PermissionPromptStore`, `InMemoryPermissionPromptStore`.
- Seam: `PermissionPlatform` (`status(kind, previous)`, `request(kind, previous)` →
  `PermissionRequestResult(status, prompted)`, `openSettings(kind)`), `PermissionPlatform.None`.
- `SystemPermissions` (platform + the refusal memory; the bare system prompt — what adapters use) and
  the controller `Permissions`: `request(scenario)`, `nudge(scenario)`, `status(kind)`, `prompt`
  (`StateFlow<PermissionPrompt?>`, the prompt to draw; `PermissionPrompt.answer(PromptChoice)`),
  `hold()` (a transient message holds prompts back), `attachHost()`; `PermissionOutcome`
  (`Granted` / `Denied` / `Dismissed(step, never)` / `SettingsOpened` / `Suppressed(reason)`).

## The decision table (every cell is a test: `DecisionTableTest`)

| status \ purpose | Essential | Opportunistic |
|---|---|---|
| Granted (any limits), Unsupported | Proceed | Proceed |
| Misconfigured | Suppressed(Misconfigured) | Suppressed(Misconfigured) |
| Restricted | Suppressed(Restricted) | Suppressed(Restricted) |
| Unknown | Suppressed(NoAnswer) | Suppressed(NoAnswer) |
| CanAsk | Show(Ask) — or AskSystem without `explain` / for provisional notifications; never suppressed | Never → Suppressed(Never); `asks ≥ maxAsks` → Suppressed(MaxAsks); Ask shown < `cooldowns.ask` ago → Suppressed(Cooldown); else Show(Ask) / AskSystem. Never shown = at once |
| Denied | Show(DeniedSoft), every time, no evolution | Never → Suppressed(Never); first refusal step → DeniedSoft, later → DeniedDestructive, each after its cooldown since the last refusal step (skipped right after a system refusal in the same request) |

**Essential vs opportunistic is the key distinction.** Essential = the person tapped something that
cannot work without the permission: it is never suppressed by a cooldown, a cap or "don't show again"
(the person asked). Opportunistic = a nudge after an event: each scenario has its own cooldown per
step (no cooldown shared between scenarios), the refusal evolves soft → destructive, the destructive
step offers "don't show again" for this scenario only.

## Invariants (tests in `src/commonTest`, run on jvm, Android host and the iOS simulator)
- No global cooldown: two scenarios of one kind are independent; the first trigger shows at once.
- A permission that allows use again (granted in the settings) resets the refusal evolution and
  "never"; ask counts stay.
- One prompt at a time: `request` queues in call order; `nudge` is `Suppressed(Busy)` while a prompt
  is on screen or waiting. A held prompt (`hold()`) waits until every hold is closed.
- Without a host (`attachHost()`), an opportunistic prompt is `Suppressed(NoHost)`; an essential one
  asks the system directly (or answers `Denied` at a refusal step).
- After "continue", the system is asked; a refusal for good continues with the refusal step at once;
  a refusal the system will ask again after (Android's first) ends as `Denied(CanAsk)`.
- Android cannot tell "never asked" from "refused for good" without having asked once: the system's
  last refusal per kind (`SystemAnswer.MayAskAgain` / `Final`) is kept in `PermissionPromptState` and
  passed to the platform as `previous`; a request that could not be shown records nothing; a status
  that allows use forgets it.
- **A status query is bounded, a prompt is not** (`SilentSystemTest`). `SystemPermissions.status` waits at most
  `statusTimeout` (default 5 s: a healthy system answers in milliseconds, a loaded one in 2–3 s, and a person
  should not look at a spinner longer), then answers `Unknown`; `request` and `nudge` end as
  `Suppressed(NoAnswer)`, with nothing shown and nothing recorded (no ask counted, no cooldown started). The
  limit also holds for the status reads inside a request. The system's prompt, the layer's own prompt and the
  way back from the settings have no limit: a person may take any time.
- A late answer is not lost: `SystemPermissions.statuses` (a flow of the last answer per kind) takes it, unless
  a newer question or the prompt was answered first. A second callback, a callback after the caller is
  gone and a late failure do nothing. At most 4 questions per kind stay open without a caller.
- Nothing here asks again on its own: the next `status` / `request` / `nudge` does.
- Time comes from the injected `Clock`, storage from the injected store; nothing ambient.

## The browser (a wasm target is coming; nothing here precludes it)
The core uses coroutines only. A web `PermissionPlatform` maps: `status` → the Permissions API
(`navigator.permissions.query({name})`: `granted` → Granted, `prompt` → CanAsk, `denied` → Denied;
names without a query → Unsupported(Undetectable)); `request` needs a user gesture — the prompt's
primary button **is** that gesture, so the web implementation must call the request inside the click
(an `explain = false` scenario cannot ask on the web from a non-gesture context); `denied` can only be
changed in the site settings and there is no API to open them (`openSettings` → false; the soft step's
copy should say where); notifications on iOS Safari exist only for a web app added to the home screen
(Unsupported(NoSuchPermission) otherwise). The decision machine, state and controller are unchanged.

## What not to do
- Do not ask the system from app start; call `request` from a deliberate act, `nudge` after an event.
- Do not share a cooldown between scenarios; give each entry point its own id.
- Do not treat `Unsupported` as a refusal; it allows use and says why.
- Do not treat `Unknown` as a refusal or as "can ask": keep the screen usable, ask at the next act.
