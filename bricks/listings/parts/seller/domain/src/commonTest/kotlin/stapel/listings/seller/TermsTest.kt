@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import stapel.listings.api.model.FeatureDto
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.seller.attributes.AttributeIssue
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.TermChain
import stapel.listings.seller.attributes.fields
import stapel.listings.seller.attributes.term
import stapel.listings.seller.presentation.ComposeBlock
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.ComposeStep
import stapel.listings.seller.presentation.SaveState
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.wire.WireJson

private const val PHONE = """[
  {"slug":"make","name":"Make","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"phones","level":"Make"}}},
  {"slug":"model","name":"Model","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"phones","level":"Model","parentFeature":"make"}}},
  {"slug":"memory","name":"Memory","config":{"type":"int","optionsRef":{"vocabulary":"phones","level":"Memory","parentFeature":"model"},"postfix":"GB"}},
  {"slug":"extras","name":"Extras","config":{"type":"ref_select","optionsRef":{"vocabulary":"extras","level":"Extra"},"minSelected":1,"maxSelected":2}},
  {"slug":"note","name":"Note","config":{"type":"string"}}
]"""

/** Vocabularies in memory: the terms of a level, each under a parent or none. */
private class Vocabulary(private val terms: Map<String, List<Triple<String, String, String?>>>) : ListingTermsSource {
    val asked = mutableListOf<TermsQuery>()
    val named = mutableListOf<List<String>>()
    var down = false
    var popular = 0
    var gate: CompletableDeferred<Unit>? = null

    /** Holds an answer that goes on although nobody waits for it any more. */
    var deaf: CompletableDeferred<Unit>? = null

    override suspend fun terms(query: TermsQuery): StapelResult<TermsPage, StapelError> {
        asked += query
        deaf?.let { withContext(NonCancellable) { it.await() } }
        gate?.await()
        if (down) return StapelResult.Err(TransportFailure.Offline("terms"))
        val all = terms[query.level].orEmpty().filter { (_, label, parent) -> label.contains(query.text, ignoreCase = true) && (query.parent == null || parent == null || parent == query.parent) }
        val page = all.drop(query.offset).take(query.limit).map { AttributeOption(it.first, it.second) }
        return StapelResult.Ok(TermsPage(page, if (query.offset == 0) popular else 0, all.size))
    }

    override suspend fun labels(vocabulary: String, level: String, codes: List<String>): StapelResult<Map<String, String>, StapelError> {
        named += codes
        if (down) return StapelResult.Err(TransportFailure.Offline("terms"))
        return StapelResult.Ok(terms[level].orEmpty().filter { it.first in codes }.associate { it.first to it.second })
    }
}

private fun phones() = Vocabulary(
    mapOf(
        "Make" to listOf(Triple("a", "Acorn", null), Triple("b", "Birch", null)) + (1..118).map { Triple("m$it", "Make $it", null) },
        "Model" to listOf(Triple("a1", "One", "a"), Triple("a2", "Two", "a"), Triple("b1", "Solo", "b")),
        "Memory" to listOf(Triple("64", "64", "a1"), Triple("128", "128", "a1"), Triple("256", "256", "a2"), Triple("32", "32", "b1")),
        "Extra" to listOf(Triple("x", "Case", null), Triple("y", "Charger", null), Triple("z", "Box", null)),
    ),
)

/** Fields answered from a vocabulary: looking through it, the chain of makes and models, and what is stored. */
class TermsTest {
    private fun TestScope.compose(f: SellerFixture, address: String? = null): ComposePresenter = ComposePresenter(f.seller, f.context, address).also { runCurrent() }

