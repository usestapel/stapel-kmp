package stapel.listings.seller.ui.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.flow.drop
import stapel.i18n.CoreUiStrings
import stapel.listings.model.ListingText
import stapel.listings.seller.attributes.AttributeField
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.TermSearch
import stapel.listings.seller.ui.SellerStrings
import stapel.listings.seller.ui.SellerTestTags
import stapel.listings.seller.ui.SellerUiEvents
import stapel.listings.ui.ListingsLook
import stapel.runtime.Untracked
import stapel.ui.DialogSurface
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PICKER_LIST_MAX_HEIGHT
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelDialog
import stapel.ui.StapelListItem
import stapel.ui.StapelProgress
import stapel.ui.StapelSelectField
import stapel.ui.StapelSurface
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ElevationStep
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.SurfaceTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.skin.ToggleKind
import stapel.ui.stapelString

/** So many rows before the last one more are asked for. */
private const val AHEAD = 5

private val Closes = Untracked("closes the terms of a field")

/** What the terms of [value] are called; a term nobody has a name for is shown by its code. */
private fun picked(value: AttributeValue?): List<AttributeOption> = when (value) {
    is AttributeValue.Terms -> value.codes.map { AttributeOption(it, value.labels[it] ?: it) }
    is AttributeValue.Number -> plain(value.number).let { listOf(AttributeOption(it, it)) }
    else -> emptyList()
}

/**
 * A field answered from a vocabulary: it says what is picked and opens the terms, in a sheet on a phone and in a
 * list hanging from the field where there is room for one.
 */
@Composable
internal fun TermsControl(state: ComposeState, field: AttributeField, kind: AttributeKind.Terms, error: String?, onIntent: (ComposeIntent) -> Unit) {
    val slug = field.slug
    val name = ListingsLook.words(ListingText(field.name, field.translatable))
    val label = if (state.attributes[slug]?.required == true) "$name *" else name
    val held = picked(state.content.answers[slug])
    val shown = held.joinToString(", ") { it.label }.ifEmpty { null }?.let { words ->
        listOfNotNull(kind.prefix?.let { ListingsLook.words(ListingText(it, true)) }, words, kind.postfix?.let { ListingsLook.words(ListingText(it, true)) }).joinToString(" ")
    }
    val above = kind.parent?.let { state.schema?.field(it) }?.let { ListingsLook.words(ListingText(it.name, it.translatable)) }.orEmpty()
    val max = kind.max
    val hint = when {
        slug in state.clearedAnswers -> stapelString(SellerStrings.TermsCleared, "field" to above)
        slug in state.onlyAnswers -> stapelString(SellerStrings.TermsOnly)
        slug in state.assistedAnswers -> stapelString(SellerStrings.AssistMark)
        field.help != null -> ListingsLook.words(ListingText(field.help.orEmpty(), field.translatable))
        max != null && max > 1 -> stapelString(SellerStrings.TermsMax, "max" to max.toString())
        else -> null
    }
    val search = state.terms?.takeIf { it.slug == slug }
    // Why nothing can be picked says more than that something is owed.
    val wrong = if (slug in state.unreadTerms && held.isEmpty() && search == null) stapelString(SellerStrings.TermsUnread) else error
    var width by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        StapelSelectField(
            label, shown, { onIntent(ComposeIntent.OpenTerms(slug)) }, Modifier.fillMaxWidth(),
            placeholder = stapelString(SellerStrings.Choose), supportingText = hint, error = wrong, testTag = SellerTestTags.field(slug), event = Untracked("opens the terms of a field"),
        )
        if (search != null) {
            val close = { onIntent(ComposeIntent.CloseTerms) }
            val sheet = StapelTheme.layout.dialogSurface == DialogSurface.Sheet
            // A sheet keeps its height, so that it does not jump under the finger as the list gets shorter.
            val rows = if (sheet) Modifier.height(PICKER_LIST_MAX_HEIGHT) else Modifier.heightIn(min = 160.dp, max = PICKER_LIST_MAX_HEIGHT)
            val terms = @Composable { Terms(search, kind, held, state.attributes[slug]?.forbidden.orEmpty(), rows, onIntent) }
            if (sheet) {
                StapelDialog(
                    onDismiss = close, title = name, testTag = SellerTestTags.terms(slug),
                    actions = if (kind.single) emptyList() else listOf(ButtonSpec(stapelString(CoreUiStrings.Done), close, event = Closes)),
                    content = terms,
                )
            } else {
                Popup(UnderTheField, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
                    StapelSurface(
                        Modifier.width(with(LocalDensity.current) { width.toDp() }).semantics {
                            paneTitle = name
                            dismiss { close(); true }
                        },
                        tone = SurfaceTone.Overlay, elevation = ElevationStep.High, bordered = true, testTag = SellerTestTags.terms(slug),
                    ) { Box(Modifier.padding(StapelTheme.spacing.s2)) { terms() } }
                }
            }
        }
    }
}

