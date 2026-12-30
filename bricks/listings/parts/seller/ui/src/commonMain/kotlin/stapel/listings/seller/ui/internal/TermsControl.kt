package stapel.listings.seller.ui.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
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
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PICKER_LIST_MAX_HEIGHT
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelDialog
import stapel.ui.StapelListItem
import stapel.ui.StapelProgress
import stapel.ui.StapelSelectField
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ListItemAccessory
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
 * A field answered from a vocabulary: it says what is picked and opens the terms, on the surface every choice opens on.
 * `PickerSheet` filters a list it was given whole; these terms are looked for by their source and come by pages.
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
    val help = helpOf(field, name)
    val hint = when {
        slug in state.clearedAnswers -> stapelString(SellerStrings.TermsCleared, "field" to above)
        slug in state.onlyAnswers -> stapelString(SellerStrings.TermsOnly)
        slug in state.assistedAnswers -> stapelString(SellerStrings.AssistMark)
        help != null -> help
        max != null && max > 1 -> stapelString(SellerStrings.TermsMax, "max" to max.toString())
        else -> null
    }
    val search = state.terms?.takeIf { it.slug == slug }
    // Why nothing can be picked says more than that something is owed.
    val wrong = if (slug in state.unreadTerms && held.isEmpty() && search == null) stapelString(SellerStrings.TermsUnread) else error
    StapelSelectField(
        label, shown, { onIntent(ComposeIntent.OpenTerms(slug)) }, Modifier.fillMaxWidth(),
        placeholder = stapelString(SellerStrings.Choose), supportingText = hint, error = wrong, testTag = SellerTestTags.field(slug), event = Untracked("opens the terms of a field"),
    )
    if (search != null) {
        val close = { onIntent(ComposeIntent.CloseTerms) }
        StapelDialog(
            onDismiss = close, title = name, testTag = SellerTestTags.terms(slug),
            actions = when {
                !kind.single -> listOf(ButtonSpec(stapelString(CoreUiStrings.Done), close, event = Closes))
                held.isEmpty() -> emptyList()
                else -> listOf(clearing { onIntent(ComposeIntent.SetAnswer(slug, null)); close() })
            },
        ) { Terms(search, kind, held, state.attributes[slug]?.forbidden.orEmpty(), onIntent) }
    }
}

/** What is looked for, and what was found. */
@Composable
private fun Terms(search: TermSearch, kind: AttributeKind.Terms, held: List<AttributeOption>, forbidden: Set<String>, onIntent: (ComposeIntent) -> Unit) {
    val text = rememberTextFieldState(search.text)
    val find by rememberUpdatedState { typed: String -> onIntent(ComposeIntent.FindTerms(typed)) }
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.drop(1).collect { find(it) } }
    val slug = search.slug
    fun toggle(term: AttributeOption) {
        val on = held.any { it.code == term.code }
        // The one that is picked already is the answer again: what hangs on it stays.
        if (kind.single && on) return onIntent(ComposeIntent.CloseTerms)
        val next = when {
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
        // The height stays, so that nothing jumps under the finger as the list gets shorter.
        LazyColumn(Modifier.fillMaxWidth().height(PICKER_LIST_MAX_HEIGHT), list) {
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
