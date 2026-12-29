package stapel.listings.seller.presentation

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import stapel.listings.error.ListingsError
import stapel.listings.model.listingId
import stapel.listings.seller.AssistRequest
import stapel.listings.seller.AssistUpdate
import stapel.listings.seller.ComposeField
import stapel.listings.seller.ComposePhoto
import stapel.listings.seller.DraftContent
import stapel.listings.seller.FieldRule
import stapel.listings.seller.ListingPhotos
import stapel.listings.seller.PhotoPhase
import stapel.listings.seller.PublishResult
import stapel.listings.seller.SellerDraft
import stapel.listings.seller.SellerListings
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.internal.known
import stapel.listings.seller.internal.member
import stapel.listings.seller.issuesOf
import stapel.listings.seller.settled
import stapel.listings.seller.stored
import stapel.listings.seller.unsentOf
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.wire.CallAccount

/**
 * Writing a listing, step by step: a new one, or the listing at [address] opened again.
 *
 * The form is usable at once and stays so: the category's fields, the photos' uploads, saving and the assistant all
 * arrive beside it. Where drafts are offered the form is saved once it rests, one save at a time, and a draft is
 * created by the first thing worth keeping. Publishing saves first. Everything is the account's that opened the
 * form: when another account signs in the form starts over, empty. A session that ends takes nothing away: the
 * form asks to sign in, saves nothing meanwhile, and goes on as it was when the same account is back.
 *
 * A form for a new listing is done with one listing when it is published or closed: it starts over, empty, so
 * that whoever comes back to it writes another listing and not over the last.
 *
 * @param address the id of the listing to edit, as the address spells it; null, or anything that is not an id,
 *   starts a new one.
 */
