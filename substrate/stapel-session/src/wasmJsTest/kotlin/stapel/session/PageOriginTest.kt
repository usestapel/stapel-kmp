package stapel.session

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PageOriginTest {
    @Test
    fun theOriginIsSchemeHostAndPortOnly() {
        val origin = assertNotNull(pageOrigin())
        assertTrue(Regex("https?://[^/?#]+").matches(origin), origin)
    }
}
