package stapel.conventions

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parts of a brick (`bricks/<brick>/parts/<part>`): the edges they may have, their registry entry and their navigation names. */
class BrickPartsTest {
    private val domain = EdgeEnd("stapel-shop", StapelFamily.BRICK_DOMAIN, "shop")
    private val ui = EdgeEnd("stapel-shop-ui", StapelFamily.BRICK_UI, "shop")
    private val adapter = EdgeEnd("stapel-shop-push", StapelFamily.BRICK_ADAPTER, "shop")
    private val testing = EdgeEnd("stapel-shop-testing", StapelFamily.BRICK_TESTING, "shop")
    private val seller = EdgeEnd("stapel-shop-seller", StapelFamily.BRICK_DOMAIN, "shop", "seller")
    private val sellerUi = EdgeEnd("stapel-shop-seller-ui", StapelFamily.BRICK_UI, "shop", "seller")
    private val sellerDemo = EdgeEnd("stapel-shop-seller-ui-demo", StapelFamily.DEMO, "shop", "seller")
    private val returns = EdgeEnd("stapel-shop-returns", StapelFamily.BRICK_DOMAIN, "shop", "returns")
    private val returnsUi = EdgeEnd("stapel-shop-returns-ui", StapelFamily.BRICK_UI, "shop", "returns")
    private val chat = EdgeEnd("stapel-chat", StapelFamily.BRICK_DOMAIN, "chat")
    private val chatUi = EdgeEnd("stapel-chat-ui", StapelFamily.BRICK_UI, "chat")
    private val chatBot = EdgeEnd("stapel-chat-bot", StapelFamily.BRICK_DOMAIN, "chat", "bot")

    private fun edge(from: EdgeEnd, to: EdgeEnd) = projectEdgeError(from, to, "commonMainApi")

    @Test
    fun `a part may use its brick's main modules and its ui its own domain`() {
        val substrate = EdgeEnd("stapel-result", StapelFamily.SUBSTRATE)
        listOf(
            seller to domain, sellerUi to seller, sellerUi to domain, sellerUi to ui,
            seller to substrate, sellerUi to EdgeEnd("stapel-ui", StapelFamily.SUBSTRATE_UI),
            sellerDemo to sellerUi, sellerDemo to ui, sellerDemo to chatUi, ui to domain, adapter to domain, testing to ui,
        ).forEach { (from, to) -> assertNull(edge(from, to), "${from.name} -> ${to.name}") }
    }

    @Test
    fun `a brick's main modules never depend on a part`() {
        for (main in listOf(domain, ui, adapter, testing)) for (part in listOf(seller, sellerUi)) {
            assertContains(assertNotNull(edge(main, part), "${main.name} -> ${part.name}"), "a brick's main modules never depend on its part 'seller'")
        }
    }

    @Test
    fun `a part never depends on another part`() {
        for ((from, to) in listOf(returns to seller, returnsUi to seller, returnsUi to sellerUi)) {
            assertContains(assertNotNull(edge(from, to), "${from.name} -> ${to.name}"), "the part 'returns' never depends on another part ('seller')")
        }
    }

    @Test
    fun `a part never depends on another brick or on its parts`() {
        for ((from, to) in listOf(seller to chat, sellerUi to chat, sellerUi to chatUi, seller to chatBot)) {
            assertContains(assertNotNull(edge(from, to), "${from.name} -> ${to.name}"), "and neither does its part 'seller' (D6)")
        }
    }

    @Test
    fun `outside parts domain to domain and ui to ui stay forbidden and a part's domain takes no ui`() {
        for ((from, to) in listOf(domain to chat, ui to chatUi, domain to chatBot, ui to EdgeEnd("stapel-chat-bot-ui", StapelFamily.BRICK_UI, "chat", "bot"))) {
            assertContains(assertNotNull(edge(from, to), "${from.name} -> ${to.name}"), "forbidden by the layer table")
        }
        assertContains(assertNotNull(edge(ui, chat)), "a brick never depends on another brick (D6)")
        for (to in listOf(ui, sellerUi)) assertContains(assertNotNull(edge(seller, to), to.name), "forbidden by the layer table")
        assertContains(assertNotNull(edge(sellerUi, adapter)), "forbidden by the layer table")
    }

    private fun destination(id: String, path: String = id, parentId: String? = null, surface: String? = "member", aliases: List<String> = emptyList()) =
        mapOf(
            "id" to id, "path" to path, "parentId" to parentId, "surface" to surface, "requiresAuth" to true, "aliases" to aliases,
            "presentation" to "screen", "requires" to emptyList<String>(),
        )

