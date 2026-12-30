package stapel.listings.seller.ui.internal

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.insert

/** Shows an amount with its thousands set apart while it is typed; the text of the field stays as typed. */
internal object GroupedAmount : OutputTransformation {
    private val PLAIN = Regex("(\\d+)([.,]\\d*)?")

    override fun TextFieldBuffer.transformOutput() {
        val whole = PLAIN.matchEntire(asCharSequence())?.groupValues?.get(1)?.length ?: return
        for (at in whole - 3 downTo 1 step 3) insert(at, "\u202F")
    }
}