public class ComposePresenter(
    private val seller: SellerListings,
    context: PresenterContext,
    address: String? = null,
) : Presenter<ComposeState, ComposeIntent, ComposeEffect>(ComposeState(address = address), context) {
    private val editing: Int? = address?.let(::listingId)
    private val photos: ListingPhotos? = seller.photos(context.scope)
    private val saving = Mutex()

    /** Whose form this is: every request is sent as this account's or not at all. */
    private var maker: CallAccount? = null

    /** The account the form was written by, kept while its session is gone: what tells its return from another's arrival. */
    private var owner: String? = null
    private var token: String? = null

    /** What the server holds, and whether the answers were part of it. */
    private var saved: DraftContent? = null
    private var savedAnswers = false
    private var edits = 0
    private var saver: Job? = null
    private var epoch = 0

    /** The parts the seller wrote: an assistant leaves them alone. */
    private val written = HashSet<String>()

    /** The photos an assistant was asked about already, and the ones the listing came with: neither asks it by itself. */
    private val shown = HashSet<String>()
    private var suggested: Map<String, JsonObject> = emptyMap()

    /**
     * The answers as the opened listing holds them, and the category it holds them in: under that form a field
     * without a control sends its own back untouched. In another category they are nobody's.
     */
    private var stored: Map<String, JsonObject> = emptyMap()
    private var storedIn: String? = null

    init {
        launch {
            // A session that is not settled yet changes nothing: the form waits, and what is written stays.
            seller.sessions.filter { it.known }.map { it.member() }.distinctUntilChanged().collectLatest { member ->
                when {
                    member == null -> {
                        // The session ended: what is written stays, for the same seller to come back to.
                        if (owner == null) startOver()
                        maker = null
                        saver?.cancel()
                        // A publication on its way goes on to its answer, and nothing else is published until then.
                        reduce { copy(loading = false, signInRequired = true) }
                    }
                    member.key == owner -> {
                        maker = CallAccount(member.id)
                        val unread = state.value.let { it.offer == null || it.loadError != null || (editing != null && it.draftId == null) }
                        reduce { copy(signInRequired = false) }
                        if (unread) begin() else changed()
                    }
                    else -> {
                        startOver()
                        owner = member.key
                        maker = CallAccount(member.id)
                        begin()
                    }
                }
            }
        }
        photos?.let { set -> launch { set.items.collect { onPhotos(it) } } }
    }

    override suspend fun handle(intent: ComposeIntent) {
        when (intent) {
            is ComposeIntent.SetTitle -> write(TITLE, ComposeField.Title) { copy(title = intent.text) }
            is ComposeIntent.SetDescription -> write(DESCRIPTION, ComposeField.Description) { copy(description = intent.text) }
            is ComposeIntent.PickCategory -> {
                written += CATEGORY
                pick(intent.id, intent.label, assisted = false)
            }
            is ComposeIntent.SetAnswer -> {
                written += ANSWER + intent.slug
                reduce {
                    val answers = if (intent.value == null) content.answers - intent.slug else content.answers + (intent.slug to intent.value)
                    copy(content = content.copy(answers = answers), assistedAnswers = assistedAnswers - intent.slug, refused = refused.filterNot { it.slug == intent.slug })
                }
                changed()
            }
            is ComposeIntent.SetPrice -> write(null, ComposeField.Price) { copy(price = intent.text, noPrice = false) }
            is ComposeIntent.SetNoPrice -> write(null, ComposeField.Price) { copy(noPrice = intent.on, price = if (intent.on) "" else price) }
            is ComposeIntent.SetPlace -> write(null, ComposeField.Place) { copy(place = intent.place) }
            is ComposeIntent.ContactsAnswered -> {
                reduce { copy(contactsAnswered = intent.answered, refused = refused.filterNot { it.field == ComposeField.Contacts }) }
                derive()
            }
            is ComposeIntent.AddPhotos -> {
                val max = state.value.offer?.maxPhotos ?: 0
                val over = photos?.add(intent.pictures, max) ?: intent.pictures.size
                reduce { copy(photosRefused = over) }
            }
            is ComposeIntent.ReplacePhoto -> photos?.replace(intent.id, intent.picture)
            is ComposeIntent.RetryPhoto -> photos?.retry(intent.id)
            is ComposeIntent.RemovePhoto -> photos?.remove(intent.id)
            is ComposeIntent.MovePhoto -> photos?.move(intent.id, intent.by)
            ComposeIntent.Next -> next()
            ComposeIntent.Back -> back()
            is ComposeIntent.GoTo -> if (intent.step in state.value.steps) go(intent.step)
            ComposeIntent.Publish -> publish()
            ComposeIntent.Retry -> retry()
            ComposeIntent.AssistOptOut -> {
                launch(ASSIST) {}
                reduce { copy(assist = if (assist == AssistState.Off) assist else AssistState.OptedOut) }
            }
            ComposeIntent.AssistAgain -> {
                reduce { copy(assist = if (assist == AssistState.Off) assist else AssistState.Idle) }
                assist(asked = true)
            }
            ComposeIntent.DismissNotices -> reduce { copy(dropped = 0, photosRefused = 0, block = null, publishError = null) }
            ComposeIntent.Close -> close()
        }
    }

    private fun startOver() {
        epoch++
        saver?.cancel()
        for (key in listOf(LOAD, FIELDS, PUBLISH, ASSIST, STEP, CLOSE)) launch(key) {}
        photos?.clear()
        maker = null
        owner = null
        token = null
        saved = null
        savedAnswers = false
        written.clear()
        shown.clear()
        suggested = emptyMap()
        stored = emptyMap()
        storedIn = null
        reduce { ComposeState(address = address, edition = edition + 1) }
    }

    /** The form for a new listing begins another one, for the same seller. */
    private fun renew() {
        if (editing != null) return
        val who = maker
        val account = owner
        startOver()
        maker = who
        owner = account
        if (who != null) launch(LOAD) { begin() } else reduce { copy(loading = false, signInRequired = true) }
    }

    private suspend fun begin() {
        reduce { copy(loading = true, loadError = null) }
        val offer = when (val answer = seller.offer()) {
            is StapelResult.Ok -> answer.value
            is StapelResult.Err -> return reduce { copy(loading = false, loadError = answer.error) }
        }
        reduce { copy(offer = offer, assist = if (offer.assistance) AssistState.Idle else AssistState.Off) }
        if (editing != null) {
            when (val answer = asMaker { seller.open(editing) }) {
                is StapelResult.Err -> return reduce { copy(loading = false, loadError = answer.error) }
                is StapelResult.Ok -> {
                    val draft = answer.value
                    // What the listing already holds is the seller's: an assistant adds only to what is empty.
                    saved = draft.content
                    savedAnswers = true
                    stored = draft.stored
                    storedIn = draft.content.categoryId
                    // Opening a listing asks no assistant: only a photo the seller adds from here on does.
                    shown += draft.content.photos
                    reduce { copy(draftId = draft.id, status = draft.status, content = draft.content, edition = edition + 1) }
                    photos?.adopt(draft.content.photos)
                    draft.content.categoryId?.let { fields(it) }
                }
            }
        }
        reduce { copy(loading = false) }
        derive()
        reduce { copy(step = steps.first()) }
    }

    private fun retry() {
        val s = state.value
        when {
            s.loadError != null -> launch(LOAD) { begin() }
            s.fields is FieldsState.Failed -> s.content.categoryId?.let { fields(it) }
        }
    }

    /** A change of the seller's own to one of the plain parts. */
    private fun write(key: String?, part: ComposeField, change: DraftContent.() -> DraftContent) {
        key?.let { written += it }
        reduce { copy(content = content.change(), assistedParts = assistedParts - part, refused = refused.filterNot { it.field == part }) }
        changed()
    }

    private fun pick(id: String, label: String?, assisted: Boolean) {
        if (state.value.content.categoryId == id) return
        reduce {
            copy(
                content = content.copy(categoryId = id, categoryLabel = label),
                assistedParts = if (assisted) assistedParts + ComposeField.Category else assistedParts - ComposeField.Category,
                refused = refused.filterNot { it.field == ComposeField.Category || it.field == ComposeField.Attribute },
            )
        }
        fields(id)
        changed()
    }

    /** Reads the form of the category [id]; the answers it does not take are dropped and counted. */
    private fun fields(id: String) {
        reduce { copy(fields = FieldsState.Loading) }
        derive()
        launch(FIELDS) {
            val answer = asMaker { seller.schema(id) }
            if (state.value.content.categoryId != id) return@launch
            when (answer) {
                is StapelResult.Err -> reduce { copy(fields = FieldsState.Failed(answer.error)) }
                is StapelResult.Ok -> {
                    val schema = answer.value
                    if (schema == null) {
                        reduce { copy(fields = FieldsState.None) }
                    } else {
                        reduce {
                            val kept = schema.retain(content.answers, if (id == storedIn) stored else emptyMap())
                            copy(
                                fields = FieldsState.Ready(schema), content = content.copy(answers = kept.kept), dropped = kept.dropped,
                                edition = if (kept.dropped == 0) edition else edition + 1, assistedAnswers = assistedAnswers intersect kept.kept.keys,
                            )
                        }
                        answerSuggested(schema)
                    }
                }
            }
            changed()
        }
    }

    private fun onPhotos(list: List<ComposePhoto>) {
        val before = state.value.content.photos
        reduce { copy(photos = list, content = content.copy(photos = list.stored), refused = if (list.stored == before) refused else refused.filterNot { it.field == ComposeField.Photos }) }
        if (list.stored != before) changed() else derive()
        if (list.settled) assist()
    }

    /** Works out again what the form owes and which steps it has. */
    private fun derive() = reduce {
        val offer = offer ?: return@reduce this
        val states = schema?.states(content.answers).orEmpty()
        val steps = stepsOf(offer, schema, states)
        val step = when {
            step in steps -> step
            step is ComposeStep.Details || step == ComposeStep.More -> ComposeStep.Category
            else -> steps.first()
        }
        // A photo on its way counts as there; publishing waits for it by itself. One that failed does not.
        val present = if (photos.isEmpty()) content.photos.size else photos.count { it.phase !is PhotoPhase.Failed }
        copy(attributes = states, steps = steps, step = step, issues = issuesOf(content, offer, seller.config, schema, contactsAnswered, present), unsent = unsentOf(content, schema))
    }

    /** The form changed: it is worked out again, and saved once it rests. */
    private fun changed() {
        derive()
        if (state.value.offer?.drafts != true) return
        edits++
        if (saver?.isActive == true) return
        saver = launch {
            while (true) {
                val seen = edits
                delay(seller.config.autosave)
                if (edits != seen) continue
                persist()
                if (edits == seen) break
            }
        }
    }

    /**
     * Brings the server up to the form: creates the draft, or writes it. One save at a time, in the order they
     * were asked for, and each runs to its answer even when whoever asked for it has gone: a save given up halfway
     * could reach the server after a newer one. Nothing is created for an empty form unless [force] says a listing
     * is needed now.
     */
    private suspend fun persist(force: Boolean = false): ListingsError? {
        val done = CompletableDeferred<Written>()
        launch { done.complete(saving.withLock { write(force) }) }
        return done.await().error
    }

    /** [persist] for a caller that holds [saving]. */
    private suspend fun write(force: Boolean): Written {
        val s = state.value
        if (s.offer == null || s.loading || s.signInRequired || (!force && !s.offer.drafts)) return NOTHING
        val content = s.content
        val schema = s.schema
        val id = s.draftId
        if (id != null && content == saved && savedAnswers == (schema != null)) return NOTHING
        if (id == null && !force && content == DraftContent()) return NOTHING
        reduce { copy(save = SaveState.Saving) }
        if (id == null && token == null) token = seller.newToken()
        val run = epoch
        val answer = asMaker { if (id == null) seller.create(content, schema, token) else seller.save(id, content, schema, token) }
        // The form was started over meanwhile: the answer belongs to nobody here.
        if (run != epoch) return NOTHING
        return when (answer) {
            is StapelResult.Ok -> {
                saved = content
                savedAnswers = schema != null
                reduce { copy(draftId = answer.value.id, status = answer.value.status, save = SaveState.Saved) }
                // The save publishing makes is not the seller adding a photo.
                if (!force) assist()
                Written(draft = answer.value)
            }
            is StapelResult.Err -> Written(error = answer.error).also { reduce { copy(save = SaveState.Failed(answer.error)) } }
        }
    }

    private fun next() {
        val s = state.value
        if (s.issues.any { s.stepOf(it) == s.step }) return reduce { copy(flagged = flagged + step) }
        s.steps.getOrNull(s.steps.indexOf(s.step) + 1)?.let(::go)
    }

    private fun back() {
        val s = state.value
        val before = s.steps.getOrNull(s.steps.indexOf(s.step) - 1)
        if (before != null) go(before) else close()
    }

    private fun close() {
        launch(CLOSE) {
            // The form is left once the save answered, or after a wait: the save itself goes on to its answer.
            withTimeoutOrNull(CLOSE_WAIT) { persist() }
            emit(ComposeEffect.Closed)
            renew()
        }
    }

    private fun go(step: ComposeStep) {
        reduce { copy(step = step) }
        launch(STEP) { persist() }
    }

    private fun publish() {
        val s = state.value
        if (s.offer == null || s.publishing || s.signInRequired) return
        val block = when {
            !s.publishable -> ComposeBlock.OffTheBoard
            !s.photos.settled -> ComposeBlock.PhotosPending
            s.photos.any { it.phase is PhotoPhase.Failed } -> ComposeBlock.PhotosFailed
            s.content.categoryId != null && (s.fields == FieldsState.Loading || s.fields is FieldsState.Failed) -> ComposeBlock.FieldsUnavailable
            s.issues.isNotEmpty() -> ComposeBlock.Incomplete
            else -> null
        }
        if (block != null) {
            return reduce { copy(block = block, flagged = steps.toSet(), step = if (block == ComposeBlock.Incomplete) stepOf(issues.first()) else step) }
        }
        reduce { copy(publishing = true, publishError = null, refused = emptyList(), block = null) }
        launch(PUBLISH) {
            // No save of this form runs between the look at the listing and its publication.
            val result = saving.withLock { submit() }
            when (result) {
                is PublishResult.Done -> {
                    reduce { copy(publishing = false, status = result.status) }
                    emit(ComposeEffect.Published(result.id, result.status))
                    renew()
                }
                is PublishResult.Refused -> {
                    reduce {
                        val shownOn = result.issues.firstOrNull()?.let { stepOf(it) }
                        // A server that refuses a listing without a place owes one from here on, whatever the app said.
                        val owesPlace = result.issues.any { it.field == ComposeField.Place && it.problem == AttributeProblem.Missing }
                        copy(
                            publishing = false, refused = result.issues, publishError = result.error.takeIf { result.issues.isEmpty() }, step = shownOn ?: step,
                            offer = if (owesPlace) offer?.copy(place = FieldRule.Required) else offer,
                        )
                    }
                    derive()
                }
                is PublishResult.Failed -> reduce { copy(publishing = false, publishError = result.error) }
                null -> reduce { copy(publishing = false) }
            }
        }
    }

    /**
     * Saves and publishes. A publication asked for earlier that got no answer is settled first, before this
     * form writes anything: one that happened is the publication, unless the form changed since.
     */
    private suspend fun submit(): PublishResult? {
        val s = state.value
        val open = s.draftId
        if (open != null) {
            when (val earlier = asMaker { seller.settle(open) }) {
                is PublishResult.Done -> if (s.content == saved && savedAnswers == (s.schema != null)) return earlier
                is PublishResult.Failed -> return earlier
                else -> Unit
            }
        }
        val written = write(force = true)
        val id = state.value.draftId
        if (written.error != null) return PublishResult.Failed(written.error)
        if (id == null) return null
        return asMaker { seller.publish(id, written.draft) }
    }

    /**
     * Asks the assistant about the photos, when the seller has added one it was not asked about yet, or [asked]
     * for it. Opening a listing, taking a photo out, moving one, writing, saving and publishing never ask it; a
     * failure is not retried here.
     */
    private fun assist(asked: Boolean = false) {
        val s = state.value
        val assistant = seller.assistant ?: return
        if (s.assist == AssistState.Off || s.assist == AssistState.OptedOut || s.assist == AssistState.Working) return
        if (s.publishing || s.signInRequired) return
        val id = s.draftId ?: return
        if (s.content.photos.isEmpty() || !s.photos.settled) return
        if (!asked && s.content.photos.all { it in shown }) return
        shown += s.content.photos
        val request = AssistRequest(
            draftId = id,
            photos = s.content.photos,
            title = s.content.title.takeIf { TITLE in written }.orEmpty(),
            description = s.content.description.takeIf { DESCRIPTION in written }.orEmpty(),
            categoryId = s.content.categoryId.takeIf { CATEGORY in written },
            sellerFilled = written.filter { it.startsWith(ANSWER) }.mapTo(HashSet()) { it.removePrefix(ANSWER) },
        )
        reduce { copy(assist = AssistState.Working) }
        launch(ASSIST) {
            var failure: StapelError? = null
            assistant.assist(request).collect { update ->
                when (update) {
                    is AssistUpdate.Suggestion -> suggest(update)
                    is AssistUpdate.Failed -> failure = update.error
                }
            }
            reduce { copy(assist = failure?.let { AssistState.Failed(ListingsError.of(it)) } ?: AssistState.Done) }
        }
    }

    /** Adds what the assistant says: only where the seller wrote nothing, or where its own earlier word stands. */
    private fun suggest(update: AssistUpdate.Suggestion) {
        fun free(key: String, part: ComposeField, blank: Boolean): Boolean = key !in written && (blank || part in state.value.assistedParts)
        update.title?.trim()?.takeIf { it.isNotEmpty() }?.let { title ->
            if (free(TITLE, ComposeField.Title, state.value.content.title.isBlank())) reduce { copy(content = content.copy(title = title), edition = edition + 1, assistedParts = assistedParts + ComposeField.Title) }
        }
        update.description?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
            if (free(DESCRIPTION, ComposeField.Description, state.value.content.description.isBlank())) {
                reduce { copy(content = content.copy(description = text), edition = edition + 1, assistedParts = assistedParts + ComposeField.Description) }
            }
        }
        suggested = update.answers
        val category = update.categoryId?.takeIf { it.isNotBlank() }
        if (category != null && category != state.value.content.categoryId && free(CATEGORY, ComposeField.Category, state.value.content.categoryId == null)) {
            pick(category, update.categoryLabel, assisted = true)
        } else {
            state.value.schema?.let(::answerSuggested)
            changed()
        }
    }

    /** Takes the assistant's answers the form of the category accepts, in the form's order, so that a field is asked before the ones that depend on it. */
    private fun answerSuggested(schema: AttributeSchema) {
        if (suggested.isEmpty()) return
        val offered = AttributeSchema.answers(suggested)
        reduce {
            var answers = content.answers
            val taken = HashSet<String>()
            for (field in schema.fields) {
                val value = offered[field.slug] ?: continue
                // A field without a control here is the listing's alone: nobody writes into it, an assistant included.
                if (field.kind is AttributeKind.Unsupported) continue
                val held = answers[field.slug]
                if (ANSWER + field.slug in written || (held != null && !held.blank && field.slug !in assistedAnswers)) continue
                val candidate = answers + (field.slug to value)
                if (schema.states(candidate)[field.slug]?.visible != true || schema.check(candidate).any { it.slug == field.slug }) continue
                if (schema.retain(mapOf(field.slug to value)).kept.isEmpty()) continue
                answers = candidate
                taken += field.slug
            }
            copy(content = content.copy(answers = answers), edition = if (taken.isEmpty()) edition else edition + 1, assistedAnswers = assistedAnswers + taken)
        }
    }

    private suspend fun <T> asMaker(block: suspend () -> T): T = withContext(maker ?: EmptyCoroutineContext) { block() }

    /** What a save came to: the listing as the server answered it, or why it was not saved; neither when nothing was written. */
    private class Written(val error: ListingsError? = null, val draft: SellerDraft? = null)

    private companion object {
        val NOTHING = Written()
        val CLOSE_WAIT = 5.seconds
        const val FIELDS = "fields"
        const val PUBLISH = "publish"
        const val ASSIST = "assist"
        const val LOAD = "load"
        const val STEP = "step"
        const val CLOSE = "close"
        const val TITLE = "title"
        const val DESCRIPTION = "description"
        const val CATEGORY = "category"
        const val ANSWER = "answer:"
    }
}
