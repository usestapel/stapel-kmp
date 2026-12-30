package stapel.listings.seller.ui.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import stapel.i18n.CoreUiStrings
import stapel.image.StapelImage
import stapel.image.edit.ImageEditRenderer
import stapel.image.editor.EditedPicture
import stapel.image.editor.ImageConfirmOverlay
import stapel.image.editor.PictureLoad
import stapel.image.editor.rememberEditablePicture
import stapel.listings.seller.ComposePhoto
import stapel.listings.seller.ListingPicture
import stapel.listings.seller.ListingPictureEdit
import stapel.listings.seller.PhotoPhase
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.ui.ListingsLook
import stapel.listings.seller.ui.LocalListingsImageEditRenderer
import stapel.listings.seller.ui.SellerStrings
import stapel.listings.seller.ui.SellerTestTags
import stapel.listings.seller.ui.SellerUiEvents
import stapel.ui.LocalStapelImagePicker
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelOverflowMenu
import stapel.ui.StapelOverlay
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.MenuItemSpec
import stapel.ui.skin.ProgressKind
import stapel.ui.stapelString

private val Tile = 104.dp

/** The long edge of the small copy an edited photo is shown by until the stored one exists. */
private const val PREVIEW_EDGE = 480

/**
 * The photos of the form: the tiles in the listing's order, each with its menu, and the button that opens the
 * app's picker. A photo is edited over the whole window, from the pick as it was picked. The edited picture takes the
 * pick's place at once; the small copy it is drawn by is made in [exports], which outlives the editor, and follows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComposePhotos(state: ComposeState, error: String?, onIntent: (ComposeIntent) -> Unit, exports: CoroutineScope) {
    val offer = state.offer ?: return
    val picker = LocalStapelImagePicker.current
    val renderer = LocalListingsImageEditRenderer.current.takeIf { offer.photoEdit }
    var editing by remember { mutableStateOf<Long?>(null) }
    val room = offer.maxPhotos - state.photos.size
    val launch = picker.rememberLauncher(room.coerceAtLeast(1)) { picked ->
        if (picked.isNotEmpty()) onIntent(ComposeIntent.AddPhotos(picked.map { ListingPicture(it.source, it.preview) }))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
        StapelText(stapelString(SellerStrings.PhotosHint, "max" to offer.maxPhotos), style = StapelTheme.type.body, color = StapelTheme.colors.textMuted)
        if (state.photos.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
                verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
            ) {
                state.photos.forEachIndexed { index, photo ->
                    key(photo.id) {
                        PhotoTile(photo, index, state.photos.size, editable = renderer != null && photo.picture != null, onIntent) { editing = photo.id }
                    }
                }
            }
        }
        if (picker.available) {
            StapelButton(
                stapelString(SellerStrings.PhotoAdd), launch,
                variant = ButtonVariant.Secondary, enabled = room > 0, leadingIcon = StapelIconIds.Plus, testTag = SellerTestTags.ADD_PHOTO, event = SellerUiEvents.ComposePhotosPicked,
            )
        } else {
            StapelText(stapelString(SellerStrings.PhotosUnavailable), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
        }
        Note(null, error)
    }
    val target = state.photos.firstOrNull { it.id == editing }
    val picture = target?.picture
    if (renderer != null && target != null && picture != null) {
        PhotoEditor(target.id, picture, renderer, exports, onIntent) { editing = null }
    }
}

@Composable
private fun PhotoTile(photo: ComposePhoto, index: Int, count: Int, editable: Boolean, onIntent: (ComposeIntent) -> Unit, onEdit: () -> Unit) {
    val shape = StapelTheme.shapes.md
    val colors = StapelTheme.colors
    val phase = photo.phase
    val failed = phase is PhotoPhase.Failed
    val status = when (phase) {
        PhotoPhase.Preparing, is PhotoPhase.Uploading -> stapelString(SellerStrings.PhotoUploading)
        is PhotoPhase.Failed -> stapelString(SellerStrings.PhotoFailed)
        PhotoPhase.Stored -> if (index == 0) stapelString(SellerStrings.PhotoCover) else ""
    }
    val image = photo.preview?.let { StapelImage.link(it) } ?: photo.ref?.let(ListingsLook.images()::image)
    Box(
        Modifier.size(Tile).clip(shape).background(colors.surfaceSunken)
            .then(if (failed) Modifier.border(2.dp, colors.error, shape) else Modifier)
            .semantics { stateDescription = status }
            .testTag(SellerTestTags.photo(photo.id)),
    ) {
        if (image != null) StapelAsyncImage(image, contentDescription = null, modifier = Modifier.fillMaxSize(), aspectRatio = 1f)
        when (phase) {
            PhotoPhase.Preparing -> Scrim { StapelProgress(modifier = Modifier.size(24.dp)) }
            is PhotoPhase.Uploading -> Scrim {
                val total = phase.total
                if (total == null || total <= 0) StapelProgress(modifier = Modifier.size(24.dp))
                else StapelProgress(ProgressKind.Linear, Modifier.padding(horizontal = 8.dp), fraction = (phase.sent.toFloat() / total).coerceIn(0f, 1f))
            }
            is PhotoPhase.Failed -> Scrim { Label(stapelString(SellerStrings.PhotoFailed)) }
            PhotoPhase.Stored -> if (index == 0) Box(Modifier.align(Alignment.BottomStart).padding(4.dp)) { Label(stapelString(SellerStrings.PhotoCover)) }
        }
        fun did(action: String) = SellerUiEvents.ComposePhotoChanged.with("action" to action)
        StapelOverflowMenu(
            listOfNotNull(
                MenuItemSpec(stapelString(SellerStrings.PhotoRetry), { onIntent(ComposeIntent.RetryPhoto(photo.id)) }, icon = StapelIconIds.Refresh, event = did("retry"))
                    .takeIf { phase is PhotoPhase.Failed && phase.retryable && photo.picture != null },
                MenuItemSpec(stapelString(SellerStrings.PhotoEarlier), { onIntent(ComposeIntent.MovePhoto(photo.id, -1)) }, event = did("earlier")).takeIf { index > 0 },
                MenuItemSpec(stapelString(SellerStrings.PhotoLater), { onIntent(ComposeIntent.MovePhoto(photo.id, 1)) }, event = did("later")).takeIf { index < count - 1 },
                MenuItemSpec(stapelString(SellerStrings.PhotoEdit), onEdit, icon = StapelIconIds.Crop, event = did("edit")).takeIf { editable },
                MenuItemSpec(stapelString(CoreUiStrings.Remove), { onIntent(ComposeIntent.RemovePhoto(photo.id)) }, icon = StapelIconIds.Delete, destructive = true, event = did("remove")),
            ),
            label = stapelString(SellerStrings.PhotoActions, "index" to index + 1),
            // Over a photo the three dots need a ground of their own.
            modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).clip(CircleShape).background(colors.surfaceRaised.copy(alpha = 0.85f)),
            buttonTestTag = SellerTestTags.photoMenu(photo.id),
        )
    }
}

@Composable
private fun Scrim(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(StapelTheme.colors.surface.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Label(text: String) {
    Box(Modifier.clip(StapelTheme.shapes.sm).background(StapelTheme.colors.surfaceRaised).padding(horizontal = StapelTheme.spacing.s1)) {
        StapelText(text, style = StapelTheme.type.caption, maxLines = 1)
    }
}

/** The editor over the whole window, opened on the pick as it was picked with the edit it already has. */
@Composable
private fun PhotoEditor(id: Long, picture: ListingPicture, renderer: ImageEditRenderer, exports: CoroutineScope, onIntent: (ComposeIntent) -> Unit, onClose: () -> Unit) {
    val pristine = picture.pristine
    val stored = picture.edited?.edit
    StapelOverlay(onBack = null) {
        Box(Modifier.fillMaxSize().testTag(SellerTestTags.PHOTO_EDITOR)) {
            when (val load = rememberEditablePicture(pristine.source, renderer)) {
                is PictureLoad.Ready -> ImageConfirmOverlay(
                    picture = load.picture,
                    renderer = renderer,
                    primaryLabel = stapelString(CoreUiStrings.Done),
                    onConfirm = { result ->
                        onClose()
                        val changed = if (stored == null) !result.edit.isEmpty else result.edit != stored
                        if (changed) {
                            val next = if (result.edit.isEmpty) pristine else ListingPicture(result.image, edited = ListingPictureEdit(pristine, result.edit))
                            // From this moment the listing waits for the edited photo: the one before it is not published.
                            onIntent(ComposeIntent.ReplacePhoto(id, next))
                            if (next !== pristine) exports.launch { editedPreview(result, renderer)?.let { onIntent(ComposeIntent.PreviewPhoto(id, next, it)) } }
                        }
                    },
                    onCancel = onClose,
                    initialEdit = stored,
                )
                // This device cannot decode it: the photo stays as it is.
                PictureLoad.Failed -> LaunchedEffect(id) { onClose() }
                PictureLoad.Loading -> Box(Modifier.fillMaxSize().background(StapelTheme.colors.surface), contentAlignment = Alignment.Center) { StapelProgress() }
            }
        }
    }
}

/** A small copy of the export as an inline `data:` address, which the app's image loader draws; null without one. */
@OptIn(ExperimentalEncodingApi::class)
private suspend fun editedPreview(result: EditedPicture, renderer: ImageEditRenderer): String? = try {
    renderer.workingCopy(result.image, PREVIEW_EDGE)?.let { copy -> "data:${copy.format.mime};base64,${Base64.encode(copy.bytes)}" }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
