package stapel.listings.model

import kotlin.time.Instant

/**
 * One parameter of a listing, ready to be drawn without the catalogue's schema.
 *
 * @property slug the parameter's code.
 * @property name its name, null when the stored row has none.
 * @property value what the seller filled in.
 */
public data class ListingParameter(val slug: String, val name: ListingText?, val value: ParameterValue)

/** The value of a [ListingParameter]. */
public sealed interface ParameterValue {
    /** One or more texts: a typed value, or chosen options. */
    public data class Words(
        /** The texts. */
        val words: List<ListingText>,
        /** True when [words] are the steps of a path (a make, then its model), false for a set. */
        val path: Boolean = false,
        /** What stands before the value. */
        val prefix: ListingText? = null,
        /** What stands after the value. */
        val unit: ListingText? = null,
    ) : ParameterValue

    /** A number. */
    public data class Number(
        /** The number as plain decimal text, already converted and rounded. */
        val amount: String,
        /** Whether thousands are set apart; a year is not a quantity. */
        val grouped: Boolean,
        /** What stands before the number. */
        val prefix: ListingText? = null,
        /** What the number is measured in. */
        val unit: ListingText? = null,
    ) : ParameterValue

    /** Yes or no. */
    public data class Flag(
        /** The answer. */
        val on: Boolean,
        /** The catalogue's own words for this answer, null when it has none. */
        val label: ListingText? = null,
    ) : ParameterValue

    /** A date. */
    public data class Day(
        /** The moment. */
        val instant: Instant,
    ) : ParameterValue

    /** A colour. */
    public data class Colour(
        /** Its name. */
        val label: ListingText,
        /** `#RRGGBB` when the seller chose an exact shade. */
        val hex: String? = null,
    ) : ParameterValue

    /** A heading over the parameters after it. */
    public data object Heading : ParameterValue

    /** Rows of parameters that belong together (a price ladder). */
    public data class Group(
        /** The rows, each a list of parameters. */
        val rows: List<List<ListingParameter>>,
    ) : ParameterValue

    /** The seller filled it in and it is not shown to others. That says nothing about it being checked. */
    public data object Withheld : ParameterValue
}
