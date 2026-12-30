package stapel.listings.seller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import stapel.i18n.CoreUiStrings
import stapel.listings.model.ListingStatus
import stapel.listings.model.ListingText
import stapel.listings.seller.ComposeField
import stapel.listings.seller.DraftIssue
import stapel.listings.seller.FieldRule
import stapel.listings.seller.ListingPlace
import stapel.listings.seller.attributes.AttributeField
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeState
import stapel.listings.seller.presentation.AssistState
import stapel.listings.seller.presentation.ComposeBlock
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposeSection
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.ComposeStep
import stapel.listings.seller.presentation.FieldsState
import stapel.listings.seller.presentation.LeaveState
import stapel.listings.seller.presentation.SaveState
import stapel.listings.seller.ui.internal.AttributeControl
import stapel.listings.seller.ui.internal.ComposePhotos
import stapel.listings.seller.ui.internal.FormOnly
import stapel.listings.seller.ui.internal.LongHelp
import stapel.listings.seller.ui.internal.NumberLook
import stapel.listings.seller.ui.internal.TermsControl
import stapel.listings.seller.ui.internal.boundField
import stapel.listings.seller.ui.internal.plain
import stapel.listings.ui.ListingsLook
import stapel.listings.ui.ListingsStrings
import stapel.result.CoreErrorCodes
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.StapelToggle
import stapel.ui.StapelTone
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.TextFieldKind
import stapel.ui.skin.ToggleKind
import stapel.ui.stapelString

/**
 * The form a listing is written in (`listings.compose`), one step at a time: the photos, the title and the text,
 * the category, the category's own fields, then the price, the place and publishing. Nothing optional is drawn
 * before the deployment said what it offers; the form is usable while photos upload, fields load, the draft is
 * saved and the assistant works.
 *
 * @param slots the host's parts of the form.
 * @param onSignIn opens the app's sign-in for a reader without an account; null offers none.
 * @param measure how wide the page may grow.
 */
@Composable
public fun ComposeListingScreen(
    state: ComposeState,
    onIntent: (ComposeIntent) -> Unit,
    slots: ComposeSlots,
    onSignIn: (() -> Unit)?,
    modifier: Modifier = Modifier,
    measure: PaneMeasure = PaneMeasure.Reading,
) {
    val ready = state.offer != null && !state.loading && !state.signInRequired && state.loadError == null
    // The small copy of an edited photo is made after its editor has closed: that work is the form's, not the overlay's.
    val exports = rememberCoroutineScope()
    // How often the seller asked for the way on, or for what is missing: each time the first of it is brought into view.
    var asked by rememberSaveable { mutableIntStateOf(0) }
    val chrome = LocalStapelBottomChromeInset.current
    // The bar takes the room of the chrome under it, so the page does not take it again.
    CompositionLocalProvider(LocalStapelBottomChromeInset provides if (ready) 0.dp else chrome) {
        StapelPage(
            modifier.testTag(SellerTestTags.COMPOSE),
            bottomBar = if (ready) ({ Bar(state, { asked++; onIntent(it) }, placeless(state, slots), measure, chrome) }) else null,
            measure = measure,
            title = stapelString(if (state.address == null || state.status == ListingStatus.Draft) SellerStrings.NewTitle else SellerStrings.EditTitle),
            navigation = IconButtonSpec(StapelIconIds.Close, stapelString(CoreUiStrings.Close), { onIntent(ComposeIntent.Close) }, event = SellerUiEvents.ComposeClosed),
        ) {
            val loadError = state.loadError
            Leaving(state, onIntent)
            when {
                state.signInRequired -> EmptyState(
                    stapelString(SellerStrings.NavCompose),
                    Modifier.fillMaxWidth(),
                    description = stapelString(SellerStrings.ComposeSignIn),
                    icon = StapelIconIds.LogIn,
                    action = onSignIn?.let { ButtonSpec(stapelString(ListingsStrings.SignIn), it, event = SellerUiEvents.SignInOpened.with("screen" to "compose")) },
                    testTag = SellerTestTags.COMPOSE_SIGN_IN,
                )
                // Asking again brings the same answer: there is nothing to retry.
                loadError?.code == CoreErrorCodes.ContractDecode && state.address != null -> EmptyState(
                    stapelString(SellerStrings.ComposeUnreadable),
                    Modifier.fillMaxWidth(),
                    description = stapelString(SellerStrings.ComposeUnreadableText),
                    testTag = SellerTestTags.COMPOSE_ERROR,
                )
                loadError != null -> ErrorState(
                    loadError,
                    Modifier.fillMaxWidth(),
                    retry = TrackedAction({ onIntent(ComposeIntent.Retry) }, SellerUiEvents.LoadRetried.with("screen" to "compose", "part" to "first")),
                    testTag = SellerTestTags.COMPOSE_ERROR,
                )
                !ready -> StapelProgress(label = stapelString(CoreUiStrings.Loading))
                else -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4)) {
                    if (state.behind) Behind(onIntent)
                    Progress(state)
                    Notices(state, onIntent)
                    // A step's fields are its own: the text of one never shows up in another's.
                    key(state.step) { Step(state, onIntent, slots, exports, asked) }
                    Owed(state) { asked++ }
                }
            }
        }    }
}

