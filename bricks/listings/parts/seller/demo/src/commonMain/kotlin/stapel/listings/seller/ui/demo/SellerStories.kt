package stapel.listings.seller.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingStatus
import stapel.listings.seller.ComposeField
import stapel.listings.seller.ComposePhoto
import stapel.listings.seller.DraftContent
import stapel.listings.seller.DraftIssue
import stapel.listings.seller.FieldRule
import stapel.listings.seller.ListingPlace
import stapel.listings.seller.ModerationState
import stapel.listings.seller.MyCounters
import stapel.listings.seller.MyListing
import stapel.listings.seller.MyListingsTab
import stapel.listings.seller.PhotoPhase
import stapel.listings.seller.SellerOffer
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.AssistState
import stapel.listings.seller.presentation.ComposeBlock
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.ComposeStep
import stapel.listings.seller.presentation.FieldsState
import stapel.listings.seller.presentation.LeaveState
import stapel.listings.seller.presentation.MyListingsState
import stapel.listings.seller.presentation.SaveState
import stapel.listings.seller.presentation.TermSearch
import stapel.listings.seller.ui.ComposeListingScreen
import stapel.listings.seller.ui.ComposeSlots
import stapel.listings.seller.ui.MyListingsScreen
import stapel.listings.seller.ui.SellerUiBundle
import stapel.listings.ui.ListingsUiBundle
import stapel.listings.ui.listingsErrorCatalogs
import stapel.mvi.paging.AppendStatus
import stapel.mvi.paging.PagingState
import stapel.result.state.Freshness
import stapel.result.state.Resource
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Untracked
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryScope
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelListItem
import stapel.ui.skin.ListItemAccessory

private const val FORM = """[
  {"slug":"condition","name":"Condition","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,
    "options":[{"value":"new","label":"New"},{"value":"used","label":"Used"},{"value":"parts","label":"For parts"}]}},
  {"slug":"frame","name":"Frame size","mandatory":true,"group":"Basics","config":{"type":"int","min":30,"max":70,"postfix":"cm"},"description":"Seat tube, centre to top"},
  {"slug":"make","name":"Make","group":"Basics","config":{"type":"string","maxLength":40},"example":"Northwind"},
  {"slug":"extras","name":"Comes with","group":"Extras","config":{"type":"select",
    "options":[{"value":"bags","label":"Bags"},{"value":"pump","label":"Pump"},{"value":"lights","label":"Lights"},{"value":"lock","label":"Lock"}]}},
  {"slug":"gears","name":"Gears","group":"Extras","config":{"type":"select","maxSelected":1,"options":[
    {"value":"1","label":"Single speed"},{"value":"3","label":"3"},{"value":"7","label":"7"},{"value":"8","label":"8"},
    {"value":"11","label":"11"},{"value":"21","label":"21"},{"value":"27","label":"27"}]}},
  {"slug":"receipt","name":"Receipt kept","group":"Extras","config":{"type":"bool"}},
  {"slug":"wheel","name":"Wheel","group":"Extras","config":{"type":"convertible_unit","unit_m":"cm","unit_i":"in","min":10}}
]"""

private val schema = AttributeSchema.parse(Json.parseToJsonElement(FORM).jsonArray.map { it.jsonObject })

private val offer = SellerOffer(
    drafts = true, maxPhotos = 10, photoRequired = true, photoEdit = true, assistance = true,
    price = FieldRule.Required, place = FieldRule.Optional, contacts = FieldRule.Off, currency = "EUR",
)

private val steps = listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Details("Basics"), ComposeStep.More, ComposeStep.Finish)

private val written = DraftContent(
    title = "Touring bicycle, 28 inch",
    description = "Ridden for two summers, always kept indoors. New chain and brake pads.",
    categoryId = "31",
    categoryLabel = "Sport / Bicycles",
    price = "1250",
    photos = listOf("/media/bicycle-0.webp", "/media/bicycle-1.webp"),
    place = ListingPlace("Riverside"),
    answers = mapOf(
        "condition" to AttributeValue.Choice(listOf("used")),
        "frame" to AttributeValue.Number(56.0),
        "extras" to AttributeValue.Choice(listOf("bags", "pump")),
        "wheel" to AttributeValue.Measure(71.0, "cm"),
    ),
)

