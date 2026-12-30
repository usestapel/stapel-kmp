package stapel.listings.seller.presentation

import stapel.listings.error.ListingsError
import stapel.listings.model.ListingStatus
import stapel.listings.seller.ComposeField
import stapel.listings.seller.ComposePhoto
import stapel.listings.seller.DraftContent
import stapel.listings.seller.DraftIssue
import stapel.listings.seller.ListingPicture
import stapel.listings.seller.ListingPlace
import stapel.listings.seller.SellerOffer
import stapel.listings.seller.attributes.AttributeField
import stapel.listings.seller.attributes.AttributeGroup
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeState
import stapel.listings.seller.attributes.AttributeValue

/** One step of writing a listing. */
public sealed interface ComposeStep {
    /** The photos. */
    public data object Photos : ComposeStep

    /** The title and the text. */
    public data object Describe : ComposeStep

    /** The category. */
    public data object Category : ComposeStep

    /**
     * A section of the category's form with a field that is always owed.
     *
     * @property group the section, as the fields name it.
     */
    public data class Details(val group: String?) : ComposeStep

    /** All other sections ([ComposeState.sections]): owed only when an answer given elsewhere makes them so. */
    public data object More : ComposeStep

    /** The price, the place, how to reach the seller, and publishing. */
    public data object Finish : ComposeStep
}

/** The form of the picked category. */
public sealed interface FieldsState {
    /** No category is picked, or the app has no source of forms: there are no fields. */
    public data object None : FieldsState

    /** Being read. */
    public data object Loading : FieldsState

    /**
     * Read.
     *
     * @property schema the form.
     */
    public data class Ready(val schema: AttributeSchema) : FieldsState

    /**
     * Could not be read; publishing waits for it.
     *
     * @property error why.
     */
    public data class Failed(val error: ListingsError) : FieldsState
}

/** Where saving the draft stands. */
public sealed interface SaveState {
    /** Nothing was saved yet. */
    public data object Idle : SaveState

    /** Being saved. */
    public data object Saving : SaveState

    /** The server holds what the form holds. */
    public data object Saved : SaveState

    /**
     * The last save failed; the next change, or publishing, tries again.
     *
     * @property error why.
     */
    public data class Failed(val error: ListingsError) : SaveState
}

/** Where the assistant stands. The form never waits for it. */
public sealed interface AssistState {
    /** Not offered here. */
    public data object Off : AssistState

    /** Offered; nothing to work on yet. */
    public data object Idle : AssistState

    /** Working. */
    public data object Working : AssistState

    /** Finished; [ComposeState.assisted] says how much of the form it wrote. */
    public data object Done : AssistState

    /**
     * Gave up; it is not asked again unless the seller asks.
     *
     * @property error why.
     */
    public data class Failed(val error: ListingsError) : AssistState

    /** The seller fills the form in alone. */
    public data object OptedOut : AssistState
}

/**
 * The terms of one field while the seller looks through them.
 *
 * @property slug the field.
 * @property text what is looked for; empty for the whole level.
 * @property terms what was found so far, all of it for [text]: while another text is looked for there is nothing to pick.
 * @property popular how many of the first of [terms] are the ones most often picked.
 * @property loading they are being read, the first ones or more of them.
 * @property more there are more to read.
 * @property error why they could not be read; what was read before stays.
 */
public data class TermSearch(
    val slug: String,
    val text: String = "",
    val terms: List<AttributeOption> = emptyList(),
    val popular: Int = 0,
    val loading: Boolean = true,
    val more: Boolean = false,
    val error: ListingsError? = null,
)

/**
 * A section of [ComposeStep.More]: nothing in it is owed from the start, an answer given elsewhere may change that.
 *
 * @property name what the section is called; null for the fields outside any.
 * @property fields the fields it asks now.
 * @property required an answer in it is owed now, given or not.
 * @property unsettled its fields that hold the listing up: owed without an answer, or with one that is not taken.
 * @property answered how many of its fields have an answer.
 */
public data class ComposeSection(
    val name: String?,
    val fields: List<AttributeField>,
    val required: Boolean = false,
    val unsettled: List<AttributeField> = emptyList(),
    val answered: Int = 0,
)

/** Why a form that was asked to close is still there. */
public enum class LeaveState {
    /** What it holds is being saved; the form leaves by itself. */
    Waiting,

    /**
     * Not everything it holds is saved: it could not be, or the server has not answered yet, and then the form still
     * leaves by itself once it does. [ComposeIntent.Leave] leaves all the same, [ComposeIntent.DismissNotices] stays.
     */
    NotSaved,

    /** The listing is still being published. [ComposeIntent.Leave] leaves; the publication goes on. */
    Publishing,
}