/** What is looked for, and what was found. */
@Composable
private fun Terms(search: TermSearch, kind: AttributeKind.Terms, held: List<AttributeOption>, forbidden: Set<String>, rows: Modifier, onIntent: (ComposeIntent) -> Unit) {
    val text = rememberTextFieldState(search.text)
    val find by rememberUpdatedState { typed: String -> onIntent(ComposeIntent.FindTerms(typed)) }
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.drop(1).collect { find(it) } }
    val slug = search.slug
    fun toggle(term: AttributeOption) {
        val on = held.any { it.code == term.code }
        val next = when {
            on && kind.single -> held
            on -> held.filterNot { it.code == term.code }
            kind.single -> listOf(term)
            else -> held + term
        }
        onIntent(ComposeIntent.SetAnswer(slug, kind.answer(next)))
        if (kind.single) onIntent(ComposeIntent.CloseTerms)
    }
    val full = kind.max.let { it != null && it > 1 && held.size >= it }
    // What is picked stays in sight, and can be taken back even when the vocabulary no longer has it.
    val apart = held.filter { term -> search.terms.none { it.code == term.code } }
    val row = @Composable { term: AttributeOption ->
        val on = held.any { it.code == term.code }
        StapelListItem(
            term.label, onClick = null, enabled = on || (!full && term.code !in forbidden),
            accessory = ListItemAccessory.Toggle(if (kind.single) ToggleKind.Radio else ToggleKind.Checkbox, on) { toggle(term) },
            testTag = SellerTestTags.option(slug, term.code), event = FormOnly,
        )
    }
    val list = rememberLazyListState()
    val more by rememberUpdatedState(search.more && !search.loading && search.error == null)
    LaunchedEffect(list) {
        snapshotFlow { more && list.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) >= it.totalItemsCount - AHEAD } }.collect { if (it) onIntent(ComposeIntent.MoreTerms) }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelTextField(text, stapelString(SellerStrings.TermsFind), Modifier.fillMaxWidth(), TextFieldKind.Search, testTag = SellerTestTags.termsFind(slug))
        LazyColumn(rows.fillMaxWidth(), list) {
            itemsIndexed(apart, key = { _, term -> "held:${term.code}" }) { _, term -> row(term) }
            val split = search.popular > 0
            itemsIndexed(search.terms, key = { _, term -> term.code }) { index, term ->
                if (split && index == 0) SectionHeader(stapelString(SellerStrings.TermsPopular), size = SectionHeaderSize.Small)
                if (split && index == search.popular) SectionHeader(stapelString(SellerStrings.TermsAll), size = SectionHeaderSize.Small)
                row(term)
            }
            val error = search.error
            when {
                error != null -> item(key = "error") {
                    ErrorState(
                        error, Modifier.fillMaxWidth(), testTag = SellerTestTags.termsError(slug),
                        retry = TrackedAction({ onIntent(ComposeIntent.MoreTerms) }, SellerUiEvents.LoadRetried.with("screen" to "compose", "part" to "terms")),
                    )
                }
                search.loading -> item(key = "loading") { StapelProgress(modifier = Modifier.padding(StapelTheme.spacing.s2)) }
                search.terms.isEmpty() -> item(key = "none") { EmptyState(stapelString(SellerStrings.TermsNone)) }
            }
        }
    }
}

/** Under the field, or over it where there is no room below, and always inside the window. */
private object UnderTheField : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val over = anchorBounds.top - popupContentSize.height
        val lowest = maxOf(0, windowSize.height - popupContentSize.height)
        val y = if (anchorBounds.bottom <= lowest) anchorBounds.bottom else if (over >= 0) over else lowest
        return IntOffset(anchorBounds.left.coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width)), y)
    }
}
