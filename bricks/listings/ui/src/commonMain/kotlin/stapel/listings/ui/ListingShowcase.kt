package stapel.listings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.listings.model.Listing
import stapel.listings.presentation.ListingIntent
import stapel.listings.presentation.ListingState
import stapel.listings.ui.internal.Beside
import stapel.listings.ui.internal.Heart
import stapel.listings.ui.internal.PHOTO_ASPECT
import stapel.listings.ui.internal.Share
import stapel.listings.ui.internal.WithGallery
import stapel.listings.ui.internal.day
import stapel.listings.ui.internal.listingsImages
import stapel.listings.ui.internal.money
import stapel.listings.ui.internal.shortDay
import stapel.ui.ErrorState
import stapel.ui.LocalStapelChromeTitle
import stapel.ui.PaneMeasure
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelDivider
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.skin.SkeletonShape
import stapel.ui.stapelFocusRing
import stapel.ui.stapelPlural
import stapel.ui.stapelString
import stapel.ui.tracked

/** From this width the photos and the facts stand side by side: a tablet held upright too. */
private val TwoColumnsFrom = 700.dp

/** A way to reach the seller narrower than this breaks its words, or a phone number, over two lines: they stand under each other. */
private val ContactNarrowest = 168.dp

/** Fewer folded parameters than this are not worth a button. */
private const val WORTH_FOLDING = 3

/**
 * One listing for a person who is choosing: another layout of the same page as [ListingScreen]. A host takes it with
 * its screen table: `object MyScreens : ListingsScreens by DefaultListingsScreens { override fun Detail(…) = ListingShowcase(…) }`.
 *
 * Under the photos stand the title as the page's heading, the price with the heart and sharing beside it, and one line
 * with the place, a short date and the views; then the path to the category as a quiet line, the description, the
 * parameters, the seller and [questions]. The title stays on the page whatever chrome is around it. From 700 dp the
 * photos, the description and the parameters take the wider column, and the facts and the ways to reach the seller
 * stand beside them and stay in sight while the page scrolls. On a narrow screen the ways to reach the seller are a bar
 * at the bottom, as on [ListingScreen].
 *
 * [ListingSlots.similar] is drawn as the host gives it, across both columns and without a heading of the page's: a host
 * with several rows of listings, or with none to show, says so itself.
 *
 * @param mine the listing is the reader's own: the page says so with its status, and offers no heart, no report and no
 *   way to write.
 * @param questions what the host offers to ask the seller, under the seller; not drawn when [mine] or off the board.
 * @param foldAfter how many parameters are shown before the button to all of them.
 * @param titleOnScroll the hosting chrome names the page only once its own title is out of sight, by the price over a
 *   short title; before that the chrome's title is blank. For a chrome that draws nothing for a blank title.
 * @param insets what the window takes from the page.
 * @param measure how wide the page may grow.
 */
@Composable
public fun ListingShowcase(
    state: ListingState,
    onIntent: (ListingIntent) -> Unit,
    slots: ListingSlots,
    modifier: Modifier = Modifier,
    mine: Boolean = false,
    questions: ListingSlot? = null,
    foldAfter: Int = 8,
    titleOnScroll: Boolean = false,
    insets: WindowInsets = WindowInsets.safeDrawing,
    measure: PaneMeasure = PaneMeasure.Wide,
) {
    val listing = state.listing
    val images = listingsImages()
    WithGallery(listing?.photos.orEmpty().mapNotNull(images::image)) { gallery ->
        BoxWithConstraints(modifier) {
            val wide = maxWidth >= TwoColumnsFrom
            val open = listing != null && listing.status.onBoard && !mine
            val contact = if (listing != null && open) slots.contact?.actions(listing).orEmpty() else emptyList()
            val bar = contact.isNotEmpty() && !wide
            val chrome = LocalStapelBottomChromeInset.current
            val asked = questions.takeIf { open }
            // What stays in sight beside the photos stands between the bars.
            val clearTop = LocalStapelTopChromeInset.current + insets.asPaddingValues().calculateTopPadding() + StapelTheme.spacing.s2
            val clearBottom = maxHeight - chrome - insets.asPaddingValues().calculateBottomPadding() - StapelTheme.spacing.s2
            var passed by remember(listing?.id) { mutableStateOf(false) }
            if (titleOnScroll && LocalStapelChromeTitle.current != null) ScrolledTitle(listing.takeIf { passed })
            val clear = with(LocalDensity.current) { clearTop.toPx() }
            val watched = if (!titleOnScroll) Modifier else Modifier.onGloballyPositioned { passed = it.positionInRoot().y + it.size.height < clear }
            // The bar takes the room of the chrome under it, so the page does not take it again.
            CompositionLocalProvider(LocalStapelBottomChromeInset provides if (bar) 0.dp else chrome) {
                StapelPage(
                    Modifier.testTag(ListingsTestTags.DETAIL),
                    measure = measure,
                    insets = insets,
                    refresh = if (listing == null) null else PullToRefreshSpec(
                        state.refreshing, { onIntent(ListingIntent.Refresh) }, stapelString(CoreUiStrings.Refresh),
                        event = ListingsUiEvents.Refreshed.with("screen" to "detail"),
                    ),
                    bottomBar = if (!bar) null else {
                        {
                            Column(Modifier.fillMaxWidth().background(StapelTheme.colors.surface).padding(bottom = chrome)) {
                                StapelDivider()
                                Contact(contact, Modifier.padding(horizontal = StapelTheme.layout.pageGutter, vertical = StapelTheme.spacing.s2))
                            }
                        }
                    },
                ) {
                    when {
                        listing == null && state.absence == null && state.error == null -> Coming(wide)
                        listing == null -> Nothing(state, onIntent)
                        else -> {
                            Held(state, onIntent)
                            if (wide) {
                                Beside(
                                    top = clearTop,
                                    bottom = clearBottom,
                                    gap = StapelTheme.spacing.s5,
                                    main = {
                                        Block(Modifier) {
                                            gallery()
                                            Description(listing)
                                            Folded(listing, foldAfter)
                                        }
                                    },
                                    side = {
                                        Block(Modifier) {
                                            Facts(state, listing, onIntent, slots, mine, watched)
                                            if (contact.isNotEmpty()) Contact(contact, narrowest = ContactNarrowest)
                                            slots.seller?.Content(listing)
                                            asked?.Content(listing)
                                        }
                                    },
                                )
                            } else {
                                gallery()
                                Facts(state, listing, onIntent, slots, mine, watched)
                                Description(listing)
                                Folded(listing, foldAfter)
                                slots.seller?.Content(listing)
                                asked?.Content(listing)
                            }
                            slots.similar?.Content(listing)
                            Reporting(listing, slots, mine)
                        }
                    }
                }
            }
        }
    }
}

