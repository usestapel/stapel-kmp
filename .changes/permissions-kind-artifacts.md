---
level: minor
modules: [stapel-permissions, stapel-permissions-platform, stapel-permissions-ui, stapel-permissions-notifications, stapel-permissions-microphone, stapel-permissions-camera, stapel-permissions-photos, stapel-permissions-location, stapel-permissions-contacts, stapel-permissions-calendar, stapel-permissions-bluetooth, stapel-permissions-motion, stapel-permissions-tracking, stapel-audio-platform, stapel-push, stapel-push-firebase, stapel-chat-ui]
---
Permissions (breaking): every predefined kind is its own artifact, and on iOS an app links only the
frameworks of the kinds it depends on. New `stapel-permissions-{notifications,microphone,camera,photos,
location,contacts,calendar,bluetooth,motion,tracking}` each declare their kinds as extensions on
`PermissionKind.Companion` (`import stapel.permissions.camera.Camera` → `PermissionKind.Camera`) and carry
their handler (iOS: that kind's framework only; Android: the runtime permission handler of
`stapel-permissions-platform`; desktop: unsupported). Naming a kind without its artifact does not compile,
so an app cannot ask for a kind it forgot to wire. `PermissionKind` is open (equal by id) and loses its
predefined constants and `Predefined`; `stapel-permissions-platform` gains `PlatformPermissionKind` and
`PermissionKind.PhotosPick`, `platformPermissions(context, handlers = emptyList())` answers a
`PlatformPermissionKind` through its own handler (the list is for an app's own kinds and overrides), and
`PermissionHandlers` (with `all()`) is removed; `permissionsModule()` needs no list. Migration: replace
`permissionsModule { listOf(PermissionHandlers.x(it), …) }` by `permissionsModule()` and add the artifact
of each kind the app names. `stapel-audio-platform` depends on `stapel-permissions-microphone`,
`stapel-push` on `stapel-permissions-notifications`, `stapel-chat-ui` on `stapel-permissions-microphone`.
