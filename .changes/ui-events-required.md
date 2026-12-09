---
level: minor
modules: [stapel-ui, stapel-ui-material3, stapel-ui-glass, stapel-image-editor, stapel-auth-ui, stapel-profiles-ui, stapel-chat-ui]
---
Breaking: every interactive spec and `Stapel*` wrapper takes a required `event: Tracking`
(`ButtonSpec`, `IconButtonSpec`, `ToggleSpec`, `TabsSpec`, `SelectSpec`, `MenuItemSpec`, `StepperSpec`,
`NavigationSpec`, `PullToRefreshSpec`, `ConfirmDialog`, `PickerSheet`, `StapelSelect`,
`StapelMultiSelect`, `SectionHeaderAction.Link`). Mostly-static specs (`SurfaceSpec`, `ListItemSpec`,
`ChipSpec`, `AvatarSpec`, `SnackbarSpec`, `PagerIndicatorSpec`, `ListStatusSpec`) take the nullable
handler and a required `event`, and keep a static constructor and wrapper overload with neither. New:
`HandlerRecords`, `TrackedAction` (`ErrorState(retry)`, `LoadBoundary(retry)`, `LoadList(retryEvent,
refresh)`) and `SkinDrawn` for skins. The lint rule accepts `event = HandlerRecords` beside a `tracked`
handler. Chat: `ChatUiEvents` (the thread, list, attachment, voice record and playback events), closed
and reopened rooms, support and participant-left system lines read in en and ru, unknown markers stay
generic. The image editor's preview, auth and profiles screens gained the events their buttons lacked.
