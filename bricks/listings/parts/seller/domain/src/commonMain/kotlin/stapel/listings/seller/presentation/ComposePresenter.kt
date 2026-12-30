package stapel.listings.seller.presentation

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.listings.error.ListingsError
import stapel.listings.model.listingId
import stapel.listings.seller.AssistRequest
import stapel.listings.seller.AssistUpdate
import stapel.listings.seller.ComposeField
import stapel.listings.seller.ComposePhoto
import stapel.listings.seller.DraftContent
import stapel.listings.seller.FieldRule
import stapel.listings.seller.ListingCopy
import stapel.listings.seller.ListingPhotos
import stapel.listings.seller.PhotoPhase
import stapel.listings.seller.PublishResult
import stapel.listings.seller.SellerDraft
import stapel.listings.seller.SellerListings
import stapel.listings.seller.ListingTermsSource
import stapel.listings.seller.TermsQuery
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.ChainStep
import stapel.listings.seller.attributes.TermChain
import stapel.listings.seller.attributes.bare
import stapel.listings.seller.attributes.sendable
import stapel.listings.seller.attributes.readings
import stapel.listings.seller.attributes.term
import stapel.listings.seller.attributes.toWire
import stapel.listings.seller.internal.known
import stapel.listings.seller.internal.member
import stapel.listings.seller.issuesOf
import stapel.listings.seller.settled
import stapel.listings.seller.stored
import stapel.listings.seller.unanswered
import stapel.listings.seller.unsentOf
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.wire.CallAccount