    private fun manifest(artifact: String, destinations: List<Map<String, Any?>>, embeds: List<String> = emptyList(), axes: List<Any>? = null) =
        linkedMapOf<String, Any?>("artifact" to "g:$artifact").apply {
            if (axes != null) put("axes", axes)
            put("destinations", destinations)
            put("embeds", embeds.map { mapOf("id" to it) })
        }

    private fun rows(dir: File, manifests: Map<String, Map<String, Any?>>): (String) -> String = { module ->
        val (artifact, family, brick, descriptor) = module.split(' ').let { it + List(4 - it.size) { "" } }
        val file = File(dir, "$artifact.json")
        manifests[artifact]?.let { file.writeText(JsonOutput.toJson(it)) }
        "$artifact|$family|$brick|$descriptor|${descriptor.isNotEmpty()}|${file.path}||true"
    }

    @Suppress("UNCHECKED_CAST")
    private fun bricks(json: String) = (JsonSlurper().parseText(json) as Map<String, Any?>)["bricks"] as Map<String, Map<String, Any?>>

    private val mainRows = listOf("stapel-shop brick-domain shop", "stapel-shop-ui brick-ui shop stapel.shop.ui.di.ShopBrick")
    private val partRows = listOf("stapel-shop-seller brick-domain shop/seller", "stapel-shop-seller-ui brick-ui shop/seller stapel.shop.seller.ui.di.ShopSellerBrick")

    @Test
    fun `a brick with a part keeps both uis in the registry`(@TempDir dir: File) {
        val row = rows(
            dir,
            mapOf(
                "stapel-shop-ui" to manifest("stapel-shop-ui", listOf(destination("shop.catalog"))),
                "stapel-shop-seller-ui" to manifest("stapel-shop-seller-ui", listOf(destination("shop.my_offers")), listOf("shop.sell_button")),
            ),
        )
        val without = kmpRegistryJson(mainRows.map(row), "1", "g", emptySet())
        // Both row orders: neither UI may overwrite the other.
        for (modules in listOf(mainRows + partRows, partRows + mainRows)) {
            val json = kmpRegistryJson(modules.map(row), "1", "g", emptySet())
            val shop = bricks(json).getValue("shop")
            assertEquals("stapel-shop-ui", shop["ui"])
            assertEquals(listOf("shop.catalog"), shop["entries"])
            assertEquals(bricks(without).getValue("shop"), shop - "parts", "the main entry is what it is without the part")
            assertEquals(
                mapOf(
                    "seller" to mapOf(
                        "part" to "seller",
                        "domain" to "stapel-shop-seller",
                        "ui" to "stapel-shop-seller-ui",
                        "descriptor" to mapOf(
                            "class" to "stapel.shop.seller.ui.di.ShopSellerBrick",
                            "call" to "stapel.shop.seller.ui.di.ShopSellerBrick()",
                            "present" to true,
                        ),
                        "entries" to listOf("shop.my_offers"),
                        "embeds" to listOf("shop.sell_button"),
                        "presentation" to mapOf("shop.my_offers" to "screen"),
                        "requires" to mapOf("shop.my_offers" to emptyList<String>()),
                    ),
                ),
                shop["parts"],
            )
        }
    }

    @Test
    fun `a brick without parts or axes has exactly the fields it had`(@TempDir dir: File) {
        val row = rows(dir, mapOf("stapel-shop-ui" to manifest("stapel-shop-ui", listOf(destination("shop.catalog")))))
        val json = kmpRegistryJson(mainRows.map(row), "1", "g", emptySet())
        val expected = """
          |    "shop": {
          |      "brick": "shop",
          |      "domain": "stapel-shop",
          |      "ui": "stapel-shop-ui",
          |      "testing": null,
          |      "descriptor": {
          |        "class": "stapel.shop.ui.di.ShopBrick",
          |        "call": "stapel.shop.ui.di.ShopBrick()",
          |        "present": true
          |      },
          |      "entries": [
          |        "shop.catalog"
          |      ],
          |      "embeds": [],
          |      "presentation": {
          |        "shop.catalog": "screen"
          |      },
          |      "requires": {
          |        "shop.catalog": []
          |      }
          |    }
          |  }
          |}
        """.trimMargin()
        assertContains(json, expected)
    }

    @Test
    fun `a brick's axes reach the registry and only a brick that has some has the field`(@TempDir dir: File) {
        val axes = listOf(mapOf("name" to "sendVoice", "default" to true))
        val row = rows(
            dir,
            mapOf(
                "stapel-shop-ui" to manifest("stapel-shop-ui", listOf(destination("shop.catalog")), axes = axes),
                "stapel-shop-seller-ui" to manifest("stapel-shop-seller-ui", listOf(destination("shop.my_offers"))),
            ),
        )
        val shop = bricks(kmpRegistryJson((mainRows + partRows).map(row), "1", "g", emptySet())).getValue("shop")
        assertEquals(axes, shop["axes"])
        @Suppress("UNCHECKED_CAST")
        val part = (shop["parts"] as Map<String, Map<String, Any?>>).getValue("seller")
        assertFalse("axes" in part, part.toString())
    }

