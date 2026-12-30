package stapel.listings.seller.ui.internal

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.insert

/**
 * Shows a number the way the reader's language writes it, while it is typed; the text of the field stays as typed, and a
 * point and a comma mean the same in it.
 *
 * @property point what stands before the fraction.
 * @property grouped the thousands are set apart.
 */
internal data class NumberLook(private val point: String, private val grouped: Boolean) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val whole = PLAIN.matchEntire(asCharSequence())?.groupValues?.get(1)?.length ?: return
        if (whole < length) replace(whole, whole + 1, point)
        if (grouped) for (at in whole - 3 downTo 1 step 3) insert(at, "\u202F")
    }

    private companion object {
        val PLAIN = Regex("(\\d+)([.,]\\d*)?")
    }
}