/**
 * A point on the map is owed and this app has nothing to pick one with: a name typed into a field is not a place
 * the server takes, so the listing cannot be published from here.
 */
private fun placeless(state: ComposeState, slots: ComposeSlots): Boolean = state.offer?.place == FieldRule.Required && slots.place == null

/** What an issue is about, as the form calls it. */
@Composable
private fun partName(state: ComposeState, issue: DraftIssue): String = when (issue.field) {
    ComposeField.Photos -> stapelString(SellerStrings.StepPhotos)
    ComposeField.Title -> stapelString(SellerStrings.TitleLabel)
    ComposeField.Description -> stapelString(SellerStrings.DescriptionLabel)
    ComposeField.Category -> stapelString(SellerStrings.StepCategory)
    ComposeField.Attribute -> issue.slug?.let { state.schema?.field(it) }?.let { ListingsLook.words(ListingText(it.name, it.translatable)) } ?: stapelString(SellerStrings.StepDetails)
    ComposeField.Price -> stapelString(SellerStrings.PriceLabel)
    ComposeField.Place -> stapelString(SellerStrings.PlaceLabel)
    ComposeField.Contacts -> stapelString(SellerStrings.ContactsLabel)
}

/** What is wrong, in the words of the part it is about. */
@Composable
private fun problemText(issue: DraftIssue): String {
    val bound = issue.bound?.let(::plain).orEmpty()
    return when (issue.problem) {
        AttributeProblem.Missing -> when (issue.field) {
            ComposeField.Photos -> stapelString(SellerStrings.PhotoRequired)
            ComposeField.Category -> stapelString(SellerStrings.CategoryRequired)
            else -> stapelString(SellerStrings.ProblemMissing)
        }
        AttributeProblem.Below -> stapelString(SellerStrings.ProblemBelow, "bound" to bound)
        AttributeProblem.Above -> when (issue.field) {
            ComposeField.Photos -> stapelString(SellerStrings.PhotosRefused, "max" to bound)
            ComposeField.Title -> stapelString(SellerStrings.TitleTooLong, "max" to bound)
            else -> stapelString(SellerStrings.ProblemAbove, "bound" to bound)
        }
        AttributeProblem.Format -> when (issue.field) {
            ComposeField.Price -> stapelString(SellerStrings.PriceInvalid)
            ComposeField.Place -> stapelString(SellerStrings.PlaceIncomplete)
            else -> stapelString(SellerStrings.ProblemFormat)
        }
        AttributeProblem.NotAnOption -> stapelString(SellerStrings.ProblemOption)
        AttributeProblem.Unsupported -> stapelString(SellerStrings.ProblemUnsupported)
        AttributeProblem.Refused -> stapelString(SellerStrings.ProblemRefused)
    }
}

/** What to say under the part [field] (and, for a field of the category, [slug]) on the step on screen. */
@Composable
private fun errorOf(state: ComposeState, field: ComposeField, slug: String? = null): String? =
    state.shown(state.step).firstOrNull { it.field == field && it.slug == slug }?.let { problemText(it) }

