package stapel.network

import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserPageTest {
    @Test
    fun aPageKnowsItsOwnOrigin() {
        assertEquals(locationOrigin(), browserPageOrigin())
    }
}

@JsFun("() => window.location.origin")
private external fun locationOrigin(): String