/** Why a press on "publish" did nothing. */
public enum class ComposeBlock {
    /** Photos are still being stored. */
    PhotosPending,

    /** A photo could not be stored: the seller stores it again or takes it out. */
    PhotosFailed,

    /** The form of the category is not known, so what it owes cannot be told. */
    FieldsUnavailable,

    /** Something is owed; [ComposeState.issues] says what. */
    Incomplete,

    /** The listing was taken off the board or sold: it is put back from the seller's own listings, not published from here. */
    OffTheBoard,
}

/**
 * State of [ComposePresenter].
 *
 * @property address the listing being edited, as the address spells it; null for a new one.
 * @property signInRequired only a member writes listings: nobody is signed in, or a guest is.
 * @property loading the offer, or the listing to edit, is being read.
 * @property loadError why that failed.
 * @property offer what a seller is offered here; null until the deployment answered, and nothing optional is shown before.
 * @property draftId the listing on the server, once there is one.
 * @property status where it stands; null for one not created yet.
 * @property content what the form holds.
 * @property edition changes when [content] was written by something other than the seller's own typing (a listing
 *   opened, the assistant, another account): a text field then takes the form's text instead of keeping its own.
 * @property photos the photos, stored and on their way.
 * @property photosRefused how many of the last picked photos did not fit.
 * @property fields the form of the picked category.
 * @property attributes what the answers make of each field of it.
 * @property dropped how many answers the last change of category did not keep.
 * @property droppedInPlace no other category was picked: the opened listing's own one does not take them any more.
 * @property steps the steps, in order; it grows when the category's form arrives.
 * @property step the step on screen.
 * @property issues what the form still owes, in the form's order.
 * @property unsent what of the form a draft cannot hold as it is written (a number beyond what the server takes, a
 *   price that is no number): the rest is saved without it, and it is marked at once.
 * @property flagged the steps whose [issues] are shown: those the seller tried to leave.
 * @property refused what the server refused at the last publishing, until the part is changed.
 * @property block why the last press on "publish" did nothing.
 * @property save where saving the draft stands.
 * @property publishing a publication is on its way.
 * @property publishError why the last one failed.
 * @property leaving why the form is still there after it was asked to close; null when it was not.
 * @property behind another form of this app wrote the listing since this one read it. What the form holds is not saved
 *   and not published until the seller chose: [ComposeIntent.TakeNewer] or [ComposeIntent.KeepMine].
 * @property contactsAnswered the app's contact step is settled.
 * @property assist where the assistant stands.
 * @property assistPassed the seller went on after the assistant gave up: its failure is said on the step of the photos only.
 * @property assistedParts the parts that hold what the assistant wrote.
 * @property assistedAnswers the fields of the category that hold what the assistant wrote.
 * @property terms the vocabulary the seller is looking through for a field; null while none is open.
 * @property clearedAnswers the fields whose answer was taken away because the one it belongs to changed, until they
 *   are answered again.
 * @property onlyAnswers the fields that were answered for the seller, because their vocabulary leaves one answer.
 * @property unreadTerms the fields whose vocabulary could not be read the last time it was asked for.
 */
