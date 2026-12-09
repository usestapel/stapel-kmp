package stapel.config

@JsFun(
    """() => {
        const n = typeof navigator === 'undefined' ? null : navigator;
        if (!n) return '';
        return (n.userAgentData && n.userAgentData.platform) || n.platform || '';
    }""",
)
private external fun navigatorPlatform(): String

/**
 * The browser: [ClientInfo.osName] is the OS the browser reports (`navigator.userAgentData.platform`,
 * else `navigator.platform`, else `Web`). The OS version and the device model are not available without a
 * high-entropy client-hint request (a permission-like prompt in some browsers), so they stay empty.
 */
public actual fun platformClientInfo(appId: String, appVersion: String, build: String): ClientInfo =
    ClientInfo(
        appId = appId,
        appVersion = appVersion,
        build = build,
        platform = ClientPlatform.Web,
        osName = navigatorPlatform().ifBlank { ClientPlatform.Web.hintName },
        osVersion = "",
        deviceModel = null,
    )
