package stapel.conventions

import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NamingAndVersionsTest {
    private val root = File("/repo")

    private fun names(path: String) = deriveNames(root, File(root, path), path.substringAfterLast('/'), "stapel")

    @Test
    fun `directory derives artifact and package`() {
        assertEquals(StapelNames("stapel-result", "stapel.result", null), names("substrate/stapel-result"))
        assertEquals(StapelNames("stapel-cache-room", "stapel.cache.room", null), names("substrate/stapel-cache-room"))
        assertEquals(StapelNames("stapel-captcha", "stapel.captcha", null), names("capabilities/stapel-captcha"))
        assertEquals(StapelNames("stapel-auth", "stapel.auth", "auth"), names("bricks/auth/domain"))
        assertEquals(StapelNames("stapel-auth-ui", "stapel.auth.ui", "auth"), names("bricks/auth/ui"))
        assertEquals(StapelNames("stapel-auth-ui-demo", "stapel.auth.ui.demo", "auth"), names("bricks/auth/demo"))
        assertEquals(StapelNames("stapel-auth-biometric", "stapel.auth.biometric", "auth"), names("bricks/auth/adapters/biometric"))
    }

    @Test
    fun `a part of a brick derives its own artifacts and packages`() {
        assertEquals(StapelNames("stapel-shop-seller", "stapel.shop.seller", "shop", "seller"), names("bricks/shop/parts/seller/domain"))
        assertEquals(StapelNames("stapel-shop-seller-ui", "stapel.shop.seller.ui", "shop", "seller"), names("bricks/shop/parts/seller/ui"))
        assertEquals(StapelNames("stapel-shop-seller-ui-demo", "stapel.shop.seller.ui.demo", "shop", "seller"), names("bricks/shop/parts/seller/demo"))
        assertEquals(StapelNames("stapel-shop-gift-cards", "stapel.shop.gift.cards", "shop", "gift-cards"), names("bricks/shop/parts/gift-cards/domain"))
        assertEquals("stapel.shop.seller.ui.di.ShopSellerBrick", brickDescriptor(names("bricks/shop/parts/seller/ui")))
        assertEquals("stapel.shop.ui.di.ShopBrick", brickDescriptor(names("bricks/shop/ui")))
    }

    @Test
    fun `a part's name that collides with the brick's own modules or packages is refused`() {
        for (part in listOf("ui", "demo", "e2e", "testing", "domain", "api", "di", "seller-ui", "ui-kit", "seller-demo")) {
            val e = assertFailsWith<GradleException>(part) { names("bricks/shop/parts/$part/domain") }
            assertContains(e.message.orEmpty(), "bricks/shop/parts/$part: a part's name may not contain")
        }
        for (kind in listOf("room", "gradle-plugin", "jvm", "android", "iosarm64", "iossimulatorarm64", "wasm-js")) {
            for (dir in listOf("bricks/$kind", "bricks/chat-$kind", "bricks/shop/parts/$kind", "bricks/shop/parts/chat-$kind")) {
                assertContains(assertFailsWith<GradleException>(dir) { names("$dir/domain") }.message.orEmpty(), "may not end in '-$kind'")
            }
        }
        assertEquals("stapel-room-service", names("bricks/room-service/domain").artifactId)
        for (part in listOf("room-service", "android-auto", "gradle", "wasm", "showroom")) {
            assertEquals("stapel-shop-$part", names("bricks/shop/parts/$part/domain").artifactId)
        }
        assertContains(assertFailsWith<GradleException> { names("bricks/shop/parts/Seller/domain") }.message.orEmpty(), "kebab-case")
        for (kind in listOf("testing", "e2e", "adapters")) {
            assertContains(assertFailsWith<GradleException> { names("bricks/shop/parts/seller/$kind") }.message.orEmpty(), "outside the layout")
        }
    }

    @Test
    fun `pre-release detection`() {
        listOf("1.11.0-rc02", "0.8.0-RC", "1.13.0-alpha01", "2.5.0-Beta2", "1.0-SNAPSHOT", "6.2.0-M1", "2.4.21-dev-123", "1.0.0-eap")
            .forEach { assertTrue(isPreRelease(it), it) }
        listOf("1.11.0", "2.4.21", "3.6.3", "0.8.0", "18.3.1", "1.12.2", "0.10.16", "4.2.2")
            .forEach { assertFalse(isPreRelease(it), it) }
    }

    @Test
    fun `junit xml counting ignores skipped tests`() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        File(dir, "TEST-a.xml").writeText("""<testsuite name="a" tests="3" skipped="1" failures="0" errors="0">""")
        assertEquals(2, countExecutedTests(dir))
    }
}
