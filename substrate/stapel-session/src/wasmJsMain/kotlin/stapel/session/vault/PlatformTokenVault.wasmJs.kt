package stapel.session.vault

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * The browser has no token vault: any storage a page can read (`localStorage`, IndexedDB, a readable cookie)
 * is readable by every script of the origin. The web session lives in the backend's httpOnly cookies
 * (`SessionMode.HttpOnlyCookies`, the web default), which never touches a vault. This vault holds nothing:
 * [TokenVault.read] answers [VaultRead.Empty] and [TokenVault.write] throws [UnsupportedOperationException],
 * so a graph that forces `SessionMode.BearerTokens` on the web without a [TokenVault] of its own fails every sign-in
 * (`SessionState.Unauthenticated(SessionEnd.StorageLost)` and an error in the log), and keeps the pair nowhere, page
 * memory included.
 */
public actual fun platformTokenVault(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    config: TokenVaultConfig,
): TokenVault = NoBrowserTokenVault

internal object NoBrowserTokenVault : TokenVault {
    override suspend fun read(): VaultRead = VaultRead.Empty

    override suspend fun write(session: StoredSession): Unit =
        throw UnsupportedOperationException(WEB_SESSION_UNSUPPORTED)

    override suspend fun clear() = Unit
}

internal const val WEB_SESSION_UNSUPPORTED: String =
    "stapel-session keeps no tokens in a browser: script-readable storage would expose them to every script of " +
        "the origin. Use SessionMode.HttpOnlyCookies (the web default), where the backend's httpOnly cookies carry the session"
