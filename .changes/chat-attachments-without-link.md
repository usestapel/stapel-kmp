---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-network, stapel-audio, stapel-audio-platform]
---
Chat: a file is shown by its name and type instead of the word "Attachment", and says "Attachment unavailable" when its link is withheld or the file is gone

- An exhaustive `when` over `ThreadIntent` needs a branch for `ChooseAgain`; an app with its own thread screen hides its
  retry unless `OutboxEntry.canRetry`. Recompile: binary signatures change.
- An element of `OutboxEntry.attachments` may be `{type, name}` without a `key`: a picture that was never stored. An app that
  draws its own bubble for an unsent message must not require the `key`.
- Without `ChatThreadSlots.attachment` a video or a document is a chip with its name and type, also next to a caption, where
  nothing was drawn before. A picture without a link is the same chip instead of an error tile: nothing is requested, and
  the viewer leaves it out. A voice message without a link says the same words. When the link comes with a later update,
  the usual view is back.
- A file that is gone from storage (`meta_reason: "unknown_ref"`, or a link that answers 404 or 410) is "Attachment
  unavailable" for every type and is not asked for again. A picture that did not load for another reason says "Could not
  load" with "Try again" in the bubble, where only an alert icon was drawn.
- An app with its own `attachment` slot checks `attachment.isUnavailable` (`stapel.chat.model`; `isLinkWithheld` and
  `isFileGone` tell the two cases apart): there is nothing to open.
- A message sent while its picture is still uploading ("Send" in the picture preview) is no longer lost when the person
  leaves the thread: the upload goes on and the message goes out once, to the conversation it was written in. If that
  post fails for a reason that may pass, the message waits and goes when the conversation is opened again. If the
  upload fails then, or the app is closed during it, the message stays there as "not sent" (`OutboxEntry.UPLOAD_INTERRUPTED`)
  with "Choose again" and "Copy text". Another account that signs in meanwhile neither sends nor sees it.
- `ThreadScreen` given the state of another conversation starts anew: a recording under way is discarded, an open picture
  preview is closed and a picture picked for the first conversation is dropped. They stayed on screen before and could
  go to the other person. An app that shows the screen through `ChatBrick` or `ChatConversations` was not affected.
- A send the server answers with `error.503.chat_attachment_unavailable` is no longer retried without end: after 3 minutes
  of waiting online it is marked not sent, "Try again" repeats it with the same `client_msg_id`, and the messages behind it
  go out. `ChatBrick(attachmentRetryLimit = …)`, `chatModule(…)` or `ChatConfig` set the time; `Duration.INFINITE` keeps the
  old behaviour. Other failures are retried as before.
- A message that was not sent offers "Copy text". One refused because an attachment is not the sender's names the
  attachment counting from 1 and offers "Choose again" instead of a retry that can only fail: the text returns to the
  composer, a picture still at hand is uploaded anew (else the picker opens), and the send replaces the message under the
  same `client_msg_id`, also after leaving the thread or an edit in between. "Choose again" on a second message puts the
  first one back as it was. For a voice message "Upload again" uploads the recording anew. A screen of its own calls
  `ThreadIntent.ChooseAgain` when `OutboxEntry.needsNewAttachment`, and hides its retry unless `OutboxEntry.canRetry`:
  `ChatThread.retry` does nothing then.
- After the thread is reopened an unsent picture is a tile that says whether it waits or was not sent, where a spinner
  turned without end.
- Messages waiting to be sent survive an update of the app that brings another chat contract; they were dropped with the
  cache. One that cannot be read stays as "not sent" (`OutboxEntry.UNREADABLE`), to be copied or deleted; one that does
  not even name its conversation is dropped, no thread could show it.
- A message sent right before leaving the thread is no longer lost.
- The microphone does not stay on when the person leaves while it is still opening: it recorded on with nobody to end it,
  and later presses said it was busy. `AudioRecorder.start()` cancelled meanwhile leaves no recording behind.
- The voice button works in a thread whose page changed around it while it was open: a press did nothing there. A press
  that ends without a recording says why (refused, settings that cannot be opened from a browser, no microphone), long
  enough to read and announced to a screen reader; the person's own "not now" stays silent.
- Voice messages play in the browser when their address answers with a redirect. A storage on another origin must allow the
  page by CORS; when the API is on another origin than the page too, the request arrives there with `Origin: null`, so the
  storage must answer `Access-Control-Allow-Origin: *`. It receives no cookies, and in current browsers no token (measured in
  Chrome 141): the browser takes `Authorization` off when a redirect leaves the origin, which older versions did not
  (reported since Chrome 119, Firefox 111 and Safari 16.1). With cookie sessions and an API on another origin than the page,
  such a redirect is still not followed.
- A row of the conversation list has one accessible name: title, last message, unread count, time. A UI test that looked for
  the badge's or the avatar's own description finds the row's instead.
- New, all optional: `ThreadViewState.resending` and `sentPictures`, `ChatThread.resend`, `OutboxEntry.unavailableMs`, `WireRequest.browserFollowsRedirects` (`GET` only), and defaulted last
  parameters of `ChatConfig`, `chatModule` and `ChatBrick`: source-compatible, binary signatures change, recompile.