private fun form(step: ComposeStep, content: DraftContent = written) = ComposeState(
    loading = false, offer = offer, draftId = 7, status = ListingStatus.Draft, content = content, fields = FieldsState.Ready(schema),
    attributes = schema.states(content.answers), steps = steps, step = step, save = SaveState.Saved,
    photos = content.photos.mapIndexed { index, ref -> ComposePhoto(index.toLong(), ref = ref) },
)

private const val FAULTS = """[
  {"slug":"condition","name":"Condition","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,"options":[{"value":"used","label":"Used"}]}},
  {"slug":"receipt","name":"Receipt kept","group":"Papers","config":{"type":"bool"}},
  {"slug":"warranty","name":"Under warranty","group":"Papers","config":{"type":"bool"}},
  {"slug":"frame","name":"Frame","group":"Wear","config":{"type":"select","maxSelected":1,"options":[{"value":"none","label":"No marks"},{"value":"some","label":"Scratches"},{"value":"dents","label":"Dents"}]},
   "rules":[{"effect":"require","when":{"all":[{"feature":"condition","op":"in","values":["used"]}]}}]},
  {"slug":"other","name":"Other wear","group":"Wear","config":{"type":"string"},"example":"a worn saddle"},
  {"slug":"weight","name":"Weight","group":"Delivery","config":{"type":"int","postfix":"kg"}}
]"""

private val wear = AttributeSchema.parse(Json.parseToJsonElement(FAULTS).jsonArray.map { it.jsonObject })

private fun faults(): ComposeState {
    val answers = mapOf<String, AttributeValue>("condition" to AttributeValue.Choice(listOf("used")), "receipt" to AttributeValue.Flag(true), "warranty" to AttributeValue.Flag(false))
    return form(ComposeStep.More, written.copy(answers = answers)).copy(
        fields = FieldsState.Ready(wear), attributes = wear.states(answers), issues = listOf(DraftIssue(ComposeField.Attribute, AttributeProblem.Missing, "frame")),
    )
}

private const val TERMS = """[
  {"slug":"maker","name":"Make","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"bicycles","level":"Make"}}},
  {"slug":"model","name":"Model","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"bicycles","level":"Model","parentFeature":"maker"}}},
  {"slug":"colour","name":"Colour","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"colours","level":"Colour"}}},
  {"slug":"extras","name":"Comes with","config":{"type":"ref_select","maxSelected":3,"optionsRef":{"vocabulary":"extras","level":"Extra"}}}
]"""

private val bicycles = AttributeSchema.parse(Json.parseToJsonElement(TERMS).jsonArray.map { it.jsonObject })

private val makes = listOf("Northwind", "Riverline", "Summit", "Alder", "Beacon", "Cobble", "Drift", "Ember", "Foxglove").map { AttributeOption(it.lowercase(), it) }

private fun terms(): ComposeState {
    val answers = mapOf<String, AttributeValue>(
        "maker" to AttributeValue.Terms(listOf("northwind"), mapOf("northwind" to "Northwind")),
        "extras" to AttributeValue.Terms(listOf("bags", "pump"), mapOf("bags" to "Bags", "pump" to "Pump")),
    )
    return form(ComposeStep.Details(null), written.copy(answers = answers)).copy(
        fields = FieldsState.Ready(bicycles), attributes = bicycles.states(answers), steps = listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Details(null), ComposeStep.Finish),
    )
}

/** What an app would put into the form: its catalogue. */
private val appSlots = ComposeSlots(
    category = { picked, label, onPick ->
        StapelListItem(
            label ?: "Choose a category", supporting = picked?.let { "id $it" }, onClick = { onPick("31", "Sport / Bicycles") },
            accessory = ListItemAccessory.Chevron, event = Untracked("a story"),
        )
    },
)

