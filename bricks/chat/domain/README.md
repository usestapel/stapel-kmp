# stapel-chat

Chat domain library for Stapel KMP apps (backend: `stapel-chat` 0.19.1, REST and socket contracts
pinned in `contracts/chat/`): the generated API client, the conversation list and the thread over the cache and the
realtime stream (`stapel-realtime`), an offline outbox with idempotent sends, read/delivered markers,
presence and typing, and two presenters. No UI, no Compose.

Coordinates: `io.github.usestapel:stapel-chat` (provisional group).

```kotlin
stapelKoin(listOf(runtimeModule(ctx), networkModule(env), sessionModule(), cacheModule(), realtimeModule(), chatModule()))

val list = koin.get<ConversationListPresenter> { parametersOf(PresenterContext(scope)) }
val thread = koin.get<ThreadPresenter> { parametersOf(PresenterContext(scope), conversationId) }
thread.dispatch(ThreadIntent.ComposerChanged("hi"))
thread.dispatch(ThreadIntent.Send)            // a pending bubble at once; confirmed by client_msg_id
thread.dispatch(ThreadIntent.Viewed(uptoSeq = 42))

chat.openDirect(userId)                       // the one direct conversation with a person, opened or found
```

Without Koin: `StapelChat(ChatDependencies(api, cache, realtime, scope, clock, ids), ChatConfig(baseUrl, viewer))`.
