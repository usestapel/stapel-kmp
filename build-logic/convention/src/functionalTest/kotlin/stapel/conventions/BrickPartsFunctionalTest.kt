package stapel.conventions

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Parts of a brick in fixture builds whose modules the repository's own settings script discovers. */
class BrickPartsFunctionalTest {
    private fun domain(deps: String = "") = substrate(deps, plugin = "stapel.brick-domain")
    private fun ui(deps: String = "") = substrate(deps, plugin = "stapel.brick-ui")

    private fun shop(name: String) = FixtureBuild(name).discovered()
        .module("bricks/shop/domain", domain())
        .module("bricks/shop/ui", ui())

    @Test
    fun `a part builds on its brick's main modules and passes the direction gate`() {
        val fx = shop("brick-part")
            .module("bricks/shop/parts/seller/domain", domain())
            .module("bricks/shop/parts/seller/ui", ui("implementation(projects.stapelShopUi)"))
            .module("bricks/shop/parts/seller/demo", "plugins { id(\"stapel.brick-demo\") }")
            .file("bricks/shop/domain/src/commonMain/kotlin/stapel/shop/A.kt", "package stapel.shop\n/** A. */\npublic class A")
            .file("bricks/shop/ui/src/commonMain/kotlin/stapel/shop/ui/B.kt", "package stapel.shop.ui\n/** B. */\npublic fun b(): Int = 1")
            .file("bricks/shop/parts/seller/domain/src/commonMain/kotlin/stapel/shop/seller/C.kt", "package stapel.shop.seller\n/** C. */\npublic class C(public val a: stapel.shop.A)")
            .file(
                "bricks/shop/parts/seller/ui/src/commonMain/kotlin/stapel/shop/seller/ui/D.kt",
                "package stapel.shop.seller.ui\n/** D. */\npublic fun d(): stapel.shop.seller.C { check(stapel.shop.ui.b() == 1); return stapel.shop.seller.C(stapel.shop.A()) }",
            )
            .file("bricks/shop/parts/seller/demo/src/commonMain/kotlin/stapel/shop/seller/ui/demo/E.kt", "package stapel.shop.seller.ui.demo\nfun e() = stapel.shop.seller.ui.d()")
        fx.succeeds(":stapel-shop-seller-ui-demo:compileKotlinJvm", "checkDependencyDirection", "checkPackageRoot")
    }

    @Test
    fun `the brick's contract is generated in the main domain only`() {
        val planned = shop("brick-part-codegen")
            .module("tools/codegen/cli", "plugins { id(\"stapel.jvm-tool\") }")
            .module("bricks/shop/parts/seller/domain", domain())
            .succeeds("stapelGenerateCheck", "--dry-run").output
        assertContains(planned, ":stapel-shop:stapelGenerateCheck SKIPPED")
        assertFalse(":stapel-shop-seller:stapelGenerateCheck" in planned, "the part registers the generator")
    }

    @Test
    fun `each forbidden edge of a part fails the direction gate`() {
        val r = shop("brick-part-edges")
            .module("bricks/shop/adapters/push", substrate("implementation(projects.stapelShopSeller)", plugin = "stapel.brick-adapter"))
            .module("bricks/shop/ui", ui("implementation(projects.stapelShopSellerUi)"))
            .module("bricks/shop/parts/seller/domain", domain())
            .module("bricks/shop/parts/seller/ui", ui())
            .module("bricks/shop/parts/returns/domain", domain("implementation(projects.stapelShopSeller)"))
            .module("bricks/shop/parts/returns/ui", ui("implementation(projects.stapelChatUi)\nimplementation(projects.stapelShopSeller)"))
            .module("bricks/chat/domain", domain("implementation(projects.stapelShop)"))
            .module("bricks/chat/ui", ui())
            .fails("checkDependencyDirection", "--continue")
        assertContains(r.output, "stapel-shop-push -> stapel-shop-seller via commonMainImplementation: a brick's main modules never depend on its part 'seller'")
        assertContains(r.output, "stapel-shop-ui -> stapel-shop-seller-ui via commonMainImplementation: a brick's main modules never depend on its part 'seller'")
        assertContains(r.output, "stapel-shop-returns -> stapel-shop-seller via commonMainImplementation: the part 'returns' never depends on another part ('seller')")
        assertContains(r.output, "stapel-shop-returns-ui -> stapel-shop-seller via commonMainImplementation: the part 'returns' never depends on another part ('seller')")
        assertContains(r.output, "stapel-shop-returns-ui -> stapel-chat-ui via commonMainImplementation: a brick never depends on another brick, and neither does its part 'returns' (D6)")
        assertContains(r.output, "stapel-chat (BRICK_DOMAIN) -> stapel-shop (BRICK_DOMAIN) via commonMainImplementation: forbidden by the layer table")
        assertFalse("stapel-shop-seller ->" in r.output || "stapel-shop-seller-ui ->" in r.output, "the part's automatic edges are allowed")
    }

