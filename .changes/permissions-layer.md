---
level: minor
modules: [stapel-permissions, stapel-permissions-platform, stapel-permissions-ui, stapel-push, stapel-audio-platform, stapel-push-firebase]
---
Permissions: one layer for every runtime permission. New `stapel-permissions` (kinds as an open registry,
status as data with grant limits / unsupported reasons / a named `Misconfigured`, per-scenario prompts —
essential or opportunistic — with their own 24 h cooldowns, soft → destructive refusal evolution and
"don't show again", a pure table-tested decision machine, the persisted prompt state, and
`Permissions.request` / `nudge` / `hold`), `stapel-permissions-platform` (Android runtime permissions
through one transparent activity and a manifest check — the library declares no permission; iOS per-kind
handlers on iOS 15 classes with a usage-string guard; desktop answers; `permissionsModule()`), and
`stapel-permissions-ui` (`StapelPermissionsHost` through the skin's dialog slot, default copy in en and ru,
kind glyphs). Adoption without API breaks: `PushProvider.withPermissions` / `permissionsPushRationale`
(applied by `pushModule()` when the layer is bound); the microphone of `stapel-audio-platform`
(`PermissionsMicrophoneAccess`, a `PlatformAudio` constructor taking `SystemPermissions`) and the Firebase
provider's Android notification prompt now go through the layer — their own prompt activities are removed.