    @Test
    fun `a part may not take a destination, a path or an embed its brick already has`() {
        val main = manifest("stapel-shop-ui", listOf(destination("shop.catalog", "shop"), destination("shop.orders", "orders", "account.root")), listOf("shop.badge"))
        assertEquals(emptyList(), navClashes(manifest("stapel-shop-seller-ui", listOf(destination("shop.my_offers", "orders"))), listOf(main)))
        assertEquals(
            listOf(
                "destination 'shop.catalog' is already declared by stapel-shop-ui: a destination lives in one module of the brick",
                "destination 'shop.my_orders': path 'orders' matches the same links as the path 'orders' of 'shop.orders' in stapel-shop-ui",
                "embed 'shop.badge' is already declared by stapel-shop-ui: an embed lives in one module of the brick",
            ),
            navClashes(
                manifest("stapel-shop-seller-ui", listOf(destination("shop.catalog", "sell"), destination("shop.my_orders", "orders", "account.root")), listOf("shop.badge")),
                listOf(main),
            ),
        )
    }

    private fun clashes(mine: Map<String, Any?>, main: Map<String, Any?>) =
        navClashes(manifest("stapel-shop-seller-ui", listOf(mine)), listOf(manifest("stapel-shop-ui", listOf(main))))

    @Test
    fun `an absolute path clashes whatever the surface and a relative one only in its area`() {
        assertEquals(
            listOf("destination 'shop.offer': path '/new' matches the same links as the path '/new' of 'shop.create' in stapel-shop-ui"),
            clashes(destination("shop.offer", "/new", surface = null), destination("shop.create", "/new")),
        )
        assertEquals(1, clashes(destination("shop.offer", "new", surface = null), destination("shop.create", "new")).size, "a signed-in entry is a member one")
        assertEquals(1, clashes(destination("shop.offer", "/new"), destination("shop.create", "new", surface = "public")).size, "a public top sits at the root")
        assertEquals(emptyList(), clashes(destination("shop.offer", "/new"), destination("shop.create", "new")))
        assertEquals(emptyList(), clashes(destination("shop.offer", "new", "account.root"), destination("shop.create", "new")))
    }

    @Test
    fun `a parameter's name does not hide a clash`() {
        assertEquals(
            listOf("destination 'shop.offer': path '/x/:slug' matches the same links as the path '/x/:id' of 'shop.item' in stapel-shop-ui"),
            clashes(destination("shop.offer", "/x/:slug"), destination("shop.item", "/x/:id")),
        )
        assertEquals(emptyList(), clashes(destination("shop.offer", "/x/new"), destination("shop.item", "/x/:id")))
        assertEquals(emptyList(), clashes(destination("shop.offer", "/x"), destination("shop.item", "/x/:id")))
    }

    @Test
    fun `an alias clashes with an alias and with a path`() {
        val main = destination("shop.item", "/x/:id", aliases = listOf("/i/:id"))
        assertEquals(
            listOf("destination 'shop.offer': alias '/i/:offer' matches the same links as the alias '/i/:id' of 'shop.item' in stapel-shop-ui"),
            clashes(destination("shop.offer", "offers", aliases = listOf("/i/:offer")), main),
        )
        assertEquals(
            listOf("destination 'shop.offer': path '/i/:slug' matches the same links as the alias '/i/:id' of 'shop.item' in stapel-shop-ui"),
            clashes(destination("shop.offer", "/i/:slug"), main),
        )
        assertEquals(emptyList(), clashes(destination("shop.offer", "offers", aliases = listOf("/o/:offer")), main))
    }

