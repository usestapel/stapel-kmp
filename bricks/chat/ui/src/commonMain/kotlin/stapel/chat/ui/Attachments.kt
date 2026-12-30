package stapel.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.ChatMessage
import stapel.chat.presentation.ThreadItem
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.chat.upload.StagedPicture
import stapel.image.PreviewKind
import stapel.image.StapelImage
import stapel.ui.PickedImage
import stapel.ui.skin.ProgressKind
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelIconIds
import stapel.ui.StapelProgress
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import stapel.ui.tracked

/** The most pictures one pick stages. */
internal const val MAX_PICK: Int = 10

/** A picked picture as the chat's upload queue takes it. */
internal fun PickedImage.toPictureToSend(): PictureToSend = PictureToSend(source, LocalPicture(preview, width, height))

/**
 * A picture this device holds (staged, or sent and not yet confirmed) as an image descriptor for the image
 * seam. An inline `data:image/…` preview (an edited picture) is also the placeholder, drawn sharp on the
 * first frame without waiting for the loader.
 */
internal fun LocalPicture.toStapelImage(): StapelImage {
    val inline = preview?.takeIf { it.startsWith("data:image/") }
    return StapelImage(
        source = "local", url = preview.orEmpty(), width = width, height = height, aspect = aspect, kind = "image",
        previewB64 = inline, previewKind = inline?.let { PreviewKind.Poster },
    )
}

/** The `key` of a send attachment (`{key, type}`; a bare string is the contract's older form). */
internal fun attachmentKey(element: JsonElement): String? = when (element) {
    is JsonObject -> (element["key"] as? JsonPrimitive)?.content
    is JsonPrimitive -> element.content.takeIf { element.isString }
    else -> null
}

/** The `type` of a send attachment, or null (a bare string names none). */
internal fun attachmentType(element: JsonElement): String? = attachmentText(element, "type")