public data class ComposeState(
    val address: String? = null,
    val signInRequired: Boolean = false,
    val loading: Boolean = true,
    val loadError: ListingsError? = null,
    val offer: SellerOffer? = null,
    val draftId: Int? = null,
    val status: ListingStatus? = null,
    val content: DraftContent = DraftContent(),
    val edition: Int = 0,
    val photos: List<ComposePhoto> = emptyList(),
    val photosRefused: Int = 0,
    val fields: FieldsState = FieldsState.None,
    val attributes: Map<String, AttributeState> = emptyMap(),
    val dropped: Int = 0,
    val droppedInPlace: Boolean = false,
    val steps: List<ComposeStep> = listOf(ComposeStep.Describe, ComposeStep.Category, ComposeStep.Finish),
    val step: ComposeStep = ComposeStep.Describe,
    val issues: List<DraftIssue> = emptyList(),
    val unsent: List<DraftIssue> = emptyList(),
    val flagged: Set<ComposeStep> = emptySet(),
    val refused: List<DraftIssue> = emptyList(),
    val block: ComposeBlock? = null,
    val save: SaveState = SaveState.Idle,
    val publishing: Boolean = false,
    val publishError: ListingsError? = null,
    val leaving: LeaveState? = null,
    val behind: Boolean = false,
    val contactsAnswered: Boolean = false,
    val assist: AssistState = AssistState.Off,
    val assistPassed: Boolean = false,
    val assistedParts: Set<ComposeField> = emptySet(),
    val assistedAnswers: Set<String> = emptySet(),
    val terms: TermSearch? = null,
    val clearedAnswers: Set<String> = emptySet(),
    val onlyAnswers: Set<String> = emptySet(),
    val unreadTerms: Set<String> = emptySet(),
) {
    /** The form of the picked category, once read. */
    val schema: AttributeSchema? get() = (fields as? FieldsState.Ready)?.schema

    /** How many parts of the form hold what the assistant wrote. */
    val assisted: Int get() = assistedParts.size + assistedAnswers.size

    /** Whether the listing was sent for publishing before: its changes go live, or to review, when published again. */
    val live: Boolean get() = status == ListingStatus.Published || status == ListingStatus.Pending

    /**
     * Whether publishing is offered: the server refuses to publish a listing that was taken off the board or sold,
     * so there the form only saves.
     */
    val publishable: Boolean get() = status != ListingStatus.Paused && status != ListingStatus.Sold

    /** The fields [step] asks, captions included, those the answers hide left out. */
    public fun fieldsOf(step: ComposeStep): List<AttributeField> {
        val groups = schema?.groups.orEmpty()
        val fields = when (step) {
            is ComposeStep.Details -> groups.firstOrNull { it.name == step.group && it.mandatory }?.fields.orEmpty()
            ComposeStep.More -> groups.filter { !it.mandatory && it.asks(attributes) }.flatMap { it.fields }
            else -> emptyList()
        }
        return fields.filter { attributes[it.slug]?.visible != false }
    }

    /** The sections of [ComposeStep.More], in the form's order. */
    val sections: List<ComposeSection>
        get() {
            val wrong = (refused + unsent + issues).mapNotNullTo(HashSet()) { it.slug }
            return fieldsOf(ComposeStep.More).groupBy { it.group }.map { (name, fields) ->
                ComposeSection(
                    name, fields, fields.any { attributes[it.slug]?.required == true }, fields.filter { it.slug in wrong },
                    fields.count { content.answers[it.slug] != null },
                )
            }
        }

    /** Whether the step on screen can be passed over: nothing in it is owed, and nothing was written. */
    val skippable: Boolean get() = step == ComposeStep.More && sections.none { it.required || it.unsettled.isNotEmpty() || it.answered > 0 }

    /** The step on which [issue] is settled. */
    public fun stepOf(issue: DraftIssue): ComposeStep = when (issue.field) {
        ComposeField.Photos -> if (ComposeStep.Photos in steps) ComposeStep.Photos else ComposeStep.Finish
        ComposeField.Title, ComposeField.Description -> ComposeStep.Describe
        ComposeField.Category -> ComposeStep.Category
        ComposeField.Attribute -> steps.firstOrNull { step -> fieldsOf(step).any { it.slug == issue.slug } } ?: ComposeStep.Category
        ComposeField.Price, ComposeField.Place, ComposeField.Contacts -> ComposeStep.Finish
    }

    /** What to mark on [step]: what the server refused or cannot be sent, and what is owed once the seller tried to leave the step. */
    public fun shown(step: ComposeStep): List<DraftIssue> =
        (refused + unsent + if (step in flagged) issues else emptyList()).filter { stepOf(it) == step }.distinct()
}

/** Intents of [ComposePresenter]. */
public sealed interface ComposeIntent {
    /**
     * The seller wrote the title.
     *
     * @property text the title.
     */
    public data class SetTitle(val text: String) : ComposeIntent

    /**
     * The seller wrote the text.
     *
     * @property text the text.
     */
    public data class SetDescription(val text: String) : ComposeIntent

    /**
     * The seller picked a category.
     *
     * @property id the category, as a listing names it.
     * @property label what it is called.
     */
    public data class PickCategory(val id: String, val label: String? = null) : ComposeIntent

    /**
     * The seller answered a field of the category.
     *
     * @property slug the field.
     * @property value the answer; null takes it back.
     */
    public data class SetAnswer(val slug: String, val value: AttributeValue?) : ComposeIntent

    /**
     * The seller opens the vocabulary of a field to pick from it ([ComposeState.terms]).
     *
     * @property slug the field.
     */
    public data class OpenTerms(val slug: String) : ComposeIntent

    /**
     * The seller looks for a term.
     *
     * @property text what its name holds.
     */
    public data class FindTerms(val text: String) : ComposeIntent

    /** The seller came to the end of the terms, or asks again for those that could not be read. */
    public data object MoreTerms : ComposeIntent

    /** The vocabulary is closed. */
    public data object CloseTerms : ComposeIntent

    /**
     * The seller typed a price.
     *
     * @property text the price as typed.
     */
    public data class SetPrice(val text: String) : ComposeIntent