    @Test
    fun `a child clashes with what its parent's path and its own spell`() {
        val account = mapOf("id" to "account.root", "path" to "account", "surface" to "member", "requiresAuth" to true)
        val top = destination("shop.offer", "account/x")
        val child = destination("shop.item", "x", "account.root")
        fun with(known: List<Map<String, Any?>>) =
            navClashes(manifest("stapel-shop-seller-ui", listOf(top)), listOf(manifest("stapel-shop-ui", listOf(child))), known)
        assertEquals(listOf("destination 'shop.offer': path 'account/x' matches the same links as the path 'x' of 'shop.item' in stapel-shop-ui"), with(listOf(account)))
        assertEquals(emptyList(), with(emptyList()), "a parent nobody declares stands for itself")

        val shop = listOf(destination("shop.root", "s", surface = "public"), destination("shop.item", "y", "shop.root"))
        assertEquals(
            listOf("destination 'shop.offer': path '/s/y' matches the same links as the path 'y' of 'shop.item' in stapel-shop-ui"),
            navClashes(manifest("stapel-shop-seller-ui", listOf(destination("shop.offer", "/s/y"))), listOf(manifest("stapel-shop-ui", shop))),
        )
        val absolute = listOf(destination("shop.root", "/s"), destination("shop.item", "y", "shop.root"))
        assertEquals(
            emptyList(),
            navClashes(manifest("stapel-shop-seller-ui", listOf(destination("shop.offer", "/s/y"))), listOf(manifest("stapel-shop-ui", absolute))),
            "children of an absolute path get no route",
        )
    }

    @Test
    fun `two destinations of one manifest may not answer the same links`() {
        fun own(vararg destinations: Map<String, Any?>) = navClashes(manifest("stapel-shop-ui", destinations.toList()), emptyList())
        assertEquals(
            listOf("destination 'shop.offer': path '/x/:slug' matches the same links as the path '/x/:id' of 'shop.item' in stapel-shop-ui"),
            own(destination("shop.item", "/x/:id"), destination("shop.offer", "/x/:slug")),
        )
        assertEquals(
            listOf("destination 'shop.item': alias '/x/:slug' matches the same links as the path '/x/:id' of 'shop.item' in stapel-shop-ui"),
            own(destination("shop.item", "/x/:id", aliases = listOf("/x/:slug"))),
        )
        assertEquals(emptyList(), own(destination("shop.item", "/x/:id"), destination("shop.offer", "/x")))
    }

    @Test
    fun `no brick of the repository has a clash`() {
        val root = File(System.getProperty("stapel.repoRoot"))
        @Suppress("UNCHECKED_CAST")
        fun json(file: File) = JsonSlurper().parse(file) as Map<String, Any?>
        val known = registryDestinations(json(File(root, "gradle/composition/composition-registry.json")))
        assertTrue(known.any { it["id"] == "account.root" }, "the container roots are read")
        val manifests = File(root, "bricks").listFiles().orEmpty().map { File(it, "ui/nav-manifest.json") }.filter { it.isFile }
        assertTrue(manifests.size >= 7, manifests.toString())
        for (file in manifests) assertEquals(emptyList(), navClashes(json(file), emptyList(), known), file.path)
    }

    @Test
    fun `a part the composition registry does not pair is named`() {
        fun registry(kmp: Map<String, Any?>?) = mapOf("bricks" to mapOf("shop" to if (kmp == null) emptyMap() else mapOf("platforms" to mapOf("kmp" to kmp))))
        val line = "the registry has no platforms.kmp.parts.seller"
        assertEquals(line, unpairedPart(registry(null), "shop", "seller"))
        assertEquals(line, unpairedPart(registry(mapOf("ui" to "stapel-shop-ui")), "shop", "seller"))
        assertEquals(line, unpairedPart(registry(mapOf("parts" to mapOf("returns" to emptyMap<String, Any?>()))), "shop", "seller"))
        assertNull(unpairedPart(registry(mapOf("parts" to mapOf("seller" to emptyMap<String, Any?>()))), "shop", "seller"))
        assertNull(unpairedPart(registry(null), "shop", ""), "a main ui")
    }

    @Test
    fun `a part is held to its own kmp block of the composition registry`() {
        val pair = mapOf("ui" to "stapel-shop-ui", "entries" to listOf("shop.catalog"), "embeds" to emptyList<String>())
        fun entry(parts: Map<String, Any?>?) = mapOf("platforms" to mapOf("kmp" to if (parts == null) pair else pair + ("parts" to parts)))
        val main = manifest("stapel-shop-ui", listOf(destination("shop.catalog")))
        val part = manifest("stapel-shop-seller-ui", listOf(destination("shop.my_offers")))
        assertEquals(emptyList(), kmpPlatformErrors(entry(null), main))
        assertEquals(emptyList(), kmpPlatformErrors(entry(null), part, "seller"), "a part the registry does not pair yet")
        val seller = mapOf("ui" to "stapel-shop-seller-ui", "entries" to listOf("shop.my_offers", "shop.payouts"), "embeds" to emptyList<String>())
        assertEquals(emptyList(), kmpPlatformErrors(entry(mapOf("seller" to seller)), main))
        assertEquals(
            listOf("platforms.kmp.parts.seller.entries lists 'shop.payouts', which the library does not export"),
            kmpPlatformErrors(entry(mapOf("seller" to seller)), part, "seller"),
        )
    }
}
