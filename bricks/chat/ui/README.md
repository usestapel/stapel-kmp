# stapel-chat-ui

The chat screens of Stapel clients (Compose Multiplatform, Material-free): the conversation list and
the text thread — grouped bubbles with tails, day chips, time and delivery inside the bubble, replies
(swipe, double tap or the menu) with a quote in the bubble and a strip above the composer, copy / edit /
delete for own messages, pending and refused sends with retry and discard, the scroll-to-latest button
with the unread count below the viewport, typing and presence in the header, the transport's named
silence with "Reconnect" (never a polling fallback), older history on scroll, pictures through the
app's image loader with a full-screen viewer, and photo attachments (staged with upload progress) when
the app provides a picker (`LocalStapelImagePicker`) and an uploader (`cdnModule()` binds one). Every screen is a stateless composable of `stapel-chat`'s presenter state.

Coordinates: `io.github.usestapel:stapel-chat-ui` (depends on `stapel-chat`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)                         // with a `chat` endpoint
    bricks(AuthBrick(), ChatBrick(people = MyPeople)) // people: names for user ids (the chat knows ids only)
    navigation(home = DestinationId("chat.conversations"))
    // ChatBrick(directoryOf = { context -> … }) adds "New message" with a people picker
}
// Or by hand: chatNavContribution(version) { route -> ChatConversations(chat, route) }
```

Replace one screen: `object MyScreens : ChatScreens by DefaultChatScreens { override fun Thread(…) }`,
passed as `ChatBrick(screens = MyScreens)`. Restyle bubbles and floating chrome from a skin with
`ChatSkinKey`. Stories of every state: `bricks/chat/demo` (in the showcase gallery).