    private fun TestScope.send(p: ComposePresenter, vararg intents: ComposeIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    private fun TestScope.rest(millis: Int = 1500) {
        advanceTimeBy(millis.milliseconds)
        runCurrent()
    }

    private fun kind(p: ComposePresenter, slug: String) = assertIs<AttributeKind.Terms>(p.state.value.schema?.field(slug)?.kind)

    private fun TestScope.pick(p: ComposePresenter, slug: String, vararg terms: Pair<String, String>) =
        send(p, ComposeIntent.SetAnswer(slug, kind(p, slug).answer(terms.map { AttributeOption(it.first, it.second) })))

    private fun codes(p: ComposePresenter): Map<String, String?> = p.state.value.content.answers.mapValues { it.value.term() }

    private fun feature(json: String) = WireJson.decodeFromString(FeatureDto.serializer(), json)

    @Test
    fun aFieldSaysWhichVocabularyAnswersItAndHowMany() {
        val schema = AttributeSchema.parse(fields(PHONE))
        assertEquals(AttributeKind.Terms("phones", "Make"), schema.field("make")?.kind)
        assertEquals(AttributeKind.Terms("phones", "Model", parent = "make"), schema.field("model")?.kind)
        assertEquals(AttributeKind.Terms("phones", "Memory", parent = "model", number = true, postfix = "GB"), schema.field("memory")?.kind)
        assertEquals(AttributeKind.Terms("extras", "Extra", min = 1, max = 2), schema.field("extras")?.kind)
        // Any number only where the field says so; one without a level cannot be asked.
        val odd = AttributeSchema.parse(
            fields("""[{"slug":"any","config":{"type":"ref_select","maxSelected":null,"optionsRef":{"vocabulary":"v","level":"L"}}},{"slug":"lost","config":{"type":"ref_select","optionsRef":{"vocabulary":"v"}}}]"""),
        )
        assertEquals(AttributeKind.Terms("v", "L", max = null), odd.field("any")?.kind)
        assertEquals(AttributeKind.Unsupported("ref_select"), odd.field("lost")?.kind)
        val answers = mapOf<String, AttributeValue>("extras" to AttributeValue.Terms(listOf("x", "y", "z")), "make" to AttributeValue.Terms(listOf("a")), "model" to AttributeValue.Terms(listOf("a1")))
        assertEquals(listOf(AttributeIssue("extras", AttributeProblem.Above, 2.0)), schema.check(answers))
        // Where the app reads no vocabularies there is no control for them.
        assertEquals(AttributeKind.Unsupported("ref_select"), AttributeSchema.parse(fields(PHONE), terms = false).field("make")?.kind)
    }

    @Test
    fun whatIsPickedIsSentByItsCodeAndKeepsItsName() = runTest {
        val f = SellerFixture(this, form = PHONE, terms = phones())
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        pick(p, "make", "a" to "Acorn")
        pick(p, "model", "gone" to "Zero")
        rest()
        val draft = f.drafts.getValue(100)
        assertEquals(mapOf("make" to feature("""{"type":"ref_select","value":["a"]}"""), "model" to feature("""{"type":"ref_select","value":["gone"]}""")), draft.featuresDraft)
        // Opened again the term the vocabulary no longer has is still shown by its name, sent as it was, and nothing is written.
        val again = compose(f, "100")
        assertEquals(mapOf("gone" to "Zero"), assertIs<AttributeValue.Terms>(again.state.value.content.answers["model"]).labels)
        rest()
        assertEquals(0, f.count(SellerOps.PATCH))
        send(again, ComposeIntent.SetTitle("Phone"))
        rest()
        assertEquals(draft.featuresDraft, f.drafts.getValue(100).featuresDraft)
    }

    @Test
    fun aTermWithoutANameIsAskedForItAndOneNobodyKnowsStaysItsCode() = runTest {
        val terms = phones()
        val f = SellerFixture(this, form = PHONE, terms = terms)
        f.draft(7, category = "12", title = "Phone", features = mapOf("make" to feature("""{"type":"ref_select","value":["b"]}"""), "model" to feature("""{"type":"ref_select","value":["zz"]}""")))
        val p = compose(f, "7")
        assertEquals(mapOf("b" to "Birch"), assertIs<AttributeValue.Terms>(p.state.value.content.answers["make"]).labels)
        assertEquals(emptyMap(), assertIs<AttributeValue.Terms>(p.state.value.content.answers["model"]).labels)
        // A name is no edit.
        rest()
        assertEquals(0, f.count(SellerOps.PATCH))
        send(p, ComposeIntent.Close)
        assertNull(p.state.value.leaving)
    }

    @Test
    fun aNameLearnedElsewhereIsNoNewerText() = runTest {
        val f = SellerFixture(this, form = PHONE, terms = phones())
        val features = mapOf("make" to feature("""{"type":"ref_select","value":["a"]}"""))
        f.draft(7, category = "12", title = "Phone", features = features)
        val first = compose(f, "7")
        f.draft(7, category = "12", title = "Phone", features = features, meta = WireJson.parseToJsonElement("""{"stapel_compose":{"terms":{"make":{"a":"Acorn"}}}}"""))
        compose(f, "7")
        send(first, ComposeIntent.SetTitle("Phone 1"))
        rest()
        assertEquals("Phone 1" to false, f.drafts.getValue(7).titleDraft to first.state.value.behind)
        // Another make is one.
        f.draft(7, category = "12", title = "Phone", features = mapOf("make" to feature("""{"type":"ref_select","value":["b"]}""")))
        compose(f, "7")
        send(first, ComposeIntent.SetTitle("Phone 2"))
        rest()
        assertEquals("Phone" to true, f.drafts.getValue(7).titleDraft to first.state.value.behind)
    }

    @Test
    fun aNameIsNothingLeftToSave() = runTest {
        val f = SellerFixture(this, form = PHONE, terms = phones())
        f.forms.remove("12")
        val features = mapOf("make" to feature("""{"type":"ref_select","value":["a"]}"""))
        val meta = WireJson.parseToJsonElement("""{"stapel_compose":{"terms":{"make":{"a":"Acorn"}}}}""")
        f.draft(7, category = "12", title = "Phone", features = features, meta = meta)
        val p = compose(f, "7")
        f.draft(7, category = "12", title = "Phones", features = features, meta = meta)
        compose(f, "7")
        send(p, ComposeIntent.SetTitle("Phone 1"))
        rest()
        send(p, ComposeIntent.KeepMine)
        rest()
        assertEquals("Phone 1", f.drafts.getValue(7).titleDraft)
        send(p, ComposeIntent.Close)
        assertNull(p.state.value.leaving)
    }

    @Test
    fun anotherMakeTakesTheModelAwayAndTheMakeBringsItBack() = runTest {
        val f = SellerFixture(this, form = PHONE, terms = phones())
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        pick(p, "make", "a" to "Acorn")
        pick(p, "model", "a1" to "One")
        pick(p, "memory", "128" to "128")
        pick(p, "extras", "x" to "Case")
        // A make with several models, so nothing is answered for the seller.
        pick(p, "make", "m1" to "Make 1")
        assertEquals(mapOf<String, String?>("make" to "m1", "extras" to "x"), codes(p))
        assertEquals(setOf("model", "memory"), p.state.value.clearedAnswers)
        // Saved meanwhile or not, what was picked is back with its make.
        rest()
        assertEquals(setOf("make", "extras"), f.drafts.getValue(100).featuresDraft?.keys)
        pick(p, "make", "a" to "Acorn")
        assertEquals(mapOf<String, String?>("make" to "a", "model" to "a1", "memory" to "128", "extras" to "x"), codes(p))
        assertEquals(emptySet(), p.state.value.clearedAnswers)
        rest()
        assertEquals(setOf("make", "model", "memory", "extras"), f.drafts.getValue(100).featuresDraft?.keys)
        // The same make once more changes nothing.
        pick(p, "make", "a" to "Acorn")
        assertEquals("a1", codes(p)["model"])
    }

    @Test
    fun whateverIsAnsweredATermNeverStandsUnderAnotherThanItWasPickedUnder() {
        val schema = AttributeSchema.parse(fields(PHONE))
        val order = listOf("make", "model", "memory")
        for (seed in 1..300) {
            val random = Random(seed)
            val chain = TermChain()
            var answers = emptyMap<String, AttributeValue>()
            repeat(30) {
                val at = random.nextInt(3)
                val above = if (at == 0) "" else answers[order[at - 1]].term() ?: "-"
                val number = "$above$at${random.nextInt(2)}".filter { it.isDigit() }
                val value: AttributeValue? = when {
                    random.nextInt(4) == 0 -> null
                    at == 2 -> AttributeValue.Number(number.toDouble())
                    else -> AttributeValue.Terms(listOf("$above/$at${random.nextInt(3)}"))
                }
                val slug = order[at]
                val after = if (value == null) answers - slug else answers + (slug to value)
                val step = chain.follow(schema, answers, after, setOf(slug))
                assertEquals(value, step.answers[slug])
                assertTrue(step.cleared.none { it in step.answers }, "seed $seed")
                answers = step.answers
                val model = answers["model"].term()
                // One picked under nothing stays, for the vocabulary to say whether it belongs.
                if (model != null && !model.startsWith("-/")) assertEquals(answers["make"].term() ?: "-", model.substringBeforeLast('/'), "seed $seed: $answers")
            }
        }
    }

    @Test
    fun whatIsTypedIsLookedForOnceItRestsAndNothingOfAnotherTextCanBePicked() = runTest {
        val terms = phones().apply { popular = 2 }
        val f = SellerFixture(this, form = PHONE, terms = terms)
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        send(p, ComposeIntent.OpenTerms("make"))
        var open = assertNotNull(p.state.value.terms)
        assertEquals(listOf("Acorn", "Birch"), open.terms.take(2).map { it.label })
        assertEquals(listOf(50, 2), listOf(open.terms.size, open.popular))
        assertTrue(open.more && !open.loading)
        send(p, ComposeIntent.MoreTerms)
        send(p, ComposeIntent.MoreTerms)
        open = assertNotNull(p.state.value.terms)
        assertEquals(listOf(120, 2), listOf(open.terms.size, open.popular))
        assertEquals(false, open.more)
        assertEquals(listOf(0, 50, 100), terms.asked.map { it.offset })
        send(p, ComposeIntent.MoreTerms)
        assertEquals(3, terms.asked.size)
        terms.asked.clear()
        send(p, ComposeIntent.FindTerms("bi"))
        assertEquals(emptyList(), p.state.value.terms?.terms)
        rest(100)
        send(p, ComposeIntent.FindTerms("bir"))
        rest(249)
        assertEquals(0, terms.asked.size)
        rest(1)
        assertEquals(listOf("bir"), terms.asked.map { it.text })
        assertEquals(listOf("Birch"), p.state.value.terms?.terms?.map { it.label })
        // An answer that comes after the vocabulary was closed is nobody's.
        terms.gate = CompletableDeferred()
        send(p, ComposeIntent.FindTerms("a"))
        rest(250)
        send(p, ComposeIntent.CloseTerms)
        terms.gate?.complete(Unit)
        runCurrent()
        assertNull(p.state.value.terms)
    }

    @Test
    fun aModelIsLookedForAmongThoseOfItsMake() = runTest {
        val terms = phones()
        val f = SellerFixture(this, form = PHONE, terms = terms)
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        send(p, ComposeIntent.OpenTerms("model"))
        // Without a make every model is offered.
        assertEquals(3, p.state.value.terms?.terms?.size)
        send(p, ComposeIntent.CloseTerms)
        pick(p, "make", "a" to "Acorn")
        send(p, ComposeIntent.OpenTerms("model"))
        assertEquals(listOf("a1", "a2"), p.state.value.terms?.terms?.map { it.code })
    }

    @Test
    fun aVocabularyThatLeavesOneAnswerGivesIt() = runTest {
        val f = SellerFixture(this, form = PHONE, terms = phones())
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        pick(p, "make", "b" to "Birch")
        // The only model of the make, and the only memory of that model.
        assertEquals(mapOf<String, String?>("make" to "b", "model" to "b1", "memory" to "32"), codes(p))
        assertEquals(setOf("model", "memory"), p.state.value.onlyAnswers)
        rest()
        assertEquals(setOf("make", "model", "memory"), f.drafts.getValue(100).featuresDraft?.keys)
        // It can be taken back, and stays so.
        send(p, ComposeIntent.SetAnswer("memory", null))
        rest()
        assertEquals(mapOf<String, String?>("make" to "b", "model" to "b1"), codes(p))
        assertEquals(setOf("model"), p.state.value.onlyAnswers)
    }

    @Test
    fun aVocabularyThatCannotBeReadHoldsUpItsFieldAlone() = runTest {
        val terms = phones().apply { down = true }
        val f = SellerFixture(this, form = PHONE, terms = terms)
        val p = compose(f)
        send(
            p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))), ComposeIntent.SetTitle("Phone"), ComposeIntent.SetDescription("Works well."), ComposeIntent.PickCategory("12", "Phones"),
            ComposeIntent.SetPrice("45"),
        )
        send(p, ComposeIntent.OpenTerms("make"))
        assertNotNull(p.state.value.terms?.error)
        assertEquals(setOf("make"), p.state.value.unreadTerms)
        send(p, ComposeIntent.CloseTerms, ComposeIntent.SetAnswer("note", AttributeValue.Text("kept")))
        rest()
        assertEquals(SaveState.Saved, p.state.value.save)
        send(p, ComposeIntent.Publish)
        assertEquals(ComposeBlock.Incomplete, p.state.value.block)
        assertIs<ComposeStep.Details>(p.state.value.step)
        assertEquals(listOf("make", "model"), p.state.value.issues.map { it.slug })
        // Asked again at the field it goes on where it stopped.
        send(p, ComposeIntent.OpenTerms("make"))
        terms.down = false
        send(p, ComposeIntent.MoreTerms)
        assertEquals(50 to null, p.state.value.terms?.terms?.size to p.state.value.terms?.error)
        assertEquals(emptySet(), p.state.value.unreadTerms)
        terms.down = true
        send(p, ComposeIntent.MoreTerms)
        assertEquals(50, p.state.value.terms?.terms?.size)
        assertNotNull(p.state.value.terms?.error)
        pick(p, "make", "a" to "Acorn")
        pick(p, "model", "a1" to "One")
        send(p, ComposeIntent.Publish)
        assertEquals(listOf(100), f.submissions)
        assertEquals("kept", (f.drafts.getValue(100).featuresDraft?.get("note") as? stapel.listings.api.model.StringDto)?.value)
    }

    @Test
    fun anotherCategoryTakesTheTermsOfTheSameVocabularyOnly() = runTest {
        val f = SellerFixture(this, form = PHONE, terms = phones())
        f.forms["13"] = """[{"slug":"make","name":"Make","config":{"type":"ref_select","optionsRef":{"vocabulary":"phones","level":"Make"}}},
            {"slug":"model","name":"Model","config":{"type":"ref_select","optionsRef":{"vocabulary":"tablets","level":"Model","parentFeature":"make"}}}]"""
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        pick(p, "make", "a" to "Acorn")
        pick(p, "model", "a1" to "One")
        send(p, ComposeIntent.PickCategory("13", "Tablets"))
        assertEquals(mapOf<String, String?>("make" to "a") to 1, codes(p) to p.state.value.dropped)
    }

    @Test
    fun theAssistantsModelIsTakenOnlyUnderTheAssistantsMake() = runTest {
        fun answer(code: String) = fields("""[{"type":"ref_select","value":["$code"]}]""").single()
        val said = AssistUpdate.Suggestion(categoryId = "12", categoryLabel = "Phones", answers = mapOf<String, JsonObject>("make" to answer("a"), "model" to answer("a1")))
        val f = SellerFixture(this, form = PHONE, terms = phones(), assistant = { flowOf(said) })
        val p = compose(f)
        send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
        rest()
        assertEquals(mapOf<String, String?>("make" to "a", "model" to "a1"), codes(p))
        assertEquals(setOf("make", "model"), p.state.value.assistedAnswers)
        assertEquals(mapOf("a" to "Acorn"), assertIs<AttributeValue.Terms>(p.state.value.content.answers["make"]).labels)
        // The seller names another make: the model goes, and asked again the assistant does not put it under that one.
        pick(p, "make", "m1" to "Make 1")
        send(p, ComposeIntent.AssistAgain)
        rest()
        assertEquals(mapOf<String, String?>("make" to "m1"), codes(p))
        assertEquals(emptySet(), p.state.value.assistedAnswers)
    }

    @Test
    fun theAssistantTakesNothingAwayFromTheSeller() = runTest {
        fun answer(code: String) = fields("""[{"type":"ref_select","value":["$code"]}]""").single()
        val picked = mapOf<String, String?>("model" to "a1", "memory" to "128")
        for ((said, expected) in listOf(
            // The make alone may be another one's; with the seller's own model beside it it is that model's.
            mapOf("make" to answer("a")) to picked,
            mapOf("make" to answer("b"), "model" to answer("b1")) to picked,
            mapOf("make" to answer("a"), "model" to answer("a1")) to picked + ("make" to "a"),
        )) {
            val f = SellerFixture(this, form = PHONE, terms = phones(), assistant = { flowOf(AssistUpdate.Suggestion(answers = said)) })
            val p = compose(f)
            send(p, ComposeIntent.PickCategory("12", "Phones"))
            pick(p, "model", "a1" to "One")
            pick(p, "memory", "128" to "128")
            send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
            rest()
            assertEquals(expected, codes(p))
            assertEquals(emptySet(), p.state.value.clearedAnswers)
            assertEquals(expected.keys - picked.keys, p.state.value.assistedAnswers)
        }
    }

    @Test
    fun theAssistantsSecondWordTakesNoMemoryTheSellerPickedUnderItsFirst() = runTest {
        fun answer(code: String) = fields("""[{"type":"ref_select","value":["$code"]}]""").single()
        var model = "a1"
        val f = SellerFixture(this, form = PHONE, terms = phones(), assistant = { flowOf(AssistUpdate.Suggestion(answers = mapOf("make" to answer(model.take(1)), "model" to answer(model)))) })
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"), ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
        rest()
        pick(p, "memory", "128" to "128")
        for (other in listOf("a2", "b1")) {
            model = other
            send(p, ComposeIntent.AssistAgain)
            rest()
            assertEquals(mapOf<String, String?>("make" to "a", "model" to "a1", "memory" to "128"), codes(p), other)
        }
    }

    @Test
    fun aModelPickedBeforeItsMakeStaysAndAnothersGoes() = runTest {
        val terms = phones()
        val f = SellerFixture(this, form = PHONE, terms = terms)
        val p = compose(f)
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        pick(p, "memory", "128" to "128")
        pick(p, "model", "a1" to "One")
        pick(p, "make", "a" to "Acorn")
        val all = mapOf<String, String?>("make" to "a", "model" to "a1", "memory" to "128")
        assertEquals(all to emptySet(), codes(p) to p.state.value.clearedAnswers)
        // Without a make once more, and another one's: the model goes, and is back when that make is taken back.
        send(p, ComposeIntent.SetAnswer("make", null), ComposeIntent.SetAnswer("memory", null))
        pick(p, "model", "a1" to "One")
        pick(p, "memory", "128" to "128")
        pick(p, "make", "m1" to "Make 1")
        assertEquals(mapOf<String, String?>("make" to "m1") to setOf("model", "memory"), codes(p) to p.state.value.clearedAnswers)
        send(p, ComposeIntent.SetAnswer("make", null))
        assertEquals(mapOf<String, String?>("model" to "a1", "memory" to "128"), codes(p))
        // What cannot be asked stays; the server has the last word.
        terms.down = true
        pick(p, "make", "m1" to "Make 1")
        assertEquals(mapOf<String, String?>("make" to "m1", "model" to "a1", "memory" to "128"), codes(p))
    }

    @Test
    fun aMakeThatBringsItsModelBackLooksAtWhatWasPickedMeanwhile() = runTest {
        for ((memory, stays) in listOf("256" to true, "128" to false)) {
            val p = compose(SellerFixture(this, form = PHONE, terms = phones()))
            send(p, ComposeIntent.PickCategory("12", "Phones"))
            pick(p, "make", "a" to "Acorn")
            pick(p, "model", "a2" to "Two")
            pick(p, "make", "m1" to "Make 1")
            pick(p, "memory", memory to memory)
            pick(p, "make", "a" to "Acorn")
            // The only memory of the model takes the place of one that is not that model's.
            assertEquals(mapOf<String, String?>("make" to "a", "model" to "a2") + (if (stays) mapOf("memory" to memory) else emptyMap()), codes(p) - (if (stays) "" else "memory"))
            assertEquals(!stays, codes(p)["memory"] != memory)
        }
    }

    @Test
    fun whatTheSellerTookBackStaysAway() = runTest {
        val p = compose(SellerFixture(this, form = PHONE, terms = phones()))
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        pick(p, "make", "a" to "Acorn")
        pick(p, "model", "a1" to "One")
        pick(p, "memory", "128" to "128")
        pick(p, "make", "m1" to "Make 1")
        pick(p, "make", "a" to "Acorn")
        send(p, ComposeIntent.SetAnswer("memory", null))
        pick(p, "make", "m1" to "Make 1")
        pick(p, "make", "a" to "Acorn")
        assertEquals(mapOf<String, String?>("make" to "a", "model" to "a1"), codes(p))
    }

    @Test
    fun theOpenListFollowsWhatIsAnsweredAboveIt() = runTest {
        val terms = phones()
        val p = compose(SellerFixture(this, form = PHONE, terms = terms))
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        val slow = CompletableDeferred<Unit>()
        terms.gate = slow
        pick(p, "make", "b" to "Birch")
        terms.gate = null
        send(p, ComposeIntent.OpenTerms("memory"))
        send(p, ComposeIntent.FindTerms("2"))
        rest()
        assertEquals(listOf("128", "256", "32"), p.state.value.terms?.terms?.map { it.code })
        // The only model of the make comes late: the memories are now that model's, for the same word.
        slow.complete(Unit)
        runCurrent()
        assertEquals("2" to listOf("32"), p.state.value.terms?.text to p.state.value.terms?.terms?.map { it.code })
    }

    @Test
    fun anOnlyAnswerThatComesLateIsNotPutUnderAnotherMake() = runTest {
        val terms = phones()
        val p = compose(SellerFixture(this, form = PHONE, terms = terms))
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        val slow = CompletableDeferred<Unit>()
        terms.deaf = slow
        pick(p, "make", "b" to "Birch")
        terms.deaf = null
        pick(p, "make", "m1" to "Make 1")
        slow.complete(Unit)
        runCurrent()
        assertEquals(mapOf<String, String?>("make" to "m1"), codes(p))
    }

    @Test
    fun aTermThatComesTwiceIsShownOnce() = runTest {
        val pages = ArrayDeque(listOf(listOf("a", "a", "b"), listOf("b", "c"), listOf("a", "c")))
        val source = object : ListingTermsSource {
            override suspend fun terms(query: TermsQuery) = StapelResult.Ok(TermsPage(pages.removeFirst().map { AttributeOption(it, it) }, 0, 10))
            override suspend fun labels(vocabulary: String, level: String, codes: List<String>) = StapelResult.Ok(emptyMap<String, String>())
        }
        val p = compose(SellerFixture(this, form = PHONE, terms = source))
        send(p, ComposeIntent.PickCategory("12", "Phones"))
        send(p, ComposeIntent.OpenTerms("make"))
        assertEquals(listOf("a", "b") to true, p.state.value.terms?.let { it.terms.map { t -> t.code } to it.more })
        send(p, ComposeIntent.MoreTerms)
        assertEquals(listOf("a", "b", "c") to true, p.state.value.terms?.let { it.terms.map { t -> t.code } to it.more })
        // A page with nothing new is the end.
        send(p, ComposeIntent.MoreTerms)
        assertEquals(listOf("a", "b", "c") to false, p.state.value.terms?.let { it.terms.map { t -> t.code } to it.more })
    }

    @Test
    fun withoutVocabulariesWhatTheListingHoldsGoesBackUntouched() = runTest {
        val f = SellerFixture(this, form = PHONE)
        val held = mapOf("make" to feature("""{"type":"ref_select","value":["a"]}"""), "model" to feature("""{"type":"ref_select","value":["a1"]}"""))
        f.draft(7, category = "12", title = "Phone", description = "Works.", price = "45.00", images = listOf("stored/a"), features = held, status = ListingStatusEnum.Published)
        val p = compose(f, "7")
        assertEquals(emptyList(), p.state.value.issues)
        send(p, ComposeIntent.SetTitle("Phones"))
        rest()
        assertEquals(held, f.drafts.getValue(7).featuresDraft)
        // A new listing of such a category owes what cannot be given here.
        val fresh = compose(f)
        send(fresh, ComposeIntent.PickCategory("12", "Phones"))
        assertTrue(fresh.state.value.issues.any { it.slug == "make" && it.problem == AttributeProblem.Unsupported })
    }
}
