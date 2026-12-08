---
level: minor
modules: [stapel-ui, stapel-ui-material3, stapel-ui-glass, stapel-navigation-compose, stapel-shell, stapel-showcase, stapel-chat, stapel-chat-ui]
---
Glass chrome and chat fixes.

- Glass island: every destination is its own tab node (role tab, selected, click action, label) with its
  own hit target; long-press magnifier and select-on-release kept. `NavigationItemSpec.testTag`.
- `NavigationSpec.action` / `ShellConfig.action` (`ShellAction`): one action beside the destinations
  (a round glass island beside the glass island, a button at the end of a docked bar or the rail's header).
- `SkinChrome.floatingTopBar`, `SkinChrome.Surface`, `LocalStapelTopChromeInset`: a skin may float the top
  bar over the content; the glass skin floats round buttons and a title pill (docked without a backdrop).
- `StapelNavHost(paneFrame = …)` (`PaneFrame`): the shell gives each pane of a two-pane layout its own bar.
- Chat: a message from someone ends their typing indicator at once and a lapsed one goes whatever the
  wall clock reads; a thread read on this device keeps its row's unread count at zero; the thread hosts
  its message area in the skin's chrome (glass composer and strips over it, bubbles opaque); the
  conversation list's `chat.list` tag is on the screen in every state (`LIST_ROWS` for the rows).
- Showcase: `Story.skins` records a story under further gallery skins (`Glass`).