/** The text [field] of a send attachment, or null. */
internal fun attachmentText(element: JsonElement, field: String): String? =
    ((element as? JsonObject)?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

/** The playback id of voice attachment [index] of a committed message. */
internal fun messageVoiceId(messageId: String, index: Int): String = "m:$messageId#$index"

/** The playback id of a pending send's voice. */
internal fun pendingVoiceId(clientMsgId: String): String = "p:$clientMsgId"

/**
 * One picture of the thread as the viewer pages it.
 *
 * @property id `<row key>#<index>`: a committed message's picture or a pending send's.
 * @property image what to load.
 */
internal class ThreadPicture(val id: String, val image: StapelImage)

/** The id of picture [index] of a committed message. */
internal fun messagePictureId(messageId: String, index: Int): String = "m:$messageId#$index"

/** The id of picture [index] of a pending send. */
internal fun pendingPictureId(clientMsgId: String, index: Int): String = "p:$clientMsgId#$index"

/** The pictures of a committed message, in order, each at the index its id and test tag carry. */
internal fun ChatMessage.pictures(): List<AttachmentResponse> = attachments.filter { it.type in PICTURE_TYPES }

/**
 * Every picture of the thread in display order (oldest first; a message's pictures in their order;
 * pending sends after the committed messages, drawn from [local]): what the viewer pages through. A picture with
 * nothing to load is left out; the others keep their index.
 */
internal fun threadPictures(items: List<ThreadItem>, local: Map<String, LocalPicture>): List<ThreadPicture> = buildList {
    for (item in items) {
        when (item) {
            is ThreadItem.Message -> if (!item.message.deleted) {
                item.message.pictures().forEachIndexed { i, a -> if (a.loadable) add(ThreadPicture(messagePictureId(item.message.id, i), a.toStapelImage())) }
            }
            is ThreadItem.Pending -> item.entry.attachments.filter { attachmentType(it) != VOICE_TYPE }.mapNotNull { attachmentKey(it) }.forEachIndexed { i, key ->
                local[key]?.takeIf { it.preview != null }?.let { add(ThreadPicture(pendingPictureId(item.entry.clientMsgId, i), it.toStapelImage())) }
            }
        }
    }
}

/**
 * The attach button, an island of its own before the composer pill: opens the app's picture picker. With
 * [full] (why no more pictures fit) it is off and says that instead.
 */
@Composable
internal fun AttachButton(full: String? = null, onClick: () -> Unit) {
    val colors = StapelTheme.colors
    val label = stapelString(ChatUiStrings.Attach)
    chatSkin().Floating(CircleShape, Modifier.size(ComposerMetrics.Height)) {
        Box(
            Modifier.size(ComposerMetrics.Height).clip(CircleShape)
                .clickable(enabled = full == null, role = Role.Button, onClick = tracked(ChatUiEvents.AttachOpened) { onClick() })
                .semantics {
                    contentDescription = label
                    if (full != null) stateDescription = full
                }
                .testTag(ChatTestTags.ATTACH),
            contentAlignment = Alignment.Center,
        ) { ChatGlyph(ChatIconIds.Attach, if (full == null) colors.textMuted else colors.textSubtle, size = 22.dp) }
    }
}

/**
 * The staged pictures above the composer: thumbnails with their phase, retry when failed, remove always;
 * with [onOpen] a thumbnail the queue keeps ([StagedPicture.picked]) opens the preview to crop or draw.
 */
@Composable
internal fun StagedStrip(
    staged: List<StagedPicture>,
    onRetry: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onOpen: ((StagedPicture) -> Unit)? = null,
) {
    Row(
        modifier.horizontalScroll(rememberScrollState()).testTag(ChatTestTags.STAGED),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        staged.forEach { picture ->
            val open = onOpen?.takeIf { picture.picked != null }?.let { { it(picture) } }
            StagedThumb(picture, { onRetry(picture.id) }, { onRemove(picture.id) }, open)
        }
    }
}

/** The size of a staged thumbnail. */
internal val StagedSize: Dp = 64.dp

@Composable
private fun StagedThumb(picture: StagedPicture, onRetry: () -> Unit, onRemove: () -> Unit, onOpen: (() -> Unit)?) {
    val open = onOpen?.let { o -> tracked(ChatUiEvents.StagedOpened) { o() } }
    val retryTapped = tracked(ChatUiEvents.StagedRetried) { onRetry() }
    val removeTapped = tracked(ChatUiEvents.StagedRemoved) { onRemove() }
    val palette = chatSkin().palette()
    val colors = StapelTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val phase = picture.phase
    val failed = phase is StagePhase.Failed
    val status = when (phase) {
        StagePhase.Preparing -> stapelString(ChatUiStrings.AttachPreparing)
        is StagePhase.Uploading -> stapelString(ChatUiStrings.AttachUploading, "percent" to ((phase.fraction ?: 0f) * 100).toInt().toString())
        is StagePhase.Done -> stapelString(ChatUiStrings.AttachReady)
        is StagePhase.Failed -> stapelString(ChatUiStrings.AttachFailed)
    }
    Box(
        Modifier.size(StagedSize)
            .semantics {
                stateDescription = status
                if (failed) liveRegion = LiveRegionMode.Polite
            }
            .testTag(ChatTestTags.staged(picture.id)),
    ) {
        val edit = stapelString(ChatUiStrings.AttachEdit)
        Box(
            Modifier.fillMaxSize().clip(shape).background(colors.surfaceSunken)
                .then(if (failed) Modifier.border(2.dp, palette.failed, shape) else Modifier)
                .then(if (open != null) Modifier.clickable(role = Role.Button, onClickLabel = edit, onClick = open).testTag(ChatTestTags.stagedOpen(picture.id)) else Modifier),
        ) {
            if (picture.picture.preview != null) {
                StapelAsyncImage(picture.picture.toStapelImage(), null, Modifier.fillMaxSize(), aspectRatio = 1f)
            }
            when (phase) {
                StagePhase.Preparing, is StagePhase.Uploading -> Box(
                    Modifier.fillMaxSize().background(palette.mediaScrim),
                    contentAlignment = Alignment.Center,
                ) {
                    val fraction = (phase as? StagePhase.Uploading)?.fraction
                    if (fraction == null) {
                        StapelProgress(modifier = Modifier.size(24.dp))
                    } else {
                        StapelProgress(ProgressKind.Linear, Modifier.padding(horizontal = 8.dp), fraction = fraction)
                    }
                }
                is StagePhase.Failed -> {
                    val retry = stapelString(ChatUiStrings.AttachRetry)
                    Box(
                        Modifier.fillMaxSize().background(palette.mediaScrim)
                            .then(if (phase.retryable) Modifier.clickable(role = Role.Button, onClick = retryTapped).semantics { contentDescription = retry } else Modifier)
                            .testTag(ChatTestTags.stagedRetry(picture.id)),
                        contentAlignment = Alignment.Center,
                    ) {
                        ChatGlyph(if (phase.retryable) StapelIconIds.Refresh else ChatIconIds.Alert, palette.onMediaScrim, size = 24.dp)
                    }
                }
                is StagePhase.Done -> Unit
            }
        }
        val remove = stapelString(ChatUiStrings.AttachRemove)
        Box(
            Modifier.align(Alignment.TopEnd).padding(3.dp).size(22.dp).clip(CircleShape).background(palette.mediaScrim)
                .clickable(role = Role.Button, onClick = removeTapped)
                .semantics { contentDescription = remove }
                .testTag(ChatTestTags.stagedRemove(picture.id)),
            contentAlignment = Alignment.Center,
        ) { ChatGlyph(ChatIconIds.Close, palette.onMediaScrim, size = 14.dp) }
    }
}
