package stapel.cache

/**
 * Name of a storage partition: [App] for public data that survives logout, one partition per
 * account, and, in an app with workspaces ([WorkspacePartitions]), one per account and workspace. An
 * account partition is named `u-` plus the first 16 hex digits of the SHA-256 of the account id, a
 * workspace's adds `-w-` and the same digest of the workspace id, so no id appears in a file path. What an
 * account left unsent when another one took over is kept beside them under the account's name and `-held`.
 *
 * @property name the directory-safe partition name (`app`, `u-<16 hex>`, `u-<16 hex>-w-<16 hex>` or
 *   `u-<16 hex>-held`).
 */
public class PartitionId private constructor(public val name: String) {
    /** `true` for a partition of an account's data, a workspace's included. */
    public val isAccount: Boolean get() = name != APP_NAME

    /** `true` for a partition of one workspace of an account. */
    public val isWorkspace: Boolean get() = WORKSPACE_MARK in name

    /** `true` for the `local` entries an account left behind ([WipeTarget.Account.keepLocal]). */
    public val isHeld: Boolean get() = name.endsWith(HELD_MARK)

    /** Whether this is [accountId]'s partition, one of that account's workspaces' or what it left behind. */
    internal fun belongsTo(accountId: String): Boolean =
        account(accountId).name.let { name == it || name == it + HELD_MARK || name.startsWith(it + WORKSPACE_MARK) }

    /** Equal when the names are equal. */
    override fun equals(other: Any?): Boolean = other is PartitionId && other.name == name

    /** Hash of [name]. */
    override fun hashCode(): Int = name.hashCode()

    /** Debug form `PartitionId(<name>)`. */
    override fun toString(): String = "PartitionId($name)"

    /** Constructors of partition names. */
    public companion object {
        private const val APP_NAME = "app"
        private const val WORKSPACE_MARK = "-w-"
        private const val HELD_MARK = "-held"
        private val ACCOUNT_NAME = Regex("u-[0-9a-f]{16}($WORKSPACE_MARK[0-9a-f]{16}|$HELD_MARK)?")

        private fun digest(id: String): String = Sha256.hex(id.encodeToByteArray()).take(16)

        /** The application partition: public data, kept on logout. */
        public val App: PartitionId = PartitionId(APP_NAME)

        /** The partition of [accountId]. */
        public fun account(accountId: String): PartitionId {
            require(accountId.isNotEmpty()) { "accountId must not be empty" }
            return PartitionId("u-" + digest(accountId))
        }

        /** The partition of [workspaceId] as [accountId] sees it. */
        public fun workspace(accountId: String, workspaceId: String): PartitionId {
            require(workspaceId.isNotEmpty()) { "workspaceId must not be empty" }
            return PartitionId(account(accountId).name + WORKSPACE_MARK + digest(workspaceId))
        }

        /** Where the `local` entries of [accountId] wait while another account is signed in. */
        public fun held(accountId: String): PartitionId = heldOf(account(accountId))

        /** [held] of the account whose own partition is [account]: storage names partitions, never accounts. */
        internal fun heldOf(account: PartitionId): PartitionId = PartitionId(account.name + HELD_MARK)

        /** Parses a name produced by [name]; `null` for anything else (foreign directories are ignored). */
        public fun parse(name: String): PartitionId? = when {
            name == APP_NAME -> App
            ACCOUNT_NAME.matches(name) -> PartitionId(name)
            else -> null
        }
    }
}
