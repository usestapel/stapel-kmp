package stapel.cache

import kotlinx.serialization.KSerializer
import stapel.wire.CacheKey
import stapel.wire.CacheScope

/**
 * Everything the cache needs to know about one read: generated per operation by the codegen.
 *
 * @property key the entry's key; its `scope` picks the partition (user or app).
 * @property serializer encodes the value for storage and decodes it back.
 * @property schemaHash hash of the operation's response schema; an entry stored under another
 *   hash is dropped on read (a miss), so a contract change never decodes old bytes as new types.
 * @property policy default read policy (overridable per call through [ReadOptions]).
 * @property persistence where the value may be kept.
 * @property local this device is the only one that has the value (an outbox, a draft): no server answer brings
 *   it back. In an app with workspaces such an entry stays with the account whatever its namespace, so a move
 *   between workspaces never deletes it, and a value that belongs to one workspace names it itself. A write
 *   made before the account is known waits for it instead of being lost. When another account takes over the
 *   session, the entry is set aside for its own account ([WipeTarget.Account.keepLocal]). User scope only.
 */
public class QuerySpec<T>(
    public val key: CacheKey,
    public val serializer: KSerializer<T>,
    public val schemaHash: String,
    public val policy: ReadPolicy = ReadPolicy.Default,
    public val persistence: Persistence = Persistence.Durable,
    public val local: Boolean = false,
) {
    init {
        require(!local || key.scope == CacheScope.User) { "a local entry belongs to an account: $key" }
    }

    /** Debug form. */
    override fun toString(): String = "QuerySpec($key, policy=$policy, persistence=$persistence)"
}