/** The page while the listing is being read: the photos and the facts keep their places. */
@Composable
private fun Coming(wide: Boolean) {
    val type = StapelTheme.type
    val photo: @Composable () -> Unit = {
        StapelProgress(
            ProgressKind.Skeleton, Modifier.fillMaxWidth().aspectRatio(PHOTO_ASPECT), label = stapelString(ListingsStrings.Loading),
            testTag = ListingsTestTags.PLACEHOLDER, skeleton = SkeletonShape.Block,
        )
    }
    val facts: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            Bone(type.heading, 1, 0.8f)
            Bone(type.heading, 1, 0.4f)
            Bone(type.bodySmall, 1, 0.6f)
        }
    }
    if (wide) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s5)) {
            Box(Modifier.weight(MAIN_SHARE)) { photo() }
            Box(Modifier.weight(1f - MAIN_SHARE)) { facts() }
        }
    } else {
        photo()
        facts()
        Bone(type.body, 4, 1f)
    }
}

/** How much of the width the photos take beside the facts. */
internal const val MAIN_SHARE: Float = 0.58f

/** The title, the price with the buttons beside it, the line of the place, the date and the views, and the path. */
@Composable
private fun Facts(state: ListingState, listing: Listing, onIntent: (ListingIntent) -> Unit, slots: ListingSlots, mine: Boolean, title: Modifier) {
    val type = StapelTheme.type
    val muted = StapelTheme.colors.textMuted
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
        if (mine) Mine(listing)
        StapelText(
            listing.title ?: stapelString(ListingsStrings.Untitled),
            title.padding(top = StapelTheme.spacing.s1).semantics { heading() },
            style = type.title,
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val price = listing.price
            StapelText(
                price?.let(::money) ?: stapelString(ListingsStrings.NoPrice),
                Modifier.weight(1f).testTag(ListingsTestTags.PRICE),
                style = if (price != null) type.heading else type.title,
                color = if (price != null) StapelTheme.colors.text else muted,
            )
            slots.onShare?.takeIf { listing.status.onBoard }?.let { share -> Share(listing.id, { share(listing) }) }
            if (!mine) Heart(listing.id, state.favourite, { onIntent(ListingIntent.ToggleFavourite) }, ListingsTestTags.HEART, ground = false)
        }
        // Beside the heart it is about: at the top of the page nobody would see it.
        state.favouriteError?.let { error ->
            ErrorState(error, Modifier.fillMaxWidth(), onDismiss = { onIntent(ListingIntent.DismissFavouriteError) }, testTag = ListingsTestTags.FAVOURITE_ERROR)
        }
        if (!listing.inStock) StapelText(stapelString(ListingsStrings.OutOfStock), style = type.label)
        val line = listOfNotNull(
            listing.place,
            listing.publishedAt?.let { shortDay(it) }?.unbroken(),
            stapelPlural(ListingsStrings.ViewCount, listing.viewCount.toLong()).unbroken(),
        )
        // A narrow column breaks the line between its parts, never "3 | views".
        StapelText(line.joinToString(" · "), style = type.bodySmall, color = muted)
        listing.expiresAt?.takeIf { mine && listing.status.onBoard }?.let {
            StapelText(stapelString(ListingsStrings.ExpiresAt, "date" to day(it)), style = type.bodySmall, color = muted)
        }
        listing.categoryId?.let { id -> slots.trail?.trail(id) }?.let { Path(it, slots.onCategory) }
    }
}