    @Test
    fun `a part's directory whose module name is taken stops the settings`() {
        val fx = shop("brick-part-clash")
            .module("bricks/shop/adapters/seller", substrate(plugin = "stapel.brick-adapter"))
            .module("bricks/shop/parts/seller/domain", domain())
        assertContains(fx.fails("help").output, "bricks/shop/parts/seller/domain and bricks/shop/adapters/seller both derive the module name :stapel-shop-seller")
        val other = shop("brick-part-clash-brick")
            .module("bricks/shop/parts/seller/domain", domain())
            .module("bricks/shop-seller/domain", domain())
        assertContains(other.fails("help").output, "bricks/shop-seller/domain and bricks/shop/parts/seller/domain both derive the module name :stapel-shop-seller")
    }

    @Test
    fun `a part module of an unknown kind stops the settings`() {
        val kind = shop("brick-part-kind").file("bricks/shop/parts/seller/e2e/build.gradle.kts", "")
        assertContains(kind.fails("help").output, "bricks/shop/parts/seller/e2e: a part has only domain, ui, demo modules")
    }

    @Test
    fun `a part's domain without its brick's main domain is refused`() {
        val domainless = FixtureBuild("brick-part-alone-domain").discovered()
            .module("bricks/shop/parts/seller/domain", domain())
            .fails("help")
        assertContains(domainless.output, "is the part 'seller' of the brick 'shop', which has no main module stapel-shop (bricks/shop/domain)")
    }

    @Test
    fun `a part's ui without its brick's main ui is refused`() {
        val r = FixtureBuild("brick-part-alone").discovered()
            .module("bricks/shop/domain", domain())
            .module("bricks/shop/parts/seller/ui", ui())
            .fails("help")
        assertContains(r.output, "is the part 'seller' of the brick 'shop', which has no main module stapel-shop-ui")
    }

    @Test
    fun `a part of domain only is refused when its brick has no main ui`() {
        val r = FixtureBuild("brick-part-no-ui").discovered()
            .module("bricks/shop/domain", domain())
            .module("bricks/shop/parts/seller/domain", domain())
            .fails("help")
        assertContains(r.output, "is the part 'seller' of the brick 'shop', which has no main module stapel-shop-ui (bricks/shop/ui)")
    }

    @Test
    fun `the registry keeps both uis and a part's destination may not clash with the main ui`() {
        fun nav(id: String, path: String) =
            """{"id":"$id","labelKey":"$id","icon":"home","path":"$path","level":"top","parentId":null,"menuVisibleDefault":true,"requiresAuth":true,"surface":"member","order":1}"""
        fun manifest(artifact: String, vararg destinations: String) =
            """{"artifact":"io.github.usestapel:$artifact","destinations":[${destinations.joinToString(",")}],"embeds":[]}"""
        val catalog = nav("shop.catalog", "shop")
        val offers = nav("shop.my_offers", "offers")
        val fx = shop("brick-part-registry")
            .module("bricks/shop/parts/seller/domain", domain())
            .module("bricks/shop/parts/seller/ui", ui())
            .file("gradle/composition/pin.json", """{"files":{}}""")
            .file("gradle/composition/composition-registry.json", """{"icons":["home"],"slots":[],"bricks":{"shop":{"nav":[$catalog,$offers],"embeds":[]}}}""")
            .file("bricks/shop/ui/nav-manifest.json", manifest("stapel-shop-ui", catalog))
            .file("bricks/shop/parts/seller/ui/nav-manifest.json", manifest("stapel-shop-seller-ui", offers))
        val exported = fx.succeeds("checkNavParity", "exportKmpRegistry").output
        assertContains(exported, "checkNavParity (:stapel-shop-seller-ui:checkNavParity): not compared: the registry has no platforms.kmp.parts.seller")
        assertFalse("checkNavParity (:stapel-shop-ui:checkNavParity): not compared" in exported, "the main ui is no part")
        val (main, part) = fx.dir.resolve("kmp-registry.json").readText().substringAfter("\"bricks\": {")
            .replace(Regex("\\s"), "").split("\"parts\":{\"seller\":{").also { assertEquals(2, it.size, it.toString()) }
        assertContains(main, "\"ui\":\"stapel-shop-ui\"")
        assertContains(main, "\"entries\":[\"shop.catalog\"]")
        assertContains(part, "\"domain\":\"stapel-shop-seller\",\"ui\":\"stapel-shop-seller-ui\"")
        assertContains(part, "\"class\":\"stapel.shop.seller.ui.di.ShopSellerBrick\"")
        assertContains(part, "\"entries\":[\"shop.my_offers\"]")

        fx.file("bricks/shop/parts/seller/ui/nav-manifest.json", manifest("stapel-shop-seller-ui", offers, catalog))
        val r = fx.fails("checkNavParity", "--continue")
        assertContains(r.output, "checkNavParity (:stapel-shop-seller-ui:checkNavParity) failed")
        assertContains(r.output, "destination 'shop.catalog' is already declared by stapel-shop-ui")
        assertFalse("checkNavParity (:stapel-shop-ui:checkNavParity) failed" in r.output, "the main ui is not blamed")
    }
}