    /**
     * The seller names no price, or does after all.
     *
     * @property on no price.
     */
    public data class SetNoPrice(val on: Boolean) : ComposeIntent

    /**
     * The place was set by the app's place control.
     *
     * @property place the place; null for none.
     */
    public data class SetPlace(val place: ListingPlace?) : ComposeIntent

    /**
     * The app's contact step is settled, or no longer.
     *
     * @property answered settled.
     */
    public data class ContactsAnswered(val answered: Boolean) : ComposeIntent

    /**
     * Pictures were picked.
     *
     * @property pictures the picks, in order.
     */
    public data class AddPhotos(val pictures: List<ListingPicture>) : ComposeIntent

    /**
     * A photo was edited.
     *
     * @property id the photo.
     * @property picture the edited picture.
     */
    public data class ReplacePhoto(val id: Long, val picture: ListingPicture) : ComposeIntent

    /**
     * The small copy an edited photo is drawn by is ready.
     *
     * @property id the photo.
     * @property picture the picture it is a copy of; a photo that was edited again meanwhile does not take it.
     * @property preview the copy, as the app's image loader draws it.
     */
    public data class PreviewPhoto(val id: Long, val picture: ListingPicture, val preview: String) : ComposeIntent

    /**
     * Stores a failed photo again.
     *
     * @property id the photo.
     */
    public data class RetryPhoto(val id: Long) : ComposeIntent

    /**
     * Takes a photo out.
     *
     * @property id the photo.
     */
    public data class RemovePhoto(val id: Long) : ComposeIntent

    /**
     * Moves a photo.
     *
     * @property id the photo.
     * @property by how many places; -1 is one earlier.
     */
    public data class MovePhoto(val id: Long, val by: Int) : ComposeIntent

    /** To the next step, when this one owes nothing. */
    public data object Next : ComposeIntent

    /** To the step before; from the first one the form is left. */
    public data object Back : ComposeIntent

    /**
     * To a step of [ComposeState.steps]; a section without a step of its own is in [ComposeStep.More].
     *
     * @property step the step.
     */
    public data class GoTo(val step: ComposeStep) : ComposeIntent

    /** Publishes, when nothing is owed. */
    public data object Publish : ComposeIntent

    /** Reads again what failed: the offer, the listing, the category's form. */
    public data object Retry : ComposeIntent

    /** The seller fills the form in without the assistant. */
    public data object AssistOptOut : ComposeIntent

    /** The seller asks the assistant again. */
    public data object AssistAgain : ComposeIntent

    /** The seller has seen the notices: how many answers were dropped, how many photos did not fit, why publishing waits or failed. A form that could not be left stays. */
    public data object DismissNotices : ComposeIntent

    /** Saves what there is and leaves the form once it is saved; [ComposeState.leaving] says why it is still there. */
    public data object Close : ComposeIntent

    /** Leaves the form now, whatever is not saved: nothing is written after it. */
    public data object Leave : ComposeIntent

    /** Of a form that is [ComposeState.behind]: reads the listing as it is now, in place of what the form holds. */
    public data object TakeNewer : ComposeIntent

    /** Of a form that is [ComposeState.behind]: what it holds is the listing, and is saved over what the other form wrote. */
    public data object KeepMine : ComposeIntent
}

/** Effects of [ComposePresenter]. */
public sealed interface ComposeEffect {
    /**
     * The listing was published, as the form holds it.
     *
     * @property id the listing.
     * @property status where it stands: on the board, waiting for a verdict, or refused by a moderator already.
     */
    public data class Published(val id: Int, val status: ListingStatus) : ComposeEffect

    /** The form was left. */
    public data object Closed : ComposeEffect
}

/** Whether there is anything to answer in the section. */
private fun AttributeGroup.asks(states: Map<String, AttributeState>): Boolean = fields.any { it.kind != AttributeKind.Caption && states[it.slug]?.visible != false }

/**
 * The steps [offer] and the category's form make, in order. A section with a field that is always owed is a step; all others
 * are one step together, whatever the answers make of them: the steps never move under the seller.
 */
internal fun stepsOf(offer: SellerOffer, schema: AttributeSchema?, states: Map<String, AttributeState>): List<ComposeStep> = buildList {
    if (offer.photos) add(ComposeStep.Photos)
    add(ComposeStep.Describe)
    add(ComposeStep.Category)
    val groups = schema?.groups.orEmpty()
    groups.filter { it.mandatory && it.asks(states) }.forEach { add(ComposeStep.Details(it.name)) }
    if (groups.any { !it.mandatory && it.asks(states) }) add(ComposeStep.More)
    add(ComposeStep.Finish)
}
