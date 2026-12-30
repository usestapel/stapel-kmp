package stapel.listings.ui.demo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.image.ImageRequest
import stapel.listings.error.ListingsError
import stapel.listings.model.Listing
import stapel.listings.model.ListingAbsence
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingParameter
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.model.ListingText
import stapel.listings.model.ParameterValue
import stapel.listings.presentation.FavouritesState
import stapel.listings.presentation.ListingState
import stapel.listings.ui.FavouritesScreen
import stapel.listings.ui.ListingCardView
import stapel.listings.ui.ListingCrumb
import stapel.listings.ui.ListingPhotosViewer
import stapel.listings.ui.ListingScreen
import stapel.listings.ui.ListingSlots
import stapel.listings.ui.ListingsUiBundle
import stapel.listings.ui.listingsErrorCatalogs
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.TransportFailure
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Untracked
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.AdaptiveGrid
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelImages
import stapel.ui.PaneMeasure
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelSizeClass
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import kotlin.time.Instant

private val ru = StoryState("ru", "Russian", locale = "ru")
private val wide = StoryState("wide", "Wide window", width = 1024.dp)

/** Wider than any measure but `PaneMeasure.Full` lets a page grow. */
private val desktop = StoryState("desktop", "Desktop window", width = 1440.dp)

/** A story in the window of a phone; with a [height], as tall as that, for what a phone shows only when scrolled. */
private fun story(id: String, title: String, vararg states: StoryState, screen: String = "Detail", height: Dp? = null, content: @Composable StoryScope.() -> Unit): Story = Story(
    id, title, "Listings", if (height == null) StoryKind.Screen else StoryKind.Composite,
    states = if (states.isEmpty()) emptyList() else listOf(StoryState.Default) + states,
    covers = setOf(StoryTarget.Screen(screen)), canvas = CanvasOptions(height = height),
) { SamplePictures { if (height == null) content() else Box(Modifier.fillMaxWidth().height(height - 32.dp)) { content() } } }

private val day = Instant.parse("2026-03-04T09:00:00Z")
private val offline = ListingsError.of(TransportFailure.Offline("demo"))

private fun words(vararg texts: String, path: Boolean = false) = ParameterValue.Words(texts.map { ListingText(it, isKey = false) }, path = path)

private fun row(name: String, value: ParameterValue) = ListingParameter(name.lowercase(), ListingText(name, isKey = false), value)

private val bicycle = Listing(
    id = 7,
    sellerId = "seller-1",
    categoryId = "31",
    title = "Touring bicycle, 28 inch, serviced this spring",
    description = "Ridden for two summers, always kept indoors. New chain and brake pads, two bags and a pump come with it.\n\nCan be tried on the spot.",
    price = ListingPrice("1250.50", "EUR"),
    photos = List(5) { "/media/bicycle-$it.webp" },
    place = "Riverside",
    parameters = listOf(
        row("Make", words("Northwind", "Tourer 5", path = true)),
        row("Frame size", ParameterValue.Number("56", grouped = true, unit = ListingText("cm", isKey = false))),
        row("Year", ParameterValue.Number("2021", grouped = false)),
        row("Distance ridden", ParameterValue.Number("12500", grouped = true, unit = ListingText("km", isKey = false))),
        row("Colour", ParameterValue.Colour(ListingText("Teal", isKey = false), "#008080")),
        row("Comes with", words("bags", "pump", "lights")),
        row("Lock included", ParameterValue.Flag(false)),
        row("Serial number", ParameterValue.Withheld),
    ),
    publishedAt = day,
    viewCount = 128,
)

private fun ready(listing: Listing = bicycle) = ListingState("7", listing, loading = false)

private val offers = listOf(
    ListingCard(1, "Desk lamp with a brass arm", ListingPrice("45.00", "EUR"), "/media/lamp.webp", "Riverside", day, favourite = true),
    ListingCard(2, "Garden bench, oak", ListingPrice("120.00", "EUR"), "/media/bench.webp", "Old Town", day, favourite = false),
    ListingCard(3, "Bicycle, 28 inch, serviced this spring and ready to ride", ListingPrice("1250.50", "EUR"), null, "Hillside", day, favourite = true),
    ListingCard(4, "Bookshelf", null, "/media/shelf.webp", "Riverside", day, status = ListingStatus.Sold, favourite = true),
    ListingCard(5, null, ListingPrice("210.00", "EUR"), "/media/table.webp", "Harbour", day, favourite = false),
    ListingCard(6, "Tent for four", ListingPrice("95.00", "EUR"), "/media/tent.webp", "Lakeside", null, favourite = true),
)

private val told = listOf(
    offers[0].copy(facts = listOf("Used", "Brass"), photoCount = 4),
    offers[1],
    offers[2].copy(facts = listOf("Like new", "28 inch", "Eight gears, rear and front brakes"), photoCount = 2),
    offers[4].copy(facts = listOf("New")),
)

private fun saved(rows: List<ListingCard> = offers, append: AppendStatus = AppendStatus.EndReached) =
    FavouritesState(PagingState(Resource.Ready(rows, Freshness.network(0)), append))

/** What an app would put on the page: its categories, its sellers, its chat and its search. */
@Composable
private fun StoryScope.appSlots(): ListingSlots {
    val own = Untracked("a story")
    return ListingSlots(
        trail = { listOf(ListingCrumb("3", "Sport"), ListingCrumb("31", "Bicycles")) },
        onCategory = { event("category ${it.id}") },
        seller = { StapelListItem("Alex", supporting = "Replies within an hour") },
        contact = { listing ->
            listOf(
                ButtonSpec("Write", { event("write ${listing.sellerId}") }, event = own),
                ButtonSpec("Show phone", { event("phone ${listing.sellerId}") }, variant = ButtonVariant.Secondary, event = own),
            )
        },
        similar = { Cards(offers.take(4)) },
        onShare = { event("share ${it.id}") },
        onReport = { event("report ${it.id}") },
    )
}

