package stapel.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import stapel.image.ImageError
import stapel.image.ImageRequest
import stapel.image.StapelImage
import stapel.ui.StapelIconIds
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import stapel.ui.tracked

/** Whether [status] says that the file is not there any more: final, nothing asks for it again. */
internal fun isGoneStatus(status: Int): Boolean = status == 404 || status == 410

/**
 * The app's image loader of one thread screen, which remembers what did not load. An address that answered that its
 * file is gone is not asked for again while the screen lives; any other failure is forgotten once the picture loads.
 */
@Stable
internal class FileReach(private val images: StapelImages) : StapelImages {
    /** The addresses whose file is gone: only ever more of them. */
    private val gone = mutableStateMapOf<String, Unit>()

    /** The addresses that did not load the last time. */
    private val failed = mutableStateMapOf<String, Unit>()

    @Composable
    override fun painter(source: String): Painter? = images.painter(source)

    @Composable
    override fun load(request: ImageRequest): StapelImageState {
        if (request.url in gone) return StapelImageState.Failed(ImageError.Http(404))
        val state = images.load(request)
        val outcome = when (state) {
            is StapelImageState.Failed -> if ((state.error as? ImageError.Http)?.let { isGoneStatus(it.status) } == true) Outcome.Gone else Outcome.Failed
            is StapelImageState.Ready -> Outcome.Ready
            StapelImageState.Loading -> Outcome.Loading
        }
        // Told once per change: two slots of one address (a bubble and the viewer) may differ, and never answer each other.
        LaunchedEffect(request.url, outcome) {
            when (outcome) {
                Outcome.Gone -> gone[request.url] = Unit
                Outcome.Failed -> failed[request.url] = Unit
                Outcome.Ready -> failed.remove(request.url)
                Outcome.Loading -> Unit
            }
        }
        return state
    }

    private enum class Outcome { Loading, Ready, Failed, Gone }

    /** The file of [image] is gone. */
    fun isGone(image: StapelImage): Boolean = image.addresses().any { it in gone }

    /** [image] did not load; trying again may help. */
    fun hasFailed(image: StapelImage): Boolean = image.addresses().any { it in failed }

    private fun StapelImage.addresses(): List<String> = listOfNotNull(url, posterUrl) + variants.map { it.url }
}

/** What the thread screen knows of its files; null outside one. */
internal val LocalFileReach: ProvidableCompositionLocal<FileReach?> = staticCompositionLocalOf { null }

/**
 * In the place of a picture that did not load: what happened, and [onRetry] when asking again may help. [name] is said
 * when nothing was asked for at all (an app without an image loader).
 */
@Composable
internal fun PictureNotLoaded(error: ImageError, name: String, testTag: String, onRetry: () -> Unit) {
    val asked = error is ImageError.Http || error is ImageError.Network || error is ImageError.Decode
    val colors = StapelTheme.colors
    val retry = tracked(ChatUiEvents.PhotoReloaded) { onRetry() }
    Column(
        Modifier.fillMaxSize().background(colors.surfaceSunken)
            .then(if (asked) Modifier.clickable(role = Role.Button, onClick = retry).semantics(mergeDescendants = true) {}.testTag(testTag) else Modifier)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ChatGlyph(if (asked) StapelIconIds.Refresh else StapelIconIds.AlertCircle, colors.textSubtle, size = 24.dp)
        val said = if (asked) stapelString(ChatUiStrings.AttachmentFailed) else name
        StapelText(said, style = StapelTheme.type.caption, color = colors.textMuted, maxLines = 2, textAlign = TextAlign.Center)
        if (asked) StapelText(stapelString(ChatUiStrings.AttachmentRetry), style = StapelTheme.type.caption, color = colors.text, maxLines = 1)
    }
}