@Composable
private fun StoryScope.Compose(state: ComposeState, slots: ComposeSlots = appSlots) {
    ComposeListingScreen(state, { event(it.toString()) }, slots, onSignIn = { event("sign in") })
}

private val day = kotlin.time.Instant.parse("2026-03-04T09:00:00Z")

private val mine = listOf(
    MyListing(1, "Touring bicycle, 28 inch, serviced this spring", "/media/bicycle.webp", ListingPrice("1250.50", "EUR"), ListingStatus.Published, ModerationState.Approved, listOf(ListingStatus.Paused, ListingStatus.Sold, ListingStatus.Archived), day),
    MyListing(2, "Desk lamp with a brass arm", "/media/lamp.webp", ListingPrice("45.00", "EUR"), ListingStatus.Published, ModerationState.Pending, listOf(ListingStatus.Paused), day),
    MyListing(3, "Garden bench, oak", null, null, ListingStatus.Pending, ModerationState.Pending, emptyList(), day),
)

private val drafts = listOf(
    MyListing(4, null, null, null, ListingStatus.Draft, ModerationState.NotSubmitted, emptyList(), day),
    MyListing(5, "Tent for four", "/media/tent.webp", ListingPrice("95.00", "EUR"), ListingStatus.Rejected, ModerationState.Rejected, listOf(ListingStatus.Draft), day),
)

private fun listed(rows: List<MyListing>, tab: MyListingsTab = MyListingsTab.Active, counters: MyCounters? = MyCounters(3, 2, 1, 0)) =
    MyListingsState(tab = tab, counters = counters, rows = PagingState(Resource.Ready(rows, Freshness.network(0)), AppendStatus.EndReached))

@Composable
private fun StoryScope.Mine(state: MyListingsState) {
    MyListingsScreen(state, { event(it.toString()) }, { event("open ${it.id}") }, { event("edit ${it.id}") }, { event("compose") }, { event("sign in") })
}

private fun compose(id: String, title: String, vararg states: stapel.showcase.StoryState, canvas: CanvasOptions = CanvasOptions(), content: @Composable StoryScope.() -> Unit) = story(id, title, *states, screen = "Compose", canvas = canvas, content = content)

private fun own(id: String, title: String, vararg states: stapel.showcase.StoryState, content: @Composable StoryScope.() -> Unit) = story(id, title, *states, screen = "Mine", content = content)

