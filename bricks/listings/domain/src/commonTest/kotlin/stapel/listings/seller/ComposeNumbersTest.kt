@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter

private const val NUMBERS = """[{"slug":"count","name":"Count","config":{"type":"int"}},
    {"slug":"score","name":"Score","config":{"type":"float"}},
    {"slug":"length","name":"Length","config":{"type":"convertible_unit","unitType":"length","unit_m":"cm"}},
    {"slug":"note","name":"Note","config":{"type":"string","maxLength":10}}]"""

/** A number no field can hold is an error at that field: never an exception, and never in the way of the others. */
class ComposeNumbersTest {
    private fun TestScope.send(p: ComposePresenter, vararg intents: ComposeIntent) {
        intents.forEach(p::dispatch)
        runCurrent()
    }

    private fun TestScope.rest() {
        advanceTimeBy(1401.milliseconds)
        runCurrent()
    }

    @Test
    fun everyNumericFieldTakesAnyNumberWithoutHoldingUpTheOthers() = runTest {
        val f = SellerFixture(this, form = NUMBERS)
        val p = ComposePresenter(f.seller, f.context, null)
        runCurrent()
        send(p, ComposeIntent.PickCategory("12", "Lamps"))
        val long = "9".repeat(400)
        // What each kind of field makes of what is typed: sent, or an error at the field.
        val whole = setOf(0.0, -3.0, 2147483647.0, -2147483648.0)
        val numbers = listOf(0.0, -3.0, 0.5, -0.25, 2147483647.0, 2147483648.0, -2147483648.0, -2147483649.0, 3e9, 1e300, -1e300, 5e-324, Double.MAX_VALUE, long.toDouble(), Double.NaN)
        val texts = listOf("-", ".", "1 234", "1.234,56", "12abc", long)
        var turn = 0
        for (slug in listOf("count", "score", "length")) {
            fun value(number: Double) = if (slug == "length") AttributeValue.Measure(number, "cm") else AttributeValue.Number(number)
            val tries = numbers.map { value(it) to (if (slug == "count") it in whole else !it.isNaN() && !it.isInfinite()) } + texts.map { AttributeValue.Text(it) to false }
            for ((answer, fits) in tries) {
                val note = "n${++turn}"
                send(p, ComposeIntent.SetAnswer(slug, answer), ComposeIntent.SetAnswer("note", AttributeValue.Text(note)), ComposeIntent.SetTitle("Lamp $turn"))
                rest()
                val held = f.drafts.values.single()
                val at = "$slug = $answer"
                assertEquals("Lamp $turn", held.titleDraft, at)
                val sent = held.featuresDraft.orEmpty()
                assertEquals(fits, slug in sent, at)
                assertEquals(true, "note" in sent, at)
                assertEquals(fits, p.state.value.issues.none { it.slug == slug } && p.state.value.unsent.none { it.slug == slug }, at)
            }
            // An empty field is no answer and no error.
            send(p, ComposeIntent.SetAnswer(slug, null))
            rest()
            assertEquals(false to true, (slug in f.drafts.values.single().featuresDraft.orEmpty()) to p.state.value.issues.none { it.slug == slug })
        }
    }
}
