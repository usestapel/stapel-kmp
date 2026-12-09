---
level: minor
modules: [stapel-ui, stapel-shell, stapel-chat, stapel-chat-ui, stapel-audio-platform]
---
Android run fixes. `StapelChat.thread(id)` hands out handles on one shared, reference-counted thread per
conversation: one subscription for every open handle, and a handle closed while its open is still in
flight never subscribes, so leaving and reopening a thread no longer throws "stream chat:conv:… already
has a subscription". `StapelSystemBars(darkBackground)` (new) and the outermost `StapelTheme` set the
system-bar icon contrast from the theme, and the media viewer asks for light icons over its dark
backdrop. The shell's floating navigation island takes the bottom window insets itself, so it clears the
gesture pill and the three-button bar. Chat: the composer field keeps its own value, so keys typed faster
than the presenter answers keep their order; the to-latest count matches seen rows by key; the round
send / voice buttons clip their ripple to the circle; a burst of messages arriving at the bottom is
followed to the last one (the follow decision waits for the layout that holds the new rows and anchors on
the row last seen at the bottom, by key). Audio: `HttpAudioFetcher(baseUrl = …)` and
`audioModule(baseUrl = …)` resolve a host-relative URL (an attachment's `href`) against the backend, so a
voice message received from the server plays; the fetcher accepts `audio/*, */*;q=0.1`, so a link route
that only redirects does not answer 406. Sample: edge to edge with `adjustResize` and a
`NoActionBar` theme, the `dev` environment on the stand's port 18791, the stand accepting `10.0.2.2`.