@Composable
private fun stepName(step: ComposeStep): String = when (step) {
    ComposeStep.Photos -> stapelString(SellerStrings.StepPhotos)
    ComposeStep.Describe -> stapelString(SellerStrings.StepDescribe)
    ComposeStep.Category -> stapelString(SellerStrings.StepCategory)
    is ComposeStep.Details -> step.group ?: stapelString(SellerStrings.StepDetails)
    ComposeStep.More -> stapelString(SellerStrings.StepMore)
    ComposeStep.Finish -> stapelString(SellerStrings.StepFinish)
}

private fun stepId(step: ComposeStep): String = when (step) {
    ComposeStep.Photos -> "photos"
    ComposeStep.Describe -> "describe"
    ComposeStep.Category -> "category"
    is ComposeStep.Details -> "details"
    ComposeStep.More -> "more"
    ComposeStep.Finish -> "finish"
}

@Composable
private fun Progress(state: ComposeState) {
    val index = state.steps.indexOf(state.step) + 1
    val name = stepName(state.step)
    Column(Modifier.fillMaxWidth().testTag(SellerTestTags.STEP), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        SectionHeader(name, caption = stapelString(SellerStrings.StepOf, "index" to index, "total" to state.steps.size))
        StapelProgress(ProgressKind.Linear, Modifier.fillMaxWidth(), fraction = index.toFloat() / state.steps.size)
    }
}

/** What happened beside the form: the assistant, a category that dropped answers, photos that did not fit, why publishing waits or failed. */
@Composable
private fun Notices(state: ComposeState, onIntent: (ComposeIntent) -> Unit) {
    fun answered(answer: String) = SellerUiEvents.ComposeAssist.with("answer" to answer)
    val optOut = ButtonSpec(stapelString(SellerStrings.AssistOptOut), { onIntent(ComposeIntent.AssistOptOut) }, ButtonVariant.Text, event = answered("opt_out"))
    when (val assist = state.assist) {
        AssistState.Working -> StapelBanner(StapelTone.Info, stapelString(SellerStrings.AssistWorking), Modifier.fillMaxWidth(), action = optOut, testTag = SellerTestTags.ASSIST)
        AssistState.Done -> if (state.assisted > 0) {
            StapelBanner(StapelTone.Success, stapelString(SellerStrings.AssistDone), Modifier.fillMaxWidth(), testTag = SellerTestTags.ASSIST)
        }
        is AssistState.Failed -> if (state.step == ComposeStep.Photos || !state.assistPassed) StapelBanner(
            StapelTone.Warning, stapelString(SellerStrings.AssistFailed), Modifier.fillMaxWidth(),
            action = ButtonSpec(stapelString(SellerStrings.AssistAgain), { onIntent(ComposeIntent.AssistAgain) }, ButtonVariant.Text, event = answered("again")),
            onDismiss = { onIntent(ComposeIntent.AssistOptOut) },
            testTag = SellerTestTags.ASSIST,
        )
        AssistState.Off, AssistState.Idle, AssistState.OptedOut -> Unit
    }
    val dismiss = { onIntent(ComposeIntent.DismissNotices) }
    if (state.dropped > 0) StapelBanner(StapelTone.Info, stapelString(if (state.droppedInPlace) SellerStrings.AnswersDropped else SellerStrings.CategoryDropped, "count" to state.dropped), Modifier.fillMaxWidth(), onDismiss = dismiss)
    if (state.photosRefused > 0) {
        StapelBanner(StapelTone.Warning, stapelString(SellerStrings.PhotosRefused, "max" to (state.offer?.maxPhotos ?: 0)), Modifier.fillMaxWidth(), onDismiss = dismiss)
    }
    val block = when (state.block) {
        ComposeBlock.PhotosPending -> SellerStrings.BlockedPhotosPending
        ComposeBlock.PhotosFailed -> SellerStrings.BlockedPhotosFailed
        ComposeBlock.FieldsUnavailable -> SellerStrings.BlockedDetails
        ComposeBlock.Incomplete -> SellerStrings.BlockedIncomplete
        ComposeBlock.OffTheBoard -> SellerStrings.OffTheBoard
        null -> null
    }
    if (block != null) StapelBanner(StapelTone.Warning, stapelString(block), Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, onDismiss = dismiss, testTag = SellerTestTags.BLOCK)
    state.publishError?.let { ErrorState(it, Modifier.fillMaxWidth(), onDismiss = dismiss, testTag = SellerTestTags.PUBLISH_ERROR) }
}