@Composable
private fun StoryScope.Detail(state: ListingState, slots: ListingSlots = appSlots()) {
    ListingScreen(state, { event(it.toString()) }, slots)
}

@Composable
private fun StoryScope.Cards(cards: List<ListingCard>, even: Boolean = false) {
    AdaptiveGrid(cards, if (StapelTheme.layout.sizeClass == StapelSizeClass.Phone) 150.dp else 208.dp, Modifier.fillMaxWidth(), StapelTheme.spacing.s2) { card ->
        ListingCardView(card, card.favourite == true, { event("heart ${card.id}") }, { event("open ${card.id}") }, even = even, factsLine = cards.any { it.facts.isNotEmpty() })
    }
}

@Composable
private fun StoryScope.Favourites(state: FavouritesState, measure: PaneMeasure = PaneMeasure.Wide) {
    FavouritesScreen(state, { event(it.toString()) }, { event("open ${it.id}") }, { event("sign in") }, measure = measure)
}

/** A picture drawn from role colours: a horizon with a hill, so that a cut or a turned photo shows. */
private class Landscape(private val sky: Color, private val hill: Color, private val sun: Color) : Painter() {
    override val intrinsicSize: Size = Size(800f, 600f)
    override fun DrawScope.onDraw() {
        drawRect(sky)
        drawCircle(sun, radius = size.minDimension * 0.1f, center = center.copy(x = size.width * 0.75f, y = size.height * 0.28f))
        drawPath(
            Path().apply {
                moveTo(0f, size.height)
                lineTo(0f, size.height * 0.75f)
                quadraticTo(size.width * 0.35f, size.height * 0.35f, size.width * 0.6f, size.height * 0.7f)
                quadraticTo(size.width * 0.8f, size.height * 0.55f, size.width, size.height * 0.8f)
                lineTo(size.width, size.height)
                close()
            },
            hill,
        )
    }
}

/** Draws every picture at once: stories load nothing. */
@Composable
private fun SamplePictures(content: @Composable () -> Unit) {
    val colors = StapelTheme.colors
    val picture = Landscape(colors.infoBg, colors.success, colors.warning)
    val images = object : StapelImages {
        @Composable
        override fun painter(source: String): Painter = picture

        @Composable
        override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(picture)
    }
    CompositionLocalProvider(LocalStapelImages provides images, content = content)
}

private val stories: List<Story> = listOf(
    story("card.grid", "Cards", ru, wide, screen = "Favourites") {
        StapelPage(measure = PaneMeasure.Wide) { Cards(offers) }
    },
    story("cards.facts", "Even cards, some with their facts and the number of photos", ru, wide) {
        StapelPage(measure = PaneMeasure.Wide) { Cards(told, even = true) }
    },
    story("detail.ready", "A listing", ru, wide) { Detail(ready()) },
    story("detail.whole", "A listing, the whole page", ru, wide, height = 1900.dp) { Detail(ready()) },
    story("detail.bare", "A listing with nothing but a price, on an app that adds nothing") {
        Detail(ready(Listing(id = 7, sellerId = "seller-1", price = ListingPrice("60", "EUR"))), ListingSlots())
    },
    story("detail.saved", "A saved listing whose heart was put back") { Detail(ready().copy(favourite = true, favouriteError = offline)) },
    story("detail.archived", "A listing off the board, as its owner sees it", ru) { Detail(ready(bicycle.copy(status = ListingStatus.Archived))) },
    story("detail.withdrawn", "A listing no longer published", ru, wide) { Detail(ListingState("7", loading = false, absence = ListingAbsence.Withdrawn)) },
    story("detail.removed", "A removed listing") { Detail(ListingState("7", loading = false, absence = ListingAbsence.Removed)) },
    story("detail.unknown", "An address without a listing") { Detail(ListingState("lamp", loading = false, absence = ListingAbsence.Unknown)) },
    story("detail.loading", "A listing being read") { Detail(ListingState("7")) },
    story("detail.offline", "A listing that could not be read", ru) { Detail(ListingState("7", loading = false, error = offline)) },
    story("detail.stale", "A held listing that could not be read again") { Detail(ready().copy(error = offline)) },
    story("gallery.viewer", "The photos full size", wide) {
        ListingPhotosViewer(bicycle.photos, start = 1, onPhoto = { event("photo $it") }, onClose = { event("close") })
    },
    story("favourites.ready", "Favourites", ru, wide, screen = "Favourites") { Favourites(saved()) },
    Story("favourites.full", "Favourites over the whole window", "Listings", StoryKind.Screen, states = listOf(desktop), covers = setOf(StoryTarget.Screen("Favourites"))) {
        SamplePictures { Favourites(saved(), PaneMeasure.Full) }
    },
    story("favourites.empty", "Nothing saved", ru, screen = "Favourites") { Favourites(saved(emptyList())) },
    story("favourites.signed_out", "Favourites without a session", ru, screen = "Favourites") { Favourites(FavouritesState(signInRequired = true)) },
    story("favourites.offline", "Favourites that could not be read", screen = "Favourites") { Favourites(FavouritesState(PagingState(Resource.Failed(offline)))) },
    story("favourites.append_failed", "The next page failed", screen = "Favourites") { Favourites(saved(offers.take(2), AppendStatus.Failed(offline))) },
)

/** The stories of the listing screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "listings",
    title = "Listings",
    stories = stories,
    environment = StoryEnvironment(
        bundles = listOf(ListingsUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(listingsErrorCatalogs())) { content() }
        },
    ),
)