private fun String.unbroken(): String = replace(' ', '\u00A0')

/** The path in quiet words, on as many lines as it needs; a step opens its category. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Path(trail: List<ListingCrumb>, onCategory: ((ListingCrumb) -> Unit)?) {
    if (trail.isEmpty()) return
    val style = StapelTheme.type.bodySmall
    val muted = StapelTheme.colors.textMuted
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
        trail.forEachIndexed { index, crumb ->
            // The mark stays with the step before it: no line starts with one.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onCategory == null) {
                    StapelText(crumb.name, Modifier.weight(1f, fill = false), style = style, color = muted)
                } else {
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .weight(1f, fill = false)
                            .heightIn(min = StapelTheme.layout.minTouchTarget)
                            .stapelFocusRing(interaction, StapelTheme.shapes.sm)
                            .clickable(
                                interactionSource = interaction, indication = null, role = Role.Button,
                                onClick = tracked(ListingsUiEvents.CategoryOpened.with("id" to crumb.id)) { onCategory(crumb) },
                            )
                            .testTag(ListingsTestTags.crumb(crumb.id)),
                        contentAlignment = Alignment.Center,
                    ) { StapelText(crumb.name, style = style, color = muted) }
                }
                if (index < trail.lastIndex) StapelText(" › ", style = style, color = muted)
            }
        }
    }
}

/** Says that the listing is the reader's own, and its status; [Held] says it for one off the board. */
@Composable
private fun Mine(listing: Listing) {
    val status = ListingsStrings.status(listing.status)?.takeIf { listing.status.onBoard }?.let { stapelString(it) }
    val mine = stapelString(ListingsStrings.Mine)
    StapelBanner(StapelTone.Info, status ?: mine, Modifier.fillMaxWidth(), title = mine.takeIf { status != null }, testTag = ListingsTestTags.MINE)
}

/** The parameters, the first [after] of them until the reader asks for all. */
@Composable
private fun Folded(listing: Listing, after: Int) {
    val all = listing.parameters
    if (all.isEmpty()) return
    var open by rememberSaveable(listing.id) { mutableStateOf(false) }
    val folded = !open && all.size >= after + WORTH_FOLDING
    Section(ListingsStrings.Parameters) {
        Parameters(if (folded) all.take(after) else all)
        if (folded) {
            StapelButton(
                stapelString(ListingsStrings.AllParameters), { open = true }, variant = ButtonVariant.Secondary, fillWidth = true,
                testTag = ListingsTestTags.PARAMETERS_ALL, event = ListingsUiEvents.ParametersUnfolded.with("id" to listing.id.toString()),
            )
        }
    }
}

/** A quiet line at the very end of the page: it is for the few who need it. */
@Composable
private fun Reporting(listing: Listing, slots: ListingSlots, mine: Boolean) {
    val report = slots.onReport?.takeIf { listing.status.onBoard && !mine } ?: return
    val interaction = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .heightIn(min = StapelTheme.layout.minTouchTarget)
                .stapelFocusRing(interaction, StapelTheme.shapes.sm)
                .clickable(
                    interactionSource = interaction, indication = null, role = Role.Button,
                    onClick = tracked(ListingsUiEvents.Reported.with("id" to listing.id.toString())) { report(listing) },
                )
                .padding(horizontal = StapelTheme.spacing.s4)
                .testTag(ListingsTestTags.REPORT),
            contentAlignment = Alignment.Center,
        ) { StapelText(stapelString(ListingsStrings.Report), style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted) }
    }
}

/** What the chrome says once the page's own title is out of sight: the price of [listing] over its title; blank for null. */
@Composable
private fun ScrolledTitle(listing: Listing?) {
    val title = listing?.let { shortened(it.title ?: stapelString(ListingsStrings.Untitled), CHROME_TITLE) }
    val price = listing?.price?.let(::money)
    StapelScreenTitle(price ?: title.orEmpty(), subtitle = title.takeIf { price != null })
}

/** As much of a title as a chrome has room for on a phone, in letters. */
private const val CHROME_TITLE = 28

/** [text] of at most [most] letters, cut after a word with an ellipsis. */
internal fun shortened(text: String, most: Int): String {
    if (text.length <= most) return text
    val cut = text.take(most)
    val word = if (text[most].isWhitespace()) cut else cut.substringBeforeLast(' ', cut)
    return word.trimEnd(' ', ',', '.', '-', '—') + "…"
}
