package stapel.listings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiBundle
import stapel.i18n.I18nBundle
import stapel.i18n.StapelStrings
import stapel.image.ImageRequest
import stapel.listings.model.Listing
import stapel.listings.model.ListingPrice
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.time.Instant

internal class Recorder : Analytics {
    val tracked = mutableListOf<Pair<String, Map<String, String>>>()
    override fun track(event: String, props: Map<String, String>) {
        tracked += event to props
    }
    override fun page(name: String, props: Map<String, String>) {}
    override fun identify(userHash: String?) {}
}

/** Every picture is there at once, as a flat colour. */
private object FlatImages : StapelImages {
    private val picture = ColorPainter(Color.Gray)

    @Composable
    override fun painter(source: String): Painter = picture

    @Composable
    override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(picture)
}

/** A window for the default screens: its size, skin, language and text size can change under them. */
@OptIn(ExperimentalTestApi::class)
internal class Stage(private val test: ComposeUiTest, private val width: Dp = 360.dp, private val height: Dp = 720.dp, private val input: StapelInput = StapelInput.Touch, private val bundle: I18nBundle = ListingsUiBundle) {
    val recorder = Recorder()
    var material by mutableStateOf(false)
    var locale by mutableStateOf("en")
    var fontScale by mutableStateOf(1f)
    var direction by mutableStateOf(LayoutDirection.Ltr)

    fun show(content: @Composable () -> Unit) = test.setContent {
        key(material, locale) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(ListingsUiBundle); register(bundle) } }
            val layout = stapelLayout(StapelDefaultTokens, width, input = input, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(listingsErrorCatalogs()),
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalStapelAnalytics provides recorder,
                LocalStapelImages provides FlatImages,
            ) {
                val body: @Composable () -> Unit = {
                    CompositionLocalProvider(LocalStapelImages provides FlatImages, LocalLayoutDirection provides direction) { Box(Modifier.size(width, height)) { content() } }
                }
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    fun eachVariant(block: (String) -> Unit) {
        for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (scale in listOf(1f, 2f)) {
            material = m
            locale = l
            fontScale = scale
            test.waitForIdle()
            block("material=$m $l x$scale")
        }
        fontScale = 1f
        locale = "en"
        test.waitForIdle()
    }

    fun exists(tag: String): Boolean = test.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    fun shows(text: String): Boolean = test.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The photo full size is the one numbered [photo]; the viewer isolates its numbers from the text around them. */
    fun viewerShows(photo: Int, of: Int = 4): Boolean = shows("\u2066$photo / $of\u2069")

    fun tap(tag: String) {
        test.onNodeWithTag(tag).performClick()
        test.waitForIdle()
    }
}

internal val PUBLISHED: Instant = Instant.parse("2026-03-04T22:30:00Z")

internal fun listing(photos: Int = 3): Listing = Listing(
    id = 7, sellerId = "seller-1", categoryId = "12", title = "Desk lamp", description = "Works as it should.",
    price = ListingPrice("1250.50", "EUR"), photos = List(photos) { "/media/$it.webp" }, place = "Riverside",
    publishedAt = PUBLISHED, viewCount = 12,
)