/** The form was asked to close and is still here: why, and the way out all the same. */
@Composable
private fun Leaving(state: ComposeState, onIntent: (ComposeIntent) -> Unit) {
    val text = when (state.leaving) {
        LeaveState.NotSaved -> SellerStrings.LeaveNotSaved
        LeaveState.Publishing -> SellerStrings.LeavePublishing
        LeaveState.Waiting, null -> return
    }
    StapelBanner(
        if (state.leaving == LeaveState.NotSaved) StapelTone.Warning else StapelTone.Info, stapelString(text),
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        action = ButtonSpec(stapelString(SellerStrings.LeaveAnyway), { onIntent(ComposeIntent.Leave) }, ButtonVariant.Text, event = SellerUiEvents.ComposeClosed),
        onDismiss = { onIntent(ComposeIntent.DismissNotices) }, testTag = SellerTestTags.LEAVING,
    )
}

/** Another form wrote the listing since: whose text stays is the seller's choice, and nothing goes out before it. */
@Composable
private fun Behind(onIntent: (ComposeIntent) -> Unit) {
    fun answered(answer: String) = SellerUiEvents.ComposeBehindAnswered.with("answer" to answer)
    Column(Modifier.fillMaxWidth().testTag(SellerTestTags.BEHIND), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        StapelBanner(StapelTone.Warning, stapelString(SellerStrings.BehindText), Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
        StapelButton(stapelString(SellerStrings.BehindTakeNewer), { onIntent(ComposeIntent.TakeNewer) }, variant = ButtonVariant.Secondary, event = answered("newer"), testTag = SellerTestTags.TAKE_NEWER)
        StapelButton(stapelString(SellerStrings.BehindKeepMine), { onIntent(ComposeIntent.KeepMine) }, variant = ButtonVariant.Secondary, event = answered("mine"), testTag = SellerTestTags.KEEP_MINE)
    }
}

@Composable
private fun Step(state: ComposeState, onIntent: (ComposeIntent) -> Unit, slots: ComposeSlots, exports: CoroutineScope, asked: Int) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
        when (val step = state.step) {
            ComposeStep.Photos -> ComposePhotos(state, errorOf(state, ComposeField.Photos), onIntent, exports)
            ComposeStep.Describe -> Describe(state, onIntent)
            ComposeStep.Category -> Category(state, onIntent, slots)
            is ComposeStep.Details, ComposeStep.More -> Fields(state, step, asked, onIntent)
            ComposeStep.Finish -> Finish(state, onIntent, slots)
        }
    }
}

@Composable
private fun Describe(state: ComposeState, onIntent: (ComposeIntent) -> Unit) {
    val mark = stapelString(SellerStrings.AssistMark)
    val title = boundField(state.content.title, state.edition) { onIntent(ComposeIntent.SetTitle(it)) }
    StapelTextField(
        title, stapelString(SellerStrings.TitleLabel) + " *", Modifier.fillMaxWidth(),
        supportingText = mark.takeIf { ComposeField.Title in state.assistedParts }, error = errorOf(state, ComposeField.Title), testTag = SellerTestTags.TITLE,
    )
    val text = boundField(state.content.description, state.edition) { onIntent(ComposeIntent.SetDescription(it)) }
    StapelTextField(
        text, stapelString(SellerStrings.DescriptionLabel) + " *", Modifier.fillMaxWidth(), TextFieldKind.Multiline,
        supportingText = mark.takeIf { ComposeField.Description in state.assistedParts }, error = errorOf(state, ComposeField.Description),
        minLines = 4, maxLines = 12, testTag = SellerTestTags.DESCRIPTION,
    )
}

