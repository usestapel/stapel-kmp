package stapel.listings.ui

import androidx.compose.runtime.Composable
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingText
import stapel.listings.ui.internal.currencySign
import stapel.listings.ui.internal.decimalPoint
import stapel.listings.ui.internal.listingsImages
import stapel.listings.ui.internal.money
import stapel.listings.ui.internal.words as localised

/** How this library writes and draws a listing, for a page of someone else's that shows listings too. */
public object ListingsLook {
    /** What the photo references mean here: as the subtree says ([LocalListingsImages]), else as `di.ListingsBrick` was told. */
    @Composable
    public fun images(): ListingsImages = listingsImages()

    /** The words of [text]: a key is looked up in the app's strings, and falls back when nobody translated it. */
    @Composable
    public fun words(text: ListingText): String = localised(text)

    /** [price] with its thousands set apart and the sign of its currency; cents are written only when there are any. */
    @Composable
    public fun price(price: ListingPrice): String = money(price, decimalPoint())

    /** What the reader's language puts before the fraction of a number. */
    @Composable
    public fun point(): String = decimalPoint()

    /** The sign of the currency [code] ("EUR"), as [price] writes it; the code where no sign names one currency. */
    public fun currency(code: String): String = currencySign(code)
}
