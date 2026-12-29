package stapel.search.internal

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import stapel.result.StapelResult
import stapel.search.StapelSearch
import stapel.search.model.SearchQuery
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory
import kotlin.time.Duration.Companion.milliseconds

/** One or two letters match nearly everything. */
private const val SUGGEST_FROM = 3
private val SUGGEST_PAUSE = 150.milliseconds

/** True when [typed] says enough to offer something for it. */
internal fun worthOffering(typed: String): Boolean = typed.trim().length >= SUGGEST_FROM

/** What to offer for [typed] inside [query], once the typing pauses. Offers are an extra: none when they cannot be read. */
internal suspend fun StapelSearch.offers(typed: String, query: SearchQuery): SearchSuggestions {
    delay(SUGGEST_PAUSE)
    val answer = results.suggest(typed.trim(), query.type, query.language)
    currentCoroutineContext().ensureActive()
    return (answer as? StapelResult.Ok)?.value ?: SearchSuggestions()
}

/** The search the count of [category] was made for: the document type and the language stay, nothing else does. */
internal fun SearchQuery.entering(category: SuggestedCategory): SearchQuery =
    SearchQuery(type = type, language = language).withText(category.text).withCategory(category.category)