@Composable
private fun Category(state: ComposeState, onIntent: (ComposeIntent) -> Unit, slots: ComposeSlots) {
    val error = errorOf(state, ComposeField.Category)
    val slot = slots.category
    if (slot != null) {
        slot.Content(state.content.categoryId, state.content.categoryLabel) { id, label -> onIntent(ComposeIntent.PickCategory(id, label)) }
        if (error != null) StapelText(error, style = StapelTheme.type.caption, color = StapelTheme.colors.error)
    } else {
        val id = boundField(state.content.categoryId.orEmpty(), state.edition) { typed -> typed.trim().takeIf(String::isNotEmpty)?.let { onIntent(ComposeIntent.PickCategory(it)) } }
        StapelTextField(id, stapelString(SellerStrings.StepCategory) + " *", Modifier.fillMaxWidth(), error = error, testTag = SellerTestTags.CATEGORY)
    }
    if (ComposeField.Category in state.assistedParts && error == null) {
        StapelText(stapelString(SellerStrings.AssistMark), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
    }
    when (val fields = state.fields) {
        FieldsState.Loading -> StapelProgress(label = stapelString(SellerStrings.DetailsLoading))
        is FieldsState.Failed -> ErrorState(
            fields.error,
            Modifier.fillMaxWidth(),
            retry = TrackedAction({ onIntent(ComposeIntent.Retry) }, SellerUiEvents.LoadRetried.with("screen" to "compose", "part" to "fields")),
            testTag = SellerTestTags.FIELDS_ERROR,
        )
        FieldsState.None, is FieldsState.Ready -> Unit
    }
}

/** The fields of [step]; the first one that holds the seller up comes into view when they ask for the way on ([asked]), its section open. */
@Composable
private fun Fields(state: ComposeState, step: ComposeStep, asked: Int, onIntent: (ComposeIntent) -> Unit) {
    val places = remember { mutableMapOf<String, BringIntoViewRequester>() }
    val wrong = state.shown(step).firstNotNullOfOrNull { it.slug }
    val sections = state.sections
    // What is folded: a section opens by itself once something in it is owed, and stays as the seller left it.
    val open = rememberSaveable(saver = OpenSections) { mutableStateMapOf<String, Boolean>() }
    val first by rememberUpdatedState(wrong)
    LaunchedEffect(asked, step in state.flagged, state.refused, state.unsent) {
        val slug = first ?: return@LaunchedEffect
        if (step == ComposeStep.More) state.schema?.field(slug)?.group?.let { open[it] = true }
        // The section is laid out before anything in it can be scrolled to.
        repeat(2) { withFrameNanos {} }
        places[slug]?.bringIntoView()
    }
    if (step != ComposeStep.More) return state.fieldsOf(step).forEach { Field(state, it, places, onIntent) }
    for (section in sections) {
        key(section.name) {
            val name = section.name
            if (name != null && section.required) LaunchedEffect(Unit) { open[name] = true }
            // Fields outside any section have no name to be folded under.
            val unfolded = name == null || open[name] ?: section.required
            if (name != null) SectionRow(section, name, unfolded) { open[name] = !unfolded }
            if (unfolded) section.fields.forEach { Field(state, it, places, onIntent) }
        }
    }
}

/** A section of the step of the rest: what it is called, what is owed in it, how much of it is answered. */
@Composable
private fun SectionRow(section: ComposeSection, name: String, open: Boolean, onToggle: () -> Unit) {
    val owed = section.unsettled.map { ListingsLook.words(ListingText(it.name, it.translatable)) }
    val lines = listOfNotNull(
        stapelString(SellerStrings.Owed, "fields" to owed.joinToString(", ")).takeIf { owed.isNotEmpty() },
        stapelString(SellerStrings.SectionAnswered, "count" to section.answered).takeIf { section.answered > 0 },
    )
    StapelListItem(
        name + if (section.required) " *" else "",
        Modifier.fillMaxWidth().semantics { if (open) collapse { onToggle(); true } else expand { onToggle(); true } },
        supporting = lines.joinToString("\n").ifEmpty { null },
        trailing = { StapelIconView(StapelIconIds.ChevronDown, null, Modifier.rotate(if (open) 180f else 0f), size = 20.dp, tint = StapelTheme.colors.textMuted) },
        onClick = onToggle, testTag = SellerTestTags.section(name), event = FormOnly,
    )
}

private val OpenSections = listSaver<SnapshotStateMap<String, Boolean>, Pair<String, Boolean>>(
    save = { it.toList() }, restore = { mutableStateMapOf<String, Boolean>().apply { putAll(it) } },
)

@Composable
private fun Field(state: ComposeState, field: AttributeField, places: MutableMap<String, BringIntoViewRequester>, onIntent: (ComposeIntent) -> Unit) {
    key(field.slug) {
        val place = remember { places.getOrPut(field.slug) { BringIntoViewRequester() } }
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(place), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            val kind = field.kind
            if (kind is AttributeKind.Terms) {
                TermsControl(state, field, kind, errorOf(state, ComposeField.Attribute, field.slug), onIntent)
            } else {
                AttributeControl(
                    field = field,
                    value = state.content.answers[field.slug],
                    state = state.attributes[field.slug] ?: AttributeState(),
                    error = errorOf(state, ComposeField.Attribute, field.slug),
                    assisted = field.slug in state.assistedAnswers,
                    edition = state.edition,
                    onAnswer = { onIntent(ComposeIntent.SetAnswer(field.slug, it)) },
                )
            }
            LongHelp(field)
        }
    }
}

