package stapel.session.vault

import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * The browser has no token vault: any storage a page can read (`localStorage`, IndexedDB, a readable cookie)
 * is readable by every script of the origin, so the web session will live in httpOnly cookies the page
 * never sees, which is a different session shape, not a vault. Until that exists this vault holds nothing:
 * [TokenVault.read] answers [VaultRead.Empty] and [TokenVault.write] throws [UnsupportedOperationException],
 * so a sign-in on the web fails loudly instead of leaving tokens where scripts can read them.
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
        "the origin, and the httpOnly-cookie web session is not implemented yet"
