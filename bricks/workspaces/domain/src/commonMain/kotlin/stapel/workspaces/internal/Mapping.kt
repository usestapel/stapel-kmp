package stapel.workspaces.internal

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.wire.CacheKey
import stapel.workspaces.api.WorkspacesContract
import stapel.workspaces.api.WorkspacesKeys
import stapel.workspaces.api.model.AccessResponse
import stapel.workspaces.api.model.WorkspaceListResponse
import stapel.workspaces.api.model.WorkspaceResponse
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceList
import stapel.workspaces.model.WorkspaceStanding
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

internal fun WorkspaceResponse.toDomain(): Workspace = Workspace(
    id = id,
    name = name,
    slug = slug,
    role = myRole?.takeIf { it.isNotBlank() },
    capabilities = myCapabilities.orEmpty().toSet(),
    memberCount = memberCount,
    ownerName = ownerDisplayName?.takeIf { it.isNotBlank() },
    createdAt = createdAt,
)

internal fun WorkspaceListResponse.toDomain(): WorkspaceList = WorkspaceList(
    items = workspaces.orEmpty().map { it.toDomain() },
    preferredId = preferredWorkspaceId?.takeIf { it.isNotBlank() },
    defaultId = defaultWorkspaceId?.takeIf { it.isNotBlank() },
    canCreate = canCreateWorkspace == true,
    isGuest = isGuest == true,
)

internal fun AccessResponse.standingIn(workspaceId: String): WorkspaceStanding =
    when (workspaces.orEmpty().firstOrNull { it.workspaceId == workspaceId }?.state) {
        "member" -> WorkspaceStanding.Member
        "suspended" -> WorkspaceStanding.Suspended
        "invited" -> WorkspaceStanding.Invited
        "pending" -> WorkspaceStanding.Pending
        "revoked" -> WorkspaceStanding.Revoked
        "guest" -> WorkspaceStanding.Guest
        else -> WorkspaceStanding.Unknown
    }

/**
 * The read spec of the list: held for 30 days so a start without a network still knows its workspace, and
 * read again at every start. The key names the account: a list another account left in a partition that is
 * still open is never read as this one's.
 */
internal fun listSpec(accountId: String?): QuerySpec<WorkspaceListResponse> {
    val key = WorkspacesKeys.retrieve()
    return QuerySpec(
        CacheKey.of(key.namespace, *key.path.toTypedArray(), scope = key.scope, args = buildJsonObject { put("account", accountId) }),
        WorkspaceListResponse.serializer(),
        WorkspacesContract.SCHEMA_SHA256,
        ReadPolicy.StaleWhileRevalidate(freshFor = 5.seconds, retainFor = 30.days),
        Persistence.Durable,
    )
}
