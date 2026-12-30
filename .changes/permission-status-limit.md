---
level: minor
modules: [stapel-permissions, stapel-permissions-platform, stapel-permissions-notifications, stapel-push, stapel-push-testing, stapel-push-ui, stapel-push-firebase, stapel-audio-platform, stapel-chat-ui]
---
Upgrade:

- **Two new members of sealed types: an exhaustive `when` over `PermissionStatus` or `SuppressReason` needs a branch for each.** `PermissionStatus.Unknown`: the system did not answer in time. `SuppressReason.NoAnswer`: a `request` or `nudge` ended because of it. Neither is a refusal or "not asked yet": show no prompt and no "open the settings", keep the screen usable, ask again at the person's next act.
- An app with its own copy of `StapelFirebasePush.swift` takes the new one: the settings query after the prompt could keep `requestPermission` waiting for ever.
- `Permissions(platform, store, clock)`, `SystemPermissions`, `firebasePushProvider` and `PushState` have a new optional parameter. Source stays compatible; rebuild what was compiled against the former version.
- A browser test of your own that reads a status under `runTest` gets `Unknown`: virtual time passes the limit before the page's promise settles. Read it in `withContext(Dispatchers.Default)`.
- A `PushProvider` of your own may override `knownPermission()` and `requestKnownPermission()` (null = the OS did not say) and `permissionAnswers` (answers that came later). The defaults call `permission()` and `requestPermission()`, so a provider written from scratch stays as it is. **A wrapper, `object : PushProvider by inner`, that overrides `permission()` or `requestPermission()` must now override `knownPermission()` or `requestKnownPermission()` too**: the controller calls those, and without an override they go straight to `inner`. On a return to the foreground the permission is now read beside the controller's other calls: a provider or a fake of your own that keeps state in it must be safe to call from several threads.

Permissions: a status query ends within 5 seconds on every platform (`permissionsModule(statusTimeout = …)`, `SystemPermissions.statusTimeout`). iOS's `getNotificationSettings` sometimes never calls back, and an app that waited with it waited for ever. An answer that comes later reaches `SystemPermissions.statuses`, a flow of the last answer per kind, and never replaces a newer one. The system's prompt and the way back from the settings have no limit.

Push: an OS that does not say where the permission stands is not asked for a prompt and not reported as a refusal. `PushState.permissionKnown` says so. The report is retried with `PushOptions.retryBackoff`, then at the next return to the foreground; a late answer is used at once. The offer after sign-in is not spent on a silence, before its request or inside it; a system that keeps silent inside the request ends at most three offers per account in a process. An older question never undoes a newer answer.

Push offers: nothing is offered while the permission is unknown, and a silence after the tap is not a "not now", also inside the layer's prompt (`permissionsPushRationale`). The exception is a `PushRationale` of your own: its `false` is always "not now", so do not return it for `SuppressReason.NoAnswer`; pass `permissionsPushRationale(…)` itself.

Chat: a voice button pressed while the system does not answer shows the "unavailable" line instead of nothing; the next press asks again.