private val stories: List<Story> = listOf(
    compose("compose.photos", "Writing a listing: photos", ru) {
        Compose(
            form(ComposeStep.Photos).copy(
                photos = listOf(
                    ComposePhoto(0, ref = "/media/bicycle-0.webp"),
                    ComposePhoto(1, preview = "/media/bicycle-1.webp", phase = PhotoPhase.Uploading(40, 100)),
                    ComposePhoto(2, preview = "/media/bicycle-2.webp", phase = PhotoPhase.Failed(offline, retryable = true)),
                ),
                assist = AssistState.Working,
            ),
        )
    },
    compose("compose.describe", "Writing a listing: title and description, filled in by the assistant", ru, wide) {
        Compose(form(ComposeStep.Describe).copy(assist = AssistState.Done, assistedParts = setOf(ComposeField.Title, ComposeField.Description)))
    },
    compose("compose.owed", "A step the seller tried to leave", ru) {
        Compose(
            form(ComposeStep.Describe, DraftContent(description = "ok")).copy(
                save = SaveState.Idle, flagged = setOf(ComposeStep.Describe),
                issues = listOf(DraftIssue(ComposeField.Title, AttributeProblem.Missing), DraftIssue(ComposeField.Description, AttributeProblem.Below, bound = 4.0)),
            ),
        )
    },
    compose("compose.category", "Writing a listing: the category, with the app's picker") { Compose(form(ComposeStep.Category).copy(dropped = 2)) },
    compose("compose.category_bare", "The category on an app with no catalogue, its fields unread") {
        Compose(form(ComposeStep.Category).copy(fields = FieldsState.Failed(offline)), ComposeSlots())
    },
    compose("compose.details", "Writing a listing: the fields a category owes", ru, wide) {
        Compose(
            form(ComposeStep.Details("Basics")).copy(
                flagged = setOf(ComposeStep.Details("Basics")),
                issues = listOf(DraftIssue(ComposeField.Attribute, AttributeProblem.Above, "frame", 70.0)),
                assistedAnswers = setOf("condition"),
            ),
        )
    },
    compose("compose.more", "Writing a listing: the sections nothing is owed in, folded", ru) { Compose(form(ComposeStep.More)) },
    compose("compose.more_owed", "A section an answer made owed: marked and open, the others folded", ru, wide) { Compose(faults()) },
    compose("compose.terms", "The fields answered from a vocabulary: one cleared with its make, one list unread", ru, wide) {
        Compose(terms().copy(clearedAnswers = setOf("model"), unreadTerms = setOf("colour")))
    },
    compose("compose.terms_open", "Looking through the makes", ru, wide, canvas = CanvasOptions(height = 760.dp)) {
        Compose(terms().copy(terms = TermSearch("maker", terms = makes, popular = 3, loading = false)))
    },
    compose("compose.terms_offline", "A vocabulary that could not be read", canvas = CanvasOptions(height = 760.dp)) {
        Compose(terms().copy(terms = TermSearch("maker", loading = false, error = offline)))
    },
    compose("compose.finish", "Writing a listing: price, place and publishing", ru, wide) { Compose(form(ComposeStep.Finish)) },
    compose("compose.blocked", "Publishing that waits for the photos") {
        Compose(form(ComposeStep.Finish, written.copy(noPrice = true, price = "")).copy(block = ComposeBlock.PhotosPending, save = SaveState.Failed(offline)))
    },
    compose("compose.live", "A published listing opened again", ru) {
        Compose(form(ComposeStep.Finish).copy(address = "7", status = ListingStatus.Published, publishing = true))
    },
    compose("compose.unsaved", "A form that cannot be left yet: it is not saved", ru) {
        Compose(form(ComposeStep.Describe).copy(leaving = LeaveState.NotSaved, save = SaveState.Failed(offline)))
    },
    compose("compose.behind", "A form of a listing that another form changed meanwhile", ru) {
        Compose(form(ComposeStep.Describe).copy(address = "7", behind = true, save = SaveState.Idle))
    },
    compose("compose.loading", "The form before the deployment said what it offers") { Compose(ComposeState()) },
    compose("compose.signed_out", "The form without a session", ru) { Compose(ComposeState(loading = false, signInRequired = true)) },
    own("mine.active", "My listings", ru, wide) { Mine(listed(mine).copy(errors = mapOf(2 to offline), busy = setOf(3))) },
    own("mine.drafts", "My drafts, one rejected", ru) { Mine(listed(drafts, MyListingsTab.Drafts)) },
    own("mine.delete", "Deleting a draft") { Mine(listed(drafts, MyListingsTab.Drafts).copy(deleting = drafts[1])) },
    own("mine.empty", "An empty tab, the numbers unread", ru) { Mine(listed(emptyList(), MyListingsTab.Archived, counters = null).copy(countersFailed = true)) },
    own("mine.removed", "Listings a moderator took down") {
        Mine(listed(listOf(MyListing(9, "Scooter", "/media/scooter.webp", ListingPrice("300.00", "EUR"), ListingStatus.Blocked, ModerationState.Rejected)), MyListingsTab.Removed, MyCounters(3, 2, 1, 1)))
    },
    own("mine.offline", "My listings that could not be read") { Mine(MyListingsState(rows = PagingState(Resource.Failed(offline)))) },
    own("mine.signed_out", "My listings without a session", ru) { Mine(MyListingsState(signInRequired = true)) },
)

/** The stories of the seller's screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "listings-seller",
    title = "Listings: selling",
    stories = stories,
    environment = StoryEnvironment(
        // What both sides say the same way is said by the listings library.
        bundles = listOf(ListingsUiBundle, SellerUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(listingsErrorCatalogs())) { content() }
        },
    ),
)
