package stapel.listings.seller

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.runtime.IdGenerator
import stapel.wire.ActiveAccount
import stapel.wire.MediaUploader

/**
 * Where the form of a category comes from. This library depends on no catalogue: the app joins it to the one it
 * has, which answers with the attribute engine's definition documents (one per field, `slug` and `config` at
 * least), the form the category's features are read in.
 */
public fun interface ListingFieldsSource {
    /** The definitions of the fields of the category a listing names as [categoryId]. */
    public suspend fun fields(categoryId: String): StapelResult<List<JsonObject>, StapelError>
}

/**
 * What an assistant is given.
 *
 * @property draftId the draft on the server.
 * @property photos the stored photos, in order.
 * @property title what the seller wrote as a title; empty when the seller wrote none.
 * @property description what the seller wrote as a description.
 * @property categoryId the category the seller picked.
 * @property sellerFilled the slugs of the fields the seller answered: an assistant leaves them alone.
 */
public data class AssistRequest(
    val draftId: Int,
    val photos: List<String>,
    val title: String,
    val description: String,
    val categoryId: String?,
    val sellerFilled: Set<String>,
)

/** What an assistant says while it works. */
public sealed interface AssistUpdate {
    /**
     * What it would write so far; a later one replaces an earlier one.
     *
     * @property title a title.
     * @property description a description.
     * @property categoryId a category, as a listing names it.
     * @property categoryLabel what that category is called.
     * @property answers answers by slug, in the draft's form (`{"type", "value"}`).
     */
    public data class Suggestion(
        val title: String? = null,
        val description: String? = null,
        val categoryId: String? = null,
        val categoryLabel: String? = null,
        val answers: Map<String, JsonObject> = emptyMap(),
    ) : AssistUpdate

    /**
     * It gave up.
     *
     * @property error why.
     */
    public data class Failed(val error: StapelError) : AssistUpdate
}

/**
 * Fills a listing in from its photos and what was written: the app's own job (the listings contract has none). The
 * flow ends when the assistant is done. It is asked once per input and never again for the same one, and what it
 * says is only added: the form does not wait for it and nothing the seller wrote is replaced.
 */
public fun interface ListingAssistant {
    /** Starts on [request]; collecting stops when the form goes away. */
    public fun assist(request: AssistRequest): Flow<AssistUpdate>
}

/**
 * The app's last word before a listing is published: saving how the seller is to be reached, for one. A refusal
 * stops the publishing and is shown.
 */
public fun interface PublishGate {
    /** Called with the saved draft, right before it is published. */
    public suspend fun beforePublish(draftId: Int): StapelResult<Unit, StapelError>
}

/**
 * What the seller's side is wired with. Everything is optional: a part that is not wired is not offered.
 *
 * @property config the app's switches.
 * @property fields the forms of the categories; without it a category has no fields here.
 * @property uploader stores photos; without it, or without [account], photos are not asked for.
 * @property account who is signed in, for a photo picked now and stored later.
 * @property ids makes the token a new draft is recognised by after an unanswered create.
 * @property capabilities what the deployment allows.
 * @property assistant fills the form in.
 * @property gate the app's last word before publishing.
 */
public class SellerSetup(
    public val config: SellerConfig = SellerConfig(),
    public val fields: ListingFieldsSource? = null,
    public val uploader: MediaUploader? = null,
    public val account: ActiveAccount? = null,
    public val ids: IdGenerator? = null,
    public val capabilities: SellerCapabilitiesSource = SellerCapabilitiesSource.Open,
    public val assistant: ListingAssistant? = null,
    public val gate: PublishGate? = null,
)
