package stapel.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@JsFun("() => (navigator.userAgentData && navigator.userAgentData.platform) || navigator.platform || ''")
private external fun reportedPlatform(): String

class BrowserClientInfoTest {
    @Test
    fun theBrowserIsTheWebPlatformAndNamesItsOs() {
        val info = platformClientInfo("com.example.app", "1.2", "7")
        assertEquals(ClientPlatform.Web, info.platform)
        assertEquals(reportedPlatform().ifBlank { "Web" }, info.osName)
        assertTrue(info.osName.isNotBlank())
        assertEquals("", info.osVersion)
        assertNull(info.deviceModel)
        assertTrue(info.userAgent.startsWith("com.example.app/1.2 (${info.osName} )"), info.userAgent)
    }
}
