@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeProblem
import stapel.listings.seller.attributes.AttributeSchema
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.attributes.fields
import stapel.listings.seller.presentation.ComposeBlock
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.ComposeStep
import stapel.listings.seller.presentation.FieldsState
import stapel.listings.seller.presentation.stepsOf

private const val PHONE = """[
  {"slug":"kind","name":"Condition","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,"options":[{"value":"new","label":"New"},{"value":"used","label":"Used"}]}},
  {"slug":"screen","name":"Screen","group":"Faults","config":{"type":"string"},"rules":[{"effect":"require","when":{"all":[{"feature":"kind","op":"in","values":["used"]}]}}]},
  {"slug":"flaws","name":"Other faults","group":"Faults","config":{"type":"string"}},
  {"slug":"link","name":"Video","group":"Media","config":{"type":"string"}}
]"""

/** Which sections of a category are steps, and what the step of the rest says of the others. */
class ComposeSectionsTest {
    private val used = ComposeIntent.SetAnswer("kind", AttributeValue.Choice(listOf("used")))

    private fun TestScope.send(p: ComposePresenter, vararg intents: ComposeIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    private fun TestScope.written(form: String = PHONE): ComposePresenter {
        val f = SellerFixture(this, form = form)
        val p = ComposePresenter(f.seller, f.context, null)
        runCurrent()
        send(p, ComposeIntent.AddPhotos(listOf(picture("a.jpg"))), ComposeIntent.SetTitle("Phone"), ComposeIntent.SetDescription("Works."), ComposeIntent.PickCategory("12"), ComposeIntent.SetPrice("45"))
        return p
    }

    @Test
    fun onlyASectionThatIsAlwaysOwedIsAStepAndAnAnswerNeverMovesTheSteps() = runTest {
        val p = written()
        val steps = listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Details("Basics"), ComposeStep.More, ComposeStep.Finish)
        assertEquals(steps, p.state.value.steps)
        assertEquals(listOf<String?>("Faults", "Media"), p.state.value.sections.map { it.name })
        send(p, used)
        assertEquals(steps, p.state.value.steps)
        assertEquals(listOf("screen", "flaws", "link"), p.state.value.fieldsOf(ComposeStep.More).map { it.slug })
    }

    @Test
    fun anAnswerGivenEarlierMarksTheSectionItMakesOwed() = runTest {
        val p = written()
        send(p, ComposeIntent.SetAnswer("kind", AttributeValue.Choice(listOf("new"))), ComposeIntent.GoTo(ComposeStep.More))
        assertTrue(p.state.value.skippable)
        assertFalse(p.state.value.sections.any { it.required })
        send(p, ComposeIntent.GoTo(ComposeStep.Details("Basics")), used)
        // Said before the seller is there.
        val faults = p.state.value.sections.first()
        assertEquals(true to listOf("screen"), faults.required to faults.unsettled.map { it.slug })
        assertFalse(p.state.value.sections.last().required)
        send(p, ComposeIntent.GoTo(ComposeStep.More))
        assertFalse(p.state.value.skippable)
        send(p, ComposeIntent.Next)
        assertEquals(ComposeStep.More, p.state.value.step)
        assertEquals(listOf("screen"), p.state.value.shown(ComposeStep.More).map { it.slug })
        send(p, ComposeIntent.SetAnswer("screen", AttributeValue.Text("Scratched")))
        assertEquals(Triple(true, emptyList<String>(), 1), p.state.value.sections.first().let { Triple(it.required, it.unsettled.map { field -> field.slug }, it.answered) })
        send(p, ComposeIntent.Next)
        assertEquals(ComposeStep.Finish, p.state.value.step)
    }

    @Test
    fun aStepWithAnAnswerInItIsNotSkipped() = runTest {
        val p = written()
        send(p, ComposeIntent.SetAnswer("link", AttributeValue.Text("a")), ComposeIntent.GoTo(ComposeStep.More))
        assertEquals(false to 1, p.state.value.skippable to p.state.value.sections.last().answered)
        send(p, ComposeIntent.SetAnswer("link", null))
        assertEquals(true to 0, p.state.value.skippable to p.state.value.sections.last().answered)
        send(p, ComposeIntent.GoTo(ComposeStep.Finish))
        assertFalse(p.state.value.skippable)
    }

