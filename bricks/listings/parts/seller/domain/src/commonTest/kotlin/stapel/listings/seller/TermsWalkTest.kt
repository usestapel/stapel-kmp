@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import stapel.listings.api.model.IntDto
import stapel.listings.api.model.RefSelectDto
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.fields
import stapel.listings.seller.attributes.term
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure

private const val CHAIN = """[
  {"slug":"make","name":"Make","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"phones","level":"Make"}}},
  {"slug":"model","name":"Model","mandatory":true,"config":{"type":"ref_select","optionsRef":{"vocabulary":"phones","level":"Model","parentFeature":"make"}}},
  {"slug":"memory","name":"Memory","config":{"type":"int","optionsRef":{"vocabulary":"phones","level":"Memory","parentFeature":"model"}}},
  {"slug":"extras","name":"Extras","config":{"type":"ref_select","optionsRef":{"vocabulary":"extras","level":"Extra"},"maxSelected":2}}
]"""

private val MAKES = listOf("m0", "m1", "m2")
private val MODELS = mapOf("m0" to listOf("m0a", "m0b"), "m1" to listOf("m1a"), "m2" to listOf("m2a", "m2b"))
private val MEMORIES = mapOf("m0a" to listOf("1", "2"), "m0b" to listOf("3"), "m1a" to listOf("4", "5"), "m2a" to listOf("6"), "m2b" to listOf("7", "8"))

/** A term of a level is called by its code with an "n" before it; a memory by its number. */
private fun name(level: String, code: String) = if (level == "Memory") code else "n$code"

/** Lists that are slow and fail now and then. */
private class SlowTerms(private val random: Random) : ListingTermsSource {
    var steady = false

    /** What could not be asked: a name and the term it was looked for under. */
    val missed = HashSet<Pair<String, String?>>()

    override suspend fun terms(query: TermsQuery): StapelResult<TermsPage, StapelError> {
        delay(random.nextLong(0, 900))
        if (!steady && random.nextInt(8) == 0) return StapelResult.Err(TransportFailure.Offline("terms")).also { missed += query.text to query.parent }
        val all = when (query.level) {
            "Make" -> MAKES
            "Model" -> query.parent?.let { MODELS[it].orEmpty() } ?: MODELS.values.flatten()
            "Memory" -> query.parent?.let { MEMORIES[it].orEmpty() } ?: MEMORIES.values.flatten()
            else -> listOf("x", "y")
        }.filter { query.text in name(query.level, it) }
        return StapelResult.Ok(TermsPage(all.drop(query.offset).take(2).map { AttributeOption(it, name(query.level, it)) }, 0, all.size))
    }

    override suspend fun labels(vocabulary: String, level: String, codes: List<String>): StapelResult<Map<String, String>, StapelError> =
        StapelResult.Ok(codes.associateWith { name(level, it) })
}

/**
 * Random picks of a make, a model and a memory from what is on screen, in any order, with slow and failing lists, another
 * category, saves that are lost and an assistant that speaks up again and again. However they fall: nothing stands under a
 * term it does not belong to unless the vocabulary could not be asked; the assistant changes nothing that is the seller's;
 * and the server holds what the form shows.
 */
class TermsWalkTest {
    private fun TestScope.send(p: ComposePresenter, vararg intents: ComposeIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    private fun TestScope.rest(millis: Int) {
        advanceTimeBy(millis.milliseconds)
        runCurrent()
    }

    private fun codes(p: ComposePresenter): Map<String, String?> = p.state.value.content.answers.mapValues { it.value.term() }

    private fun said(random: Random): AssistUpdate.Suggestion {
        val make = MAKES.random(random)
        val model = MODELS.getValue(make).random(random)
        val all = fields("""[{"type":"ref_select","value":["$make"]},{"type":"ref_select","value":["$model"]},{"type":"int","value":${MEMORIES.getValue(model).random(random)}}]""")
        val answers = listOf("make", "model", "memory").zip(all).toMap<String, JsonObject>()
        return AssistUpdate.Suggestion(answers = answers.filterKeys { it == "make" || random.nextInt(4) != 0 })
    }

    @Test
    fun aTermStandsUnderItsOwnAndTheSellersStays() = runTest {
        for (seed in 1..SEEDS) {
            val random = Random(seed)
            val source = SlowTerms(random)
            val f = SellerFixture(this, form = CHAIN, terms = source, assistant = { flowOf(said(random)) })
            f.forms["13"] = CHAIN
            val p = ComposePresenter(f.seller, f.context, null).also { runCurrent() }
            val steps = mutableListOf<String>()
            try {
                send(p, ComposeIntent.PickCategory("12", "Phones"), ComposeIntent.AddPhotos(listOf(picture("a.jpg"))))
                repeat(STEPS) {
                    val open = p.state.value.terms
                    when (random.nextInt(13)) {
                        0, 1, 2 -> if (open == null) listOf("make", "model", "memory", "extras").random(random).let { steps += "open $it"; send(p, ComposeIntent.OpenTerms(it)) }
                        3, 4, 5, 6 -> if (open != null && open.terms.isNotEmpty()) {
                            val term = open.terms.random(random)
                            steps += "pick ${term.code}"
                            val kind = assertIs<AttributeKind.Terms>(p.state.value.schema?.field(open.slug)?.kind)
                            send(p, ComposeIntent.SetAnswer(open.slug, kind.answer(listOf(term))), ComposeIntent.CloseTerms)
                        }
                        7 -> if (open != null) { steps += "more"; send(p, ComposeIntent.MoreTerms) }
                        8 -> if (open == null) listOf("make", "model", "memory").random(random).let { steps += "clear $it"; send(p, ComposeIntent.SetAnswer(it, null)) }
                        9 -> if (random.nextInt(4) == 0) { steps += "category"; send(p, ComposeIntent.PickCategory(if (p.state.value.content.categoryId == "12") "13" else "12", "Other")) }
                        10 -> listOf(Fate.Lost, Fate.Missed, Fate.Ok).random(random).let { steps += "save $it"; f.next(SellerOps.PATCH, it) }
                        11 -> {
                            steps += "assist"
                            val theirs = codes(p) - p.state.value.assistedAnswers
                            send(p, ComposeIntent.AssistAgain)
                            assertEquals(theirs, codes(p).filterKeys { it in theirs }, "the assistant changed what is the seller's")
                        }
                        else -> listOf(50, 400, 1500).random(random).let { steps += "wait $it"; rest(it) }
                    }
                }
                f.fates.clear()
                source.steady = true
                send(p, ComposeIntent.CloseTerms)
                rest(5000)
                send(p, ComposeIntent.SetTitle("end"))
                rest(5000)
                val held = codes(p)
                fun belongs(slug: String, above: String, all: Map<String, List<String>>) {
                    val code = held[slug] ?: return
                    val under = held[above] ?: return
                    val called = if (slug == "memory") code else "n$code"
                    assertTrue(code in all.getValue(under) || (called to under) in source.missed, "$code stands under $under")
                }
                belongs("model", "make", MODELS)
                belongs("memory", "model", MEMORIES)
                val stored = f.drafts.values.single().featuresDraft.orEmpty().mapValues { (_, value) -> if (value is IntDto) value.value.toString() else (value as RefSelectDto).value?.single() }
                assertEquals<Map<String, String?>>(held, stored, "the server holds something else")
            } catch (e: AssertionError) {
                throw AssertionError("seed $seed: ${steps.joinToString()}\n${e.message}", e)
            }
        }
    }

    private companion object {
        const val SEEDS = 300
        const val STEPS = 40
    }
}