@Composable
private fun Finish(state: ComposeState, onIntent: (ComposeIntent) -> Unit, slots: ComposeSlots) {
    val offer = state.offer ?: return
    if (state.live) StapelBanner(StapelTone.Info, stapelString(SellerStrings.LiveNote), Modifier.fillMaxWidth())
    if (!state.publishable) StapelBanner(StapelTone.Info, stapelString(SellerStrings.OffTheBoard), Modifier.fillMaxWidth(), testTag = SellerTestTags.OFF_THE_BOARD)
    if (offer.price != FieldRule.Off) {
        val required = offer.price == FieldRule.Required
        val price = boundField(state.content.price, state.edition) { onIntent(ComposeIntent.SetPrice(it)) }
        StapelTextField(
            price, stapelString(SellerStrings.PriceLabel) + if (required) " *" else "", Modifier.fillMaxWidth(), TextFieldKind.Number,
            error = errorOf(state, ComposeField.Price), enabled = !state.content.noPrice, suffix = ListingsLook.currency(state.content.currency ?: offer.currency), testTag = SellerTestTags.PRICE,
            outputTransformation = NumberLook(ListingsLook.point(), grouped = true),
        )
        StapelToggle(
            ToggleKind.Checkbox, state.content.noPrice, { onIntent(ComposeIntent.SetNoPrice(it)) }, stapelString(SellerStrings.NoPriceToggle),
            Modifier.fillMaxWidth().heightIn(min = StapelTheme.layout.controlHeight), testTag = SellerTestTags.NO_PRICE, event = FormOnly,
        )
    }
    if (offer.place != FieldRule.Off) {
        val error = errorOf(state, ComposeField.Place)
        val slot = slots.place
        if (slot != null) {
            SectionHeader(stapelString(SellerStrings.PlaceLabel) + if (offer.place == FieldRule.Required) " *" else "", size = SectionHeaderSize.Small)
            slot.Content(state.content.place, error) { onIntent(ComposeIntent.SetPlace(it)) }
        } else if (offer.place == FieldRule.Required) {
            // Without the app's own control there is no point on the map to give, and a typed name would only be refused.
            StapelBanner(StapelTone.Warning, stapelString(SellerStrings.PlaceUnavailable), Modifier.fillMaxWidth(), testTag = SellerTestTags.PLACE_UNAVAILABLE)
        } else {
            val place = boundField(state.content.place?.label.orEmpty(), state.edition) { typed -> onIntent(ComposeIntent.SetPlace(typed.takeIf(String::isNotBlank)?.let { ListingPlace(it) })) }
            StapelTextField(
                place, stapelString(SellerStrings.PlaceLabel) + if (offer.place == FieldRule.Required) " *" else "", Modifier.fillMaxWidth(),
                error = error, leadingIcon = StapelIconIds.MapPin, testTag = SellerTestTags.PLACE,
            )
        }
    }
    val contacts = slots.contacts
    if (offer.contacts != FieldRule.Off && contacts != null) {
        SectionHeader(stapelString(SellerStrings.ContactsLabel) + if (offer.contacts == FieldRule.Required) " *" else "", size = SectionHeaderSize.Small)
        contacts.Content(state.draftId, errorOf(state, ComposeField.Contacts)) { onIntent(ComposeIntent.ContactsAnswered(it)) }
    }
}

