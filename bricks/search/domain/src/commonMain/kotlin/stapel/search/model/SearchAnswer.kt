package stapel.search.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Instant

/**
 * A caption as the server sent it.
 *
 * @property text the words, or a translation key.
 * @property isKey whether [text] is a translation key; a key nobody translated is shown as it is.
 */
public data class SearchText(val text: String, val isKey: Boolean)

/** How many documents match. */
public sealed interface HitCount {
    /**
     * Exactly this many.
     *
     * @property value the number.
     */
    public data class Exact(val value: Int) : HitCount

    /**
     * This many, possibly more: written `1200+`.
     *
     * @property value the floor.
     */
    public data class AtLeast(val value: Int) : HitCount

    /** The engine cannot say. Never shown as zero: nothing is written. */
    public data object Unknown : HitCount
}

/**
 * A feature a row carries for its card, as the catalogue wrote it.
 *
 * @property slug the feature.
 * @property name what the feature is called.
 * @property type the kind of feature, null when the server named none.
 * @property value what this row has there, written to stand alone: with its unit, or after the name when the bare words say
 *   nothing ("Floor: 3"); null when the server sent [name] only.
 */
public data class SearchBadge(val slug: String, val name: String, val type: String? = null, val value: String? = null)

/**
 * One result.
 *
 * @property id the document's key at its source.
 * @property card the stored fields of the row, exactly as the server sent them; the host's card reads what it knows.
 * @property promoted a paid placement. The law asks for the mark, so a card always shows it.
 * @property ownerId the seller, empty when the source named none.
 * @property distanceKm how far from the searched point, null without one.
 * @property nearby whether the row is inside the searched radius, null when the server drew no such line.
 */
public data class SearchHit(
    val id: String,
    val card: JsonObject = JsonObject(emptyMap()),
    val promoted: Boolean = false,
    val ownerId: String = "",
    val distanceKm: Double? = null,
    val nearby: Boolean? = null,
) {
    /** The `title` field. */
    val title: String? get() = field("title")

    /** The `price` field, the amount as stored. */
    val price: String? get() = field("price")

    /** The `currency` field, an ISO 4217 code. */
    val currency: String? get() = field("currency")

    /** The place in words: the `location_label` field, else `location`. */
    val location: String? get() = field("location_label") ?: field("location")

    /** The `published_at` field; null when it is absent or no moment. */
    val publishedAt: Instant? get() = field("published_at")?.let(Instant::parseOrNull)

    /** The `description_snippet` field, the beginning of the description. */
    val description: String? get() = field("description_snippet")

    /** The `features_badges` field: what the catalogue marks a row with. */
    val badges: List<SearchBadge> get() = features("features_badges")

    /** The `features_title` field: what the catalogue names a row by, next to its title. */
    val titleFeatures: List<SearchBadge> get() = features("features_title")

    /** The picture references in the seller's order: `images`, or the one `image`. What a reference means is the host's to know. */
    val images: List<String> get() = (card["images"] as? JsonArray)?.mapNotNull { it.words() }?.takeIf { it.isNotEmpty() } ?: listOfNotNull(field("image"))

    /** The text (or number) under [name] in [card]; null when it is absent, blank or structured. */
    public fun field(name: String): String? = card[name]?.words()

    private fun features(name: String) = (card[name] as? JsonArray).orEmpty().mapNotNull { row ->
        val feature = row as? JsonObject ?: return@mapNotNull null
        val words = feature["name"]?.words() ?: return@mapNotNull null
        val label = feature["label"]?.words()
        val value = when (feature["presentation"]?.words()) {
            "value_unit" -> label?.let { listOfNotNull(it, feature["unit"]?.words()).joinToString("\u00A0") }
            "name_value" -> label?.let { "$words $it" }
            else -> label
        }
        SearchBadge(feature["slug"]?.words().orEmpty(), words, feature["type"]?.words(), value)
    }

    private fun JsonElement.words(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}

/**
 * The category an answer is about, as the server understood the one it was asked for.
 *
 * @property path the ids from the root to it joined with `/`.
 * @property slugs the addresses from the root to it, null when one of them has none.
 */
public data class SearchCategory(val path: String, val slugs: List<String>? = null)

/**
 * One page of an answer.
 *
 * @property hits the rows.
 * @property count how many match in all.
 * @property facets what the answer can be narrowed by.
 * @property sort the order the server applied.
 * @property next where the next page starts, null on the last one.
 * @property category the category searched in, null when none was asked for.
 */
public data class SearchAnswer(
    val hits: List<SearchHit>,
    val count: HitCount,
    val facets: SearchFacets,
    val sort: String,
    val next: SearchCursor?,
    val category: SearchCategory? = null,
)

/**
 * A category offered while typing: a place to go, with the search it stands for.
 *
 * @property id the category.
 * @property name its name.
 * @property path the names from the root to it; three categories may share a name.
 * @property category the path a search takes it by.
 * @property text what to search inside it; empty when [count] is about the whole category.
 * @property count how many documents following it shows, null when the server could not count.
 */
public data class SuggestedCategory(
    val id: Int,
    val name: String,
    val path: List<String>,
    val category: String,
    val text: String,
    val count: Int?,
)

/**
 * What to offer under the search field.
 *
 * @property categories places to go, best first.
 * @property terms texts to search for.
 */
public data class SearchSuggestions(val categories: List<SuggestedCategory> = emptyList(), val terms: List<String> = emptyList()) {
    /** True when there is nothing to offer. */
    val isEmpty: Boolean get() = categories.isEmpty() && terms.isEmpty()
}