/**
 * Writing a listing, step by step: a new one, or the listing at [address] opened again.
 *
 * Leaving never loses in silence. [ComposeIntent.Close] saves first and leaves only when the server holds everything
 * the form holds; until then, and when it cannot be saved, the form stays and says so ([ComposeState.leaving]), and
 * the seller may leave all the same ([ComposeIntent.Leave]), and then nothing more is written. A save or a publication under way runs in the app's scope:
 * it goes on to its answer whatever becomes of the form, and a form that is taken off the screen is saved once more.
 *
 * A listing may be open in two forms. The one that is behind the other neither saves nor publishes; it says so and
 * asks which text is to stay ([ComposeState.behind]).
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
    private val context: PresenterContext,
    address: String? = null,
) : Presenter<ComposeState, ComposeIntent, ComposeEffect>(ComposeState(address = address), context) {
    private val editing: Int? = address?.let(::listingId)
    private val photos: ListingPhotos? = seller.photos(context.scope)

    /** Held by each save and publication of this form; a form that starts over takes a new one. */
    private var saving = Mutex()
    private var publication: Job? = null
    private var closing: Job? = null

    /** The seller left, and has not touched the form since: nothing is written, and nobody is there to be told anything. */
    private var left = false

    /** What this form knows of the listing it holds. */
    private var known = ListingCopy()

    /** Whose form this is: every request is sent as this account's or not at all. */
    private var maker: CallAccount? = null

    /** The account the form was written by, kept while its session is gone: what tells its return from another's arrival. */
    private var owner: String? = null
    private var token: String? = null

    /**
     * What the server is known to hold of the form; null before the first save, and after one whose answer was lost.
     * [savedAnswers] are the category's answers as they were sent, which waits for the category's form.
     */
    private var saved: DraftContent? = null
    private var savedAnswers: Map<String, JsonObject>? = null

    /**
     * The answers the listing holds and the category they were given in; null when nothing says. Without the category's
     * form a save does not write them, so one whose answer was lost changes nothing here.
     */
    private var heldAnswers: Map<String, AttributeValue>? = emptyMap()
    private var heldIn: String? = null

    /** The seller kept this form over a newer version: the next save writes its answers even while the category's form is not known. */
    private var replacing = false

    /** An opened listing whose category's form was not read yet: what that form makes of its answers is not an edit. */
    private var opening = false

    /** That form takes the opened listing's answers differently than they are stored: publishing writes them first. */
    private var reread = false
    private var edits = 0
    private var saver: Job? = null
    private var epoch = 0

    /** The parts the seller wrote: an assistant leaves them alone. */
    private val written = HashSet<String>()

    /** The photos an assistant was asked about already, and the ones the listing came with: neither asks it by itself. */
    private val shown = HashSet<String>()
    private var suggested: Map<String, JsonObject> = emptyMap()

    /** What another make took away from the models, for the make to come back. */
    private var chain = TermChain()

    /** What the terms on screen were asked under. */
    private var openUnder: String? = null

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
                        // A publication under way goes on to its answer, and nothing else is published until then.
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
        // Taken off the screen by anything but its own button, the form still saves what it holds.
        context.scope.coroutineContext[Job]?.invokeOnCompletion { detached { saving.withLock { write(force = false) } } }
    }

    override suspend fun handle(intent: ComposeIntent) {
        // The copy of an edited photo is made after the form was left; anything else is the seller's.
        if (intent !is ComposeIntent.PreviewPhoto) left = false
        when (intent) {
            is ComposeIntent.SetTitle -> write(TITLE, ComposeField.Title) { copy(title = intent.text) }
            is ComposeIntent.SetDescription -> write(DESCRIPTION, ComposeField.Description) { copy(description = intent.text) }
            is ComposeIntent.PickCategory -> {
                written += CATEGORY
                pick(intent.id, intent.label, assisted = false)
            }
            is ComposeIntent.SetAnswer -> {
                written += ANSWER + intent.slug
                answer(intent.slug, intent.value)
                changed()
            }
            is ComposeIntent.OpenTerms -> openTerms(intent.slug)
            is ComposeIntent.FindTerms -> if (state.value.terms.let { it != null && it.text != intent.text }) {
                // What was found for another text is no answer to this one, and nothing of it can be picked.
                reduce { copy(terms = terms?.let { TermSearch(it.slug, intent.text) }) }
                findTerms(TYPING)
            }
            ComposeIntent.MoreTerms -> state.value.terms?.let { if (!it.loading && (it.more || it.error != null)) findTerms() }
            ComposeIntent.CloseTerms -> closeTerms()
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
            is ComposeIntent.PreviewPhoto -> photos?.preview(intent.id, intent.picture, intent.preview)
            is ComposeIntent.RetryPhoto -> photos?.retry(intent.id)
            is ComposeIntent.RemovePhoto -> photos?.remove(intent.id)
            is ComposeIntent.MovePhoto -> photos?.move(intent.id, intent.by)
            ComposeIntent.Next -> next()
            ComposeIntent.Back -> back()
            is ComposeIntent.GoTo -> {
                val s = state.value
                val step = intent.step
                if (step in s.steps) go(step) else if (step is ComposeStep.Details && s.sections.any { it.name == step.group }) go(ComposeStep.More)
            }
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
            ComposeIntent.DismissNotices -> {
                if (state.value.leaving != LeaveState.Waiting) stay()
                reduce { copy(dropped = 0, photosRefused = 0, block = null, publishError = null) }
            }
            ComposeIntent.Close -> close()
            ComposeIntent.Leave -> {
                left = true
                saver?.cancel()
                stay()
                emit(ComposeEffect.Closed)
                // A publication under way needs the form until its answer; a refused one is found here again.
                if (!state.value.publishing) renew()
            }
            ComposeIntent.TakeNewer -> takeNewer()
            ComposeIntent.KeepMine -> keepMine()
        }
    }

    private fun startOver() {
        epoch++
        saver?.cancel()
        for (key in listOf(LOAD, FIELDS, ASSIST, STEP, CLOSE, TERMS, NAMES)) launch(key) {}
        chain.clear()
        // What the old form asked for goes on; its answers are nobody's here.
        saving = Mutex()
        publication = null
        left = false
        known = ListingCopy()
        photos?.clear()
        maker = null
        owner = null
        token = null
        saved = null
        savedAnswers = null
        heldAnswers = emptyMap()
        heldIn = null
        replacing = false
        opening = false
        reread = false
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
            when (val answer = asMaker { seller.open(editing, known) }) {
                is StapelResult.Err -> return reduce { copy(loading = false, loadError = answer.error) }
                is StapelResult.Ok -> adopt(answer.value)
            }
        }
        reduce { copy(loading = false) }
        derive()
        reduce { copy(step = steps.first()) }
    }

    /** The form holds [draft] as the server gave it. */
    private fun adopt(draft: SellerDraft) {
        // What the listing already holds is the seller's: an assistant adds only to what is empty.
        saved = draft.content
        savedAnswers = draft.stored
        heldAnswers = draft.content.answers
        heldIn = draft.content.categoryId
        replacing = false
        opening = draft.content.categoryId != null
        reread = false
        stored = draft.stored
        storedIn = draft.content.categoryId
        suggested = emptyMap()
        launch(TERMS) {}
        chain.clear()
        // Opening a listing asks no assistant: only a photo the seller adds from here on does.
        shown += draft.content.photos
        reduce {
            copy(
                draftId = draft.id, status = draft.status, content = draft.content, edition = edition + 1, fields = FieldsState.None,
                assistedParts = emptySet(), assistedAnswers = emptySet(), dropped = 0, refused = emptyList(),
                terms = null, clearedAnswers = emptySet(), onlyAnswers = emptySet(), unreadTerms = emptySet(),
            )
        }
        photos?.adopt(draft.content.photos)
        draft.content.categoryId?.let { fields(it) }
    }

    /** The listing as another form left it takes the place of what this one holds. */
    private fun takeNewer() {
        val id = state.value.draftId ?: return
        if (!state.value.behind || state.value.signInRequired) return
        reduce { copy(loading = true) }
        launch(LOAD) {
            when (val answer = asMaker { seller.open(id, known) }) {
                // Still behind, with everything the form holds.
                is StapelResult.Err -> reduce { copy(loading = false, save = SaveState.Failed(answer.error)) }
                is StapelResult.Ok -> {
                    adopt(answer.value)
                    reduce { copy(loading = false, behind = false, leaving = null, save = SaveState.Saved) }
                    derive()
                }
            }
        }
    }

    /** What this form holds is written over what another one wrote: the seller said so. */
    private fun keepMine() {
        val id = state.value.draftId ?: return
        if (!state.value.behind) return
        known.revision = seller.revision(id)
        saved = null
        savedAnswers = null
        // Every field, the answers too: those of the other version go, whether the category's form is known here or not.
        replacing = true
        heldAnswers = null
        heldIn = seller.told(id)?.categoryId
        reduce { copy(behind = false) }
        changed()
    }

    /** Another answer of the seller's to the field [slug]; the fields below it in its vocabulary follow. */
    private fun answer(slug: String, value: AttributeValue?) {
        val before = state.value.content.answers
        val after = if (value == null) before - slug else before + (slug to value)
        val step = state.value.schema?.let { chain.follow(it, before, after, setOf(slug)) } ?: ChainStep(after)
        val touched = step.cleared + step.returned + slug
        reduce {
            copy(
                content = content.copy(answers = step.answers), assistedAnswers = assistedAnswers - touched, refused = refused.filterNot { it.slug in touched },
                clearedAnswers = clearedAnswers - touched + step.cleared, onlyAnswers = onlyAnswers - touched,
            )
        }
        reopenTerms()
        for (changed in step.returned + slug) if (before[changed].term() != step.answers[changed].term()) lookBelow(changed)
    }

    /**
     * Asks the vocabulary about the fields below [slug], which has another answer: where it leaves one term there is
     * nothing to ask, and an answer given before that of [slug] has to belong under it.
     */
    private fun lookBelow(slug: String) {
        val source = seller.terms ?: return
        for (field in state.value.schema?.fields.orEmpty()) {
            val kind = field.kind as? AttributeKind.Terms ?: continue
            if (kind.parent != slug) continue
            val above = state.value.content.answers[slug].term()
            val held = state.value.content.answers[field.slug]?.takeUnless { it.blank }
            launch(BELOW + field.slug) {
                if (above == null) return@launch
                val strange = if (held != null) strange(source, kind, held, above) else false
                val only = if (held == null && kind.single) onlyTerm(source, kind, above) else null
                val s = state.value
                if (s.schema?.field(field.slug)?.kind != kind || s.content.answers[slug].term() != above) return@launch
                val now = s.content.answers[field.slug]?.takeUnless { it.blank }
                if (strange && now != null && now.readings() == held.readings()) {
                    answer(field.slug, null)
                    chain.remember(field.slug, now)
                    reduce { copy(clearedAnswers = clearedAnswers + field.slug) }
                    changed()
                } else if (only != null && now == null && s.attributes[field.slug]?.visible != false) {
                    answer(field.slug, only)
                    reduce { copy(onlyAnswers = onlyAnswers + field.slug) }
                    changed()
                }
            }
        }
    }

    /** The answer the vocabulary leaves under [above] when it is the only one. */
    private suspend fun onlyTerm(source: ListingTermsSource, kind: AttributeKind.Terms, above: String): AttributeValue? {
        val page = (source.terms(TermsQuery(kind.vocabulary, kind.level, parent = above, limit = 2)) as? StapelResult.Ok)?.value ?: return null
        return if (page.terms.size == 1 && (page.total ?: 1) <= 1) kind.answer(page.terms) else null
    }

    /** Whether the vocabulary says that a term of [held] is not under [above]; what it does not say for certain is left to the server. */
    private suspend fun strange(source: ListingTermsSource, kind: AttributeKind.Terms, held: AttributeValue, above: String): Boolean = held.readings().any { code ->
        val name = (held as? AttributeValue.Terms)?.labels?.get(code) ?: code
        val page = (source.terms(TermsQuery(kind.vocabulary, kind.level, name, above, limit = LOOKED)) as? StapelResult.Ok)?.value ?: return false
        page.terms.none { it.code == code } && page.total.let { if (it == null) page.terms.size < LOOKED else it <= page.terms.size }
    }

    private fun termsOf(slug: String): AttributeKind.Terms? = state.value.schema?.field(slug)?.kind as? AttributeKind.Terms

    private fun openTerms(slug: String, text: String = "") {
        if (termsOf(slug) == null) return
        openUnder = above(slug)
        reduce { copy(terms = TermSearch(slug, text)) }
        findTerms()
    }

    /** The terms on screen are those of what stands above their field: with another answer there they are read anew. */
    private fun reopenTerms() {
        state.value.terms?.let { if (above(it.slug) != openUnder) openTerms(it.slug, it.text) }
    }

    /** The term the answers of the field [slug] stand under, if any. */
    private fun above(slug: String): String? = termsOf(slug)?.parent?.let { state.value.content.answers[it].term() }

    private fun closeTerms() {
        launch(TERMS) {}
        reduce { copy(terms = null) }
    }

    /** Reads the terms of the open field: the first ones for its text, or those after the ones that are there. */
    private fun findTerms(pause: Duration = Duration.ZERO) {
        val source = seller.terms ?: return
        val asked = state.value.terms ?: return
        val kind = termsOf(asked.slug) ?: return closeTerms()
        reduce { copy(terms = asked.copy(loading = true, error = null)) }
        launch(TERMS) {
            delay(pause)
            val query = TermsQuery(kind.vocabulary, kind.level, asked.text.trim(), above(asked.slug), asked.terms.size)
            when (val answer = source.terms(query)) {
                is StapelResult.Err -> reduce { copy(terms = asked.copy(loading = false, error = ListingsError.of(answer.error)), unreadTerms = unreadTerms + asked.slug) }
                is StapelResult.Ok -> {
                    val page = answer.value
                    val known = asked.terms.mapTo(HashSet()) { it.code }
                    val fresh = page.terms.filter { known.add(it.code) }
                    val all = asked.terms + fresh
                    // The popular ones lead: a later page goes on with them only while there was nothing else before it.
                    val popular = if (asked.popular == asked.terms.size) asked.popular + page.terms.take(page.popular).count { it in fresh } else asked.popular
                    val more = fresh.isNotEmpty() && (page.total?.let { all.size < it } ?: (page.terms.size >= query.limit))
                    reduce { copy(terms = asked.copy(terms = all, popular = popular, loading = false, more = more, error = null), unreadTerms = unreadTerms - asked.slug) }
                }
            }
        }
    }

    /** Asks what the picked terms are called where nothing says yet; a term nobody knows stays its code. */
    private fun nameTerms() {
        val source = seller.terms ?: return
        val schema = state.value.schema ?: return
        val unnamed = schema.fields.mapNotNull { field ->
            val kind = field.kind as? AttributeKind.Terms ?: return@mapNotNull null
            val value = state.value.content.answers[field.slug] as? AttributeValue.Terms ?: return@mapNotNull null
            value.codes.filter { it !in value.labels }.ifEmpty { null }?.let { Triple(field.slug, kind, it) }
        }
        if (unnamed.isEmpty()) return
        launch(NAMES) {
            for ((slug, kind, codes) in unnamed) {
                val labels = (source.labels(kind.vocabulary, kind.level, codes) as? StapelResult.Ok)?.value ?: continue
                reduce {
                    val held = content.answers[slug] as? AttributeValue.Terms ?: return@reduce this
                    copy(content = content.copy(answers = content.answers + (slug to held.copy(labels = labels.filterKeys { it in held.codes } + held.labels))))
                }
            }
        }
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
        opening = false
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
        launch(TERMS) {}
        chain.clear()
        reduce { copy(fields = FieldsState.Loading, terms = null, clearedAnswers = emptySet(), onlyAnswers = emptySet(), unreadTerms = emptySet()) }
        derive()
        launch(FIELDS) {
            val answer = asMaker { seller.schema(id) }
            if (state.value.content.categoryId != id) return@launch
            when (answer) {
                is StapelResult.Err -> reduce { copy(fields = FieldsState.Failed(answer.error)) }
                is StapelResult.Ok -> {
                    val schema = answer.value
                    if (schema == null) {
                        // A category without a form takes no answers; the listing's own stay with the category they were given in.
                        reduce {
                            val kept = if (id == storedIn) content.answers else emptyMap()
                            copy(fields = FieldsState.None, content = content.copy(answers = kept), dropped = content.answers.size - kept.size, droppedInPlace = false)
                        }
                    } else {
                        reduce {
                            val kept = schema.retain(content.answers, if (id == storedIn) stored else emptyMap())
                            copy(
                                fields = FieldsState.Ready(schema), content = content.copy(answers = kept.kept), dropped = kept.dropped, droppedInPlace = opening,
                                edition = if (kept.dropped == 0) edition else edition + 1, assistedAnswers = assistedAnswers intersect kept.kept.keys,
                            )
                        }
                        if (opening) {
                            opening = false
                            savedAnswers = schema.toWire(state.value.content.answers).also { reread = it != stored }
                        }
                        answerSuggested(schema)
                        nameTerms()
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
        if (left) return
        if (closing?.isActive != true) reduce { copy(leaving = null) }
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

    /** Runs [block] on this form's thread in the app's scope: it outlives the form. */
    private fun detached(block: suspend CoroutineScope.() -> Unit): Job = seller.scope.launch(context.scope.coroutineContext.minusKey(Job), block = block)

    /**
     * Brings the server up to the form: creates the draft, or writes it. One save at a time, in the order they
     * were asked for, and each runs to its answer even when whoever asked for it has gone: a save given up halfway
     * could reach the server after a newer one. Nothing is created for an empty form.
     */
    private suspend fun persist(): Written {
        val run = epoch
        val lock = saving
        var written = SKIPPED
        detached { lock.withLock { if (run == epoch) written = write(force = false) } }.join()
        return written
    }

    /** Whether the server lacks something of the form that a save would bring it. */
    private fun dirty(s: ComposeState): Boolean {
        val held = saved ?: return s.draftId != null || s.content != DraftContent()
        if (s.content.copy(answers = emptyMap()) != held.copy(answers = emptyMap())) return true
        return s.schema?.let { it.toWire(s.content.answers) != savedAnswers } ?: false
    }

    /** Whether the server holds everything the form does, so that leaving loses nothing. */
    private fun kept(s: ComposeState): Boolean = !dirty(s) && s.unsent.isEmpty() && s.photos.all { it.phase == PhotoPhase.Stored } &&
        (s.schema != null || s.content.answers.isEmpty() || s.content.answers.bare() == heldAnswers?.bare())

    /** [persist] for a caller that holds [saving]; [force] says that a listing is needed now, drafts or not. */
    private suspend fun write(force: Boolean): Written {
        val s = state.value
        val who = maker
        if (s.signInRequired || who == null) return SKIPPED
        // The seller left what was not saved; what they asked to publish still goes.
        if (left && !force) return SKIPPED
        if (s.behind) return BEHIND
        if (s.offer == null || s.loading || s.loadError != null || (!force && !s.offer.drafts)) return NOTHING
        val id = s.draftId
        if (!dirty(s) && !(force && (id == null || reread))) return NOTHING
        val content = s.content
        val schema = s.schema
        reduce { copy(save = SaveState.Saving) }
        if (id == null && token == null) token = seller.newToken()
        val run = epoch
        // Answers given in another category are not this one's: until its form is known the listing holds none.
        val answers = when {
            schema != null -> null
            replacing -> asStored(content)
            heldAnswers?.isEmpty() != true && heldIn != content.categoryId -> emptyMap()
            else -> null
        }
        val mine = known
        val answer: StapelResult<SellerDraft, ListingsError>? = asked(who, { StapelResult.Err(it) }) {
            if (id == null) seller.create(content, schema, token, mine, answers) else seller.save(id, content, schema, token, mine, answers)
        }
        // The form was started over meanwhile: the answer is not about what it holds now.
        if (run != epoch) return SKIPPED
        return when (answer) {
            null -> {
                reduce { copy(draftId = draftId ?: seller.madeWith(token)) }
                fellBehind()
                BEHIND
            }
            is StapelResult.Ok -> {
                saved = content
                if (schema != null) {
                    reread = false
                    heldAnswers = content.answers
                } else if (id == null || answers != null) {
                    heldAnswers = AttributeSchema.answers(answers.orEmpty())
                }
                if (schema != null || answers != null) replacing = false
                if (schema != null || answers != null || heldAnswers?.isEmpty() == true) heldIn = content.categoryId
                savedAnswers = schema?.toWire(content.answers) ?: if (id == null) emptyMap() else answers ?: savedAnswers
                reduce { copy(draftId = answer.value.id, status = answer.value.status, save = SaveState.Saved) }
                assist()
                Written(draft = answer.value)
            }
            is StapelResult.Err -> {
                // The server may have it or not: until a save is answered nothing counts as saved.
                if (answer.error.unanswered) {
                    saved = null
                    savedAnswers = null
                    if (schema != null || replacing) {
                        heldAnswers = null
                        if (heldIn != content.categoryId) heldIn = null
                    }
                }
                reduce { copy(save = SaveState.Failed(answer.error)) }
                Written(error = answer.error)
            }
        }
    }

    /**
     * The answers of [content] as the listing held them when this form read it, for a save that does not know the form of
     * their category; one that was changed since goes in the type it was stored in, and stays unsaved where that is not known.
     */
    private fun asStored(content: DraftContent): Map<String, JsonObject> {
        if (content.categoryId != storedIn) return emptyMap()
        val held = AttributeSchema.answers(stored).bare()
        return buildMap {
            for ((slug, value) in content.answers.bare()) {
                val wire = stored[slug] ?: continue
                val type = (wire["type"] as? JsonPrimitive)?.content.orEmpty()
                if (held[slug] == value) put(slug, wire) else if (value.sendable(type)) put(slug, value.toWire(type))
            }
        }
    }

    /** Another form wrote the listing: this one says so and waits for the seller's word. */
    private fun fellBehind() = reduce { copy(behind = true, save = SaveState.Idle) }

    private fun next() {
        val s = state.value
        if (s.issues.any { s.stepOf(it) == s.step }) return reduce { copy(flagged = flagged + step) }
        if (s.assist is AssistState.Failed) reduce { copy(assistPassed = true) }
        s.steps.getOrNull(s.steps.indexOf(s.step) + 1)?.let(::go)
    }

    private fun back() {
        val s = state.value
        val before = s.steps.getOrNull(s.steps.indexOf(s.step) - 1)
        if (before != null) go(before) else close()
    }

    /** The form is not being left after all. */
    private fun stay() {
        launch(CLOSE) {}
        reduce { copy(leaving = null) }
    }

    /**
     * Leaves the form once the server holds what it holds, and a publication under way has its answer: a listing
     * that was published, or could not be, is said instead. A second press while it waits changes nothing.
     */
    private fun close() {
        if (closing?.isActive == true) return
        reduce { copy(leaving = LeaveState.Waiting) }
        closing = launch(CLOSE) {
            val patience = this.launch {
                delay(CLOSE_WAIT)
                reduce { copy(leaving = if (publishing) LeaveState.Publishing else LeaveState.NotSaved) }
            }
            publication?.join()
            reduce { if (leaving == LeaveState.Publishing) copy(leaving = LeaveState.NotSaved) else this }
            while (!kept(state.value)) {
                val seen = edits
                val written = persist()
                val s = state.value
                if (kept(s)) break
                val underway = !s.photos.settled || s.fields == FieldsState.Loading
                if (written.error != null || written === SKIPPED || written === BEHIND || (!underway && edits == seen)) {
                    patience.cancel()
                    return@launch reduce { copy(leaving = LeaveState.NotSaved) }
                }
                if (underway) state.first { it.photos.settled && it.fields != FieldsState.Loading }
            }
            patience.cancel()
            reduce { copy(leaving = null) }
            emit(ComposeEffect.Closed)
            renew()
        }
    }

    private fun go(step: ComposeStep) {
        reduce { copy(step = step) }
        launch(STEP) { persist() }
    }

    /** What publishing the form waits for; null when nothing. */
    private fun blockOf(s: ComposeState): ComposeBlock? = when {
        !s.publishable -> ComposeBlock.OffTheBoard
        !s.photos.settled -> ComposeBlock.PhotosPending
        s.photos.any { it.phase is PhotoPhase.Failed } -> ComposeBlock.PhotosFailed
        s.content.categoryId != null && (s.fields == FieldsState.Loading || s.fields is FieldsState.Failed) -> ComposeBlock.FieldsUnavailable
        s.issues.isNotEmpty() || s.unsent.isNotEmpty() -> ComposeBlock.Incomplete
        else -> null
    }

    private fun blocked(block: ComposeBlock) = reduce {
        copy(block = block, flagged = steps.toSet(), step = if (block == ComposeBlock.Incomplete) stepOf((issues + unsent).first()) else step)
    }

    private fun publish() {
        val s = state.value
        val who = maker
        if (s.offer == null || s.loading || s.loadError != null || s.publishing || s.signInRequired || s.behind || who == null) return
        blockOf(s)?.let { return blocked(it) }
        // What an assistant would write from here on the seller has not seen: it does not go out.
        launch(ASSIST) {}
        reduce { copy(publishing = true, publishError = null, refused = emptyList(), block = null, assist = if (assist == AssistState.Working) AssistState.Idle else assist) }
        val run = epoch
        val lock = saving
        publication = detached {
            // No save of this form runs between the look at the listing and its publication.
            val result = lock.withLock { if (run == epoch) submit(who) else null }
            if (run == epoch) answered(result)
        }
    }

    /** Saves the form and publishes what was saved, all as [who]; null when there is nobody to do it for, or the form changed into one that waits. */
    private suspend fun submit(who: CallAccount): PublishResult? {
        blockOf(state.value)?.let { blocked(it); return null }
        val written = write(force = true)
        if (written.error != null) return PublishResult.Failed(written.error)
        val id = state.value.draftId
        if (written === SKIPPED || written === BEHIND || id == null) return null
        val mine = known
        return asked(who, { PublishResult.Failed(it) }) { seller.publish(id, written.draft, mine) }
    }

    private fun answered(result: PublishResult?) {
        if (result is PublishResult.Done) {
            reduce { copy(publishing = false, status = result.status) }
            // Something was written since the listing went out: that is not published, so nothing is said to be done.
            if (!left && !kept(state.value)) return changed()
            stay()
            if (!left) emit(ComposeEffect.Published(result.id, result.status))
            return renew()
        }
        stay()
        when (result) {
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
            PublishResult.Behind -> {
                reduce { copy(publishing = false) }
                fellBehind()
            }
            is PublishResult.Done, null -> reduce { copy(publishing = false) }
        }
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
        // The save publishing makes is not the seller adding a photo.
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
        reduce { copy(assist = AssistState.Working, assistPassed = false) }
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
            nameTerms()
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
            val cleared = LinkedHashSet<String>()
            for (field in schema.fields) {
                val value = offered[field.slug] ?: continue
                // A field without a control here is the listing's alone: nobody writes into it, an assistant included.
                if (field.kind is AttributeKind.Unsupported) continue
                val held = answers[field.slug]
                if (ANSWER + field.slug in written || (held != null && !held.blank && field.slug !in assistedAnswers)) continue
                // A term that was found under another one than the form holds by now is not one of its terms.
                val above = (field.kind as? AttributeKind.Terms)?.parent
                if (above != null && answers[above].term() != offered[above].term()) continue
                val candidate = answers + (field.slug to value)
                if (schema.states(candidate)[field.slug]?.visible != true || schema.check(candidate).any { it.slug == field.slug }) continue
                if (schema.retain(mapOf(field.slug to value)).kept.isEmpty()) continue
                val trial = chain.copy()
                val step = trial.follow(schema, answers, candidate, setOf(field.slug))
                // It adds: nothing of the seller's goes, and what was picked before stands only under what was named together with it.
                val theirs = answers.filter { (slug, held) -> slug != field.slug && !held.blank && slug !in assistedAnswers && slug !in taken }
                if (theirs.any { (slug, held) -> step.answers[slug] != held } || step.loose.any { offered[it].term() != answers[it].term() }) continue
                chain = trial
                answers = step.answers
                taken += field.slug
                taken -= step.cleared + step.returned
                cleared += step.cleared
                cleared -= step.returned + field.slug
            }
            copy(
                content = content.copy(answers = answers), edition = if (taken.isEmpty()) edition else edition + 1, assistedAnswers = assistedAnswers - cleared + taken,
                clearedAnswers = clearedAnswers - answers.keys + cleared,
            )
        }
        reopenTerms()
    }

    /** [block] as [who]; whatever it throws is a failure like any other, so that no save or publication is left open. */
    private suspend fun <T> asked(who: CallAccount, failed: (ListingsError) -> T, block: suspend () -> T): T = try {
        withContext(who) { block() }
    } catch (e: Exception) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        failed(ListingsError.of(TransportFailure.Unexpected("the request failed on this side: ${e::class.simpleName}")))
    }

    private suspend fun <T> asMaker(block: suspend () -> T): T = withContext(maker ?: EmptyCoroutineContext) { block() }

    /** What a save came to: the listing as the server answered it, or why it was not saved; neither when nothing was written. */
    private class Written(val error: ListingsError? = null, val draft: SellerDraft? = null)

    private companion object {
        val NOTHING = Written()

        /** Not asked for: nobody is signed in, the seller left, or the form is another one by now. */
        val SKIPPED = Written()

        /** Not written: another form wrote the listing since. */
        val BEHIND = Written()
        val CLOSE_WAIT = 5.seconds
        val TYPING = 250.milliseconds
        const val FIELDS = "fields"
        const val TERMS = "terms"
        const val NAMES = "names"
        const val BELOW = "below:"

        /** How many terms of a name are looked through for one that is held. */
        const val LOOKED = 50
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
