package stapel.categories.internal

import kotlinx.serialization.KSerializer
import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.categories.api.CategoriesContract
import stapel.categories.api.CategoriesKeys
import stapel.wire.CacheKey
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * The read spec of [operationId] at [key], its policy and persistence taken from the cache plan
 * (`contracts/categories/cache.json`, generated into [CategoriesKeys.hints]); the durations are this
 * library's: a catalogue changes rarely, so a held level is fresh for five minutes and shown for a week.
 */
internal fun <T> planned(operationId: String, key: CacheKey, serializer: KSerializer<T>): QuerySpec<T> {
    val hint = CategoriesKeys.hints[operationId]
    val policy = when (hint?.policy) {
        "network_only" -> ReadPolicy.NetworkOnly
        "network_first" -> ReadPolicy.NetworkFirst(retainFor = 7.days)
        "cache_first" -> ReadPolicy.CacheFirst(freshFor = 1.hours, retainFor = 7.days)
        else -> ReadPolicy.StaleWhileRevalidate(freshFor = 5.minutes, retainFor = 7.days)
    }
    val persistence = when {
        hint?.sensitive == true || hint?.persistence == "memory_only" -> Persistence.MemoryOnly
        hint?.persistence == "never" -> Persistence.Never
        else -> Persistence.Durable
    }
    return QuerySpec(key, serializer, CategoriesContract.SCHEMA_SHA256, policy, persistence)
}
