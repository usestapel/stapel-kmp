package stapel.tasks.internal

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.tasks.api.TasksContract
import stapel.tasks.api.TasksKeys
import stapel.wire.CacheKey
import stapel.wire.CacheScope
import stapel.wire.KeyPattern
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * One board as one workspace sees it: what a refusal, a write or a cache entry belongs to.
 *
 * @property workspace the selected workspace, null for no selection.
 * @property boardId the board, a UUID in lower case.
 * @property viewer the account, null while it is not known. Part of the cache key although the cache keeps accounts
 *   apart: a sign-in over a live session names the next account before its partition opens, and a read still asked for by
 *   the account before must not answer the next one's.
 */
internal data class BoardRef(val workspace: String?, val boardId: String, val viewer: String? = null) {
    /** Where the board is read. */
    val place: Place get() = Place(workspace, viewer)
}

/**
 * Whose data is on screen.
 *
 * @property workspace the selected workspace, null for no selection.
 * @property viewer the account, null while it is not known.
 */
internal data class Place(val workspace: String?, val viewer: String?) {
    /** True when [now] only names what was not known here: nothing was read as somebody else. */
    fun isLearnedAs(now: Place): Boolean = (workspace == null || workspace == now.workspace) && (viewer == null || viewer == now.viewer)
}

/** A UUID in the server's spelling, so an id typed into an address names the same entry; other text as it is. */
internal fun canonicalId(id: String): String = if (Uuid.matches(id)) id.lowercase() else id

private val Uuid = Regex("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/**
 * The selected workspace ("" for none), kept as an entry of the cache and answered by the app, not the server: a
 * cache with workspace partitions asks every observed entry again in the partition it moved to, so whoever
 * observes this one learns of the move.
 */
internal val selectedWorkspaceSpec: QuerySpec<String> = QuerySpec(
    CacheKey.of(NAMESPACE, "selected-workspace"), String.serializer(), TasksContract.SCHEMA_SHA256,
    ReadPolicy.StaleWhileRevalidate(freshFor = Duration.ZERO, retainFor = 1.days), Persistence.Never,
)

/** Every entry of [workspace]; each key starts with this segment, so one pattern reaches the whole workspace. */
internal fun workspacePattern(workspace: String?): KeyPattern = KeyPattern.of(NAMESPACE, workspaceSegment(workspace))

/** Every entry of one board in its workspace: the board, its cards under every filter, card details. */
internal fun boardPattern(ref: BoardRef): KeyPattern = KeyPattern.of(NAMESPACE, *boardPath(ref))

/** What a generated invalidation [pattern] reaches in the workspace (and board) of [ref]. */
internal fun scoped(pattern: KeyPattern, ref: BoardRef): KeyPattern = KeyPattern.of(
    NAMESPACE,
    *(if (pattern.pathPrefix.firstOrNull() == BOARDS) arrayOf(workspaceSegment(ref.workspace)) else boardPath(ref)),
    *pattern.pathPrefix.toTypedArray(),
)

/** The generated [key] inside [workspace]. */
internal fun scoped(key: CacheKey, workspace: String?): CacheKey = under(key, arrayOf(workspaceSegment(workspace)))

/** The generated [key] inside the board of [ref]. */
internal fun scoped(key: CacheKey, ref: BoardRef): CacheKey = under(key, boardPath(ref))

private fun under(key: CacheKey, prefix: Array<String>): CacheKey {
    require(key.scope == CacheScope.User) { "an app-wide entry has no workspace" }
    return CacheKey.of(NAMESPACE, *prefix, *key.path.toTypedArray(), args = key.args?.let(Json::parseToJsonElement))
}

private fun workspaceSegment(workspace: String?): String = "ws=" + workspace.orEmpty()

private fun boardPath(ref: BoardRef): Array<String> = arrayOf(workspaceSegment(ref.workspace), "b=" + ref.boardId, "u=" + ref.viewer.orEmpty())

private const val NAMESPACE = "tasks"
private const val BOARDS = "boards"

/**
 * The read spec of [operationId] at [key], its policy and persistence taken from the cache plan
 * (`contracts/tasks/cache.json`, generated into [TasksKeys.hints]); the durations are this library's:
 * boards are shared, so what is held is shown at once and read again.
 */
internal fun <T> planned(operationId: String, key: CacheKey, serializer: KSerializer<T>): QuerySpec<T> {
    val hint = TasksKeys.hints[operationId]
    val policy = when (hint?.policy) {
        "network_only" -> ReadPolicy.NetworkOnly
        "network_first" -> ReadPolicy.NetworkFirst(retainFor = 7.days)
        "cache_first" -> ReadPolicy.CacheFirst(freshFor = 1.hours, retainFor = 7.days)
        else -> ReadPolicy.StaleWhileRevalidate(freshFor = 5.seconds, retainFor = 7.days)
    }
    val persistence = when {
        hint?.sensitive == true || hint?.persistence == "memory_only" -> Persistence.MemoryOnly
        hint?.persistence == "never" -> Persistence.Never
        else -> Persistence.Durable
    }
    return QuerySpec(key, serializer, TasksContract.SCHEMA_SHA256, policy, persistence)
}