/** What the step on screen still owes, once the seller tried to leave it. */
@Composable
private fun Owed(state: ComposeState, onShow: () -> Unit) {
    val owed = state.shown(state.step)
    if (owed.isEmpty()) return
    val names = owed.map { partName(state, it) }.distinct().joinToString(", ")
    StapelBanner(
        StapelTone.Warning, stapelString(SellerStrings.Owed, "fields" to names),
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        action = ButtonSpec(stapelString(SellerStrings.ShowOwed), onShow, ButtonVariant.Text, event = FormOnly).takeIf { owed.any { it.slug != null } },
        testTag = SellerTestTags.OWED,
    )
}

/** The bar under the form, as wide as the form and above the host's floating chrome: where saving stands, back, and next or publish. */
@Composable
private fun Bar(state: ComposeState, onIntent: (ComposeIntent) -> Unit, placeless: Boolean, measure: PaneMeasure, chrome: Dp) {
    val first = state.steps.firstOrNull() == state.step
    val last = state.steps.lastOrNull() == state.step
    val column = Modifier.fillMaxWidth().wrapContentWidth().then(measure.maxWidthDp?.let { Modifier.widthIn(max = it.dp) } ?: Modifier).fillMaxWidth()
    Column(
        column.padding(bottom = chrome).padding(horizontal = StapelTheme.layout.pageGutter, vertical = StapelTheme.spacing.s3),
        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
    ) {
        val save = when (state.save) {
            SaveState.Idle -> null
            SaveState.Saving -> SellerStrings.Saving
            SaveState.Saved -> SellerStrings.Saved
            is SaveState.Failed -> SellerStrings.SaveFailed
        }
        if (save != null && state.offer?.drafts == true) {
            StapelText(
                stapelString(save), Modifier.testTag(SellerTestTags.SAVE), style = StapelTheme.type.caption,
                color = if (state.save is SaveState.Failed) StapelTheme.colors.error else StapelTheme.colors.textMuted,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            fun opened(by: String) = SellerUiEvents.ComposeStepOpened.with("step" to stepId(state.step), "by" to by)
            if (!first) {
                StapelButton(
                    stapelString(CoreUiStrings.Back), { onIntent(ComposeIntent.Back) }, Modifier.weight(1f),
                    variant = ButtonVariant.Secondary, fillWidth = true, testTag = SellerTestTags.BACK, event = opened("back"),
                )
            }
            if (last && !state.publishable) {
                // A listing off the board is saved here and put back from the seller's own listings.
                StapelButton(stapelString(CoreUiStrings.Done), { onIntent(ComposeIntent.Close) }, Modifier.weight(1f), fillWidth = true, testTag = SellerTestTags.DONE, event = SellerUiEvents.ComposeClosed)
            } else if (last) {
                StapelButton(
                    stapelString(if (state.live) SellerStrings.PublishChanges else SellerStrings.Publish), { onIntent(ComposeIntent.Publish) }, Modifier.weight(if (state.live) 1.8f else 1f),
                    enabled = !placeless, loading = state.publishing, fillWidth = true, testTag = SellerTestTags.PUBLISH, event = SellerUiEvents.ComposePublished.with("live" to state.live.toString()),
                )
            } else {
                StapelButton(stapelString(if (state.skippable) SellerStrings.Skip else SellerStrings.Next), { onIntent(ComposeIntent.Next) }, Modifier.weight(1f), fillWidth = true, testTag = SellerTestTags.NEXT, event = opened("next"))
            }
        }
    }
}
