---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat: direct conversations (stapel-chat 0.19.1). `StapelChat.openDirect(userId)`, a people picker over the app's `ChatPeopleDirectory`, links to a person (`?u=`) and to a message (`message=`), the push path `/chat/<id>`, header actions in the thread, and the `viewing` signal while a thread is on screen. Drafts are kept per account and conversation, a refused edit keeps its text, and the other person's read marker never moves back. A discarded send never goes out, whatever stage its upload is at, and every refused send says why.

Limits. Followed on this device: `chat_kinds`, `attachments` (pictures and voice are not offered until the server is known to take them), `max_attachments` and `viewing_lease_s`. Left to the server, whose refusal text is shown: `max_body_length` and `edit_window_s` (Edit stays offered: there is no server clock to time the window by).

Breaking, in the generated models: `ConversationResponse` and `CreateConversationRequest` have enums for `kind` and `membership`; `LastMessageResponse.kind`, `MessageResponse.kind` and `ParticipantResponse.role` are enums; `AttachmentResponse.key` is nullable. Constructor parameters (and so positional arguments and destructuring) changed in `AttachmentResponse` (`lat`, `lon`, `accuracyRadiusM`, `title`), `MessageResponse` and `MessagePayload` (`replyPreview`).

Breaking for an exhaustive `when`: `PatchConversationsMessagesError` has `ChatSendRefused` and `ChatBlocksUnavailable`, `CreateConversationsError` has `ChatTooManyParticipants`, `ChatApiError` has all of them; new members in `SendRefusal` (`Refused`), `ThreadEffect` (`LinkedMessageMissing`), `ThreadIntent` (`OnScreen`, `ShowMessage`, `MessageShown`), `ConversationListIntent` (`ChoosePerson`) and `ConversationListEffect` (`ShowPeople`).

Breaking for an implementation of `ChatApi` (a fake): `getCapabilities` and `getConversationsMessages` are new.

Breaking for compiled code only (new parameters with defaults): `ChatDependencies`, `ConversationListState`, `ThreadViewState`, `OutboxEntry`, `ChatRoute`, `ChatThreadSlots`, `ChatBrick` (`directoryOf`).

Error codes of the chat contract have Russian texts (`ChatErrorTextsRu`, in `chatErrorCatalogs()`). When another account takes over without a sign-out, the thread, the list and the picker start anew (`StapelChat.accountChanges`). A failed capabilities read is retried only while a chat screen is shown in the foreground, after 30 s doubling to 5 min. Sending a message ends the search for a linked one; a linked message that is not found is said so.