    @Test
    fun publishingLeadsToWhatIsOwedInTheRest() = runTest {
        val p = written()
        send(p, used, ComposeIntent.GoTo(ComposeStep.Finish), ComposeIntent.Publish)
        val s = p.state.value
        assertEquals(ComposeBlock.Incomplete to ComposeStep.More, s.block to s.step)
        assertEquals(AttributeProblem.Missing, s.shown(ComposeStep.More).single { it.slug == "screen" }.problem)
    }

    @Test
    fun aSectionWithoutAStepOfItsOwnIsFoundInTheRest() = runTest {
        val p = written()
        send(p, ComposeIntent.GoTo(ComposeStep.Details("Faults")))
        assertEquals(ComposeStep.More, p.state.value.step)
        send(p, ComposeIntent.GoTo(ComposeStep.Details("Nowhere")))
        assertEquals(ComposeStep.More, p.state.value.step)
    }

    @Test
    fun aDraftOpensAtItsFirstStepWithItsSectionsAsTheyAre() = runTest {
        val f = SellerFixture(this, form = PHONE)
        val first = ComposePresenter(f.seller, f.context, null)
        runCurrent()
        send(first, ComposeIntent.PickCategory("12"), used, ComposeIntent.SetAnswer("flaws", AttributeValue.Text("None")), ComposeIntent.GoTo(ComposeStep.More), ComposeIntent.Close)
        val p = ComposePresenter(f.seller, f.context, "100")
        runCurrent()
        val s = p.state.value
        assertEquals(ComposeStep.Photos, s.step)
        assertEquals(true to 1, s.sections.first().let { it.required to it.answered })
    }

    @Test
    fun withNothingToAskInTheRestThereIsNoSuchStep() = runTest {
        val basics = """{"slug":"kind","name":"Kind","mandatory":true,"group":"Basics","config":{"type":"string"}}"""
        val never = """{"slug":"gone","name":"Gone","group":"Rest","config":{"type":"string"},"rules":[{"effect":"show","when":{"all":[{"feature":"kind","op":"in","values":["x"]}]}}]}"""
        val caption = """{"slug":"head","name":"Head","group":"More","config":{"type":"header"}}"""
        for (form in listOf("[$basics]", "[$basics,$never,$caption]")) {
            val s = written(form).state.value
            assertEquals(listOf(ComposeStep.Photos, ComposeStep.Describe, ComposeStep.Category, ComposeStep.Details("Basics"), ComposeStep.Finish), s.steps, form)
            assertEquals(emptyList(), s.sections, form)
        }
    }

    @Test
    fun everythingThatIsOwedIsOnExactlyOneStepWhateverTheAnswersAre() {
        for (seed in 0 until 400) {
            val random = Random(seed)
            val slugs = List(random.nextInt(1, 9)) { "f$it" }
            val schema = AttributeSchema.parse(
                fields(
                    slugs.joinToString(",", "[", "]") { slug ->
                        val rule = """{"effect":"${listOf("require", "show", "hide").random(random)}","when":{"all":[{"feature":"${slugs.random(random)}","op":"in","values":["y"]}]}}"""
                        """{"slug":"$slug","name":"$slug","mandatory":${random.nextInt(4) == 0},"group":"g${random.nextInt(3)}","config":{"type":"${if (random.nextInt(6) == 0) "header" else "string"}"},"rules":[${if (random.nextBoolean()) rule else ""}]}"""
                    },
                ),
            )
            val answers = slugs.filter { random.nextBoolean() }.associateWith<String, AttributeValue> { AttributeValue.Text("y") }
            val states = schema.states(answers)
            val offer = SellerOffer(drafts = true, maxPhotos = 1, photoRequired = false, photoEdit = false, assistance = false, price = FieldRule.Off, place = FieldRule.Off, contacts = FieldRule.Off, currency = "EUR")
            val s = ComposeState(offer = offer, fields = FieldsState.Ready(schema), attributes = states, steps = stepsOf(offer, schema, states), content = DraftContent(answers = answers))
            for ((slug, field) in states) if (field.required && field.visible && schema.field(slug)?.kind != AttributeKind.Caption) {
                assertEquals(1, s.steps.count { step -> s.fieldsOf(step).any { it.slug == slug } }, "seed $seed: $slug")
            }
        }
    }
}
