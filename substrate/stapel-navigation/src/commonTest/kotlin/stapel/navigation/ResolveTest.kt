package stapel.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResolveTest {
    @Test
    fun pathsFollowThePlannerRule() {
        val paths = testNav.byId.mapValues { it.value.absolutePath }.mapKeys { it.key.value }
        assertEquals("/login", paths["auth.login"])
        assertEquals("/feed", paths["feed.home"])
        assertEquals("/app/chat", paths["chat.inbox"])
        assertEquals("/app/chat/t/:threadId", paths["chat.thread"])
        assertEquals("/app/settings/security", paths["auth.security"])
        assertEquals("/l/:id", paths["listings.detail"])
        assertEquals("/app/account", paths["account.root"])
        assertEquals("/app/account/privacy", paths["account.privacy"])
        assertEquals(listOf(DestinationId("account.root")), testNav.containerRoots)
    }

    @Test
    fun anOrphanIsDroppedWithANamedReasonNotSilently() {
        val nav = resolveNav(listOf(authManifest)) // no profiles library: auth.security has no parent
        assertNull(nav.byId[DestinationId("auth.security")])
        assertEquals(listOf(DroppedEntry("auth.security", "parent 'profiles.settings' is not installed")), nav.dropped)
    }

    @Test
    fun theOrphanIsKeptWhenItsParentIsInstalled() {
        assertTrue(testNav.dropped.isEmpty(), "dropped: ${testNav.dropped}")
        assertEquals(DestinationId("profiles.settings"), testNav.byId.getValue(DestinationId("auth.security")).parent)
    }

    @Test
    fun anAppRegistersItsOwnIconKeysAndTheManifestStaysAKey() {
        val bolt = NavIcon("bolt")
        val own = NavManifest("app:own", "0", listOf(dest("app.power", "power", HelpRoute.serializer(), PathCodec.constant(HelpRoute), icon = bolt)))
        assertFailsWith<NavContractException> { resolveNav(listOf(own)) }.also {
            assertTrue(it.problems.single().startsWith("app.power: icon 'bolt'"), it.problems.toString())
            assertTrue("NavOverrides(icons" in it.problems.single(), "the refusal names the seam")
        }
        val nav = resolveNav(listOf(own), NavOverrides(icons = setOf(bolt)))
        assertEquals(bolt, nav.byId.getValue(DestinationId("app.power")).icon)
        val both = resolveNav(listOf(authManifest, own), NavOverrides(icons = setOf(bolt)))
        assertEquals(authManifest.destinations.first().icon, both.byId.getValue(DestinationId("auth.login")).icon, "the named set still resolves")
        assertTrue("\"icon\":\"bolt\"" in own.toJson().replace(" ", ""), "the manifest carries the key, as for the named set")
        // Registering a key does not open the vocabulary: another unknown key is still refused.
        val other = NavManifest("app:other", "0", listOf(dest("app.other", "other", LoginRoute.serializer(), PathCodec.constant(LoginRoute), icon = NavIcon("rocket"))))
        assertFailsWith<NavContractException> { resolveNav(listOf(other), NavOverrides(icons = setOf(bolt))) }
    }

    @Test
    fun contractErrorsAreRefusedNotDegraded() {
        val dup = NavManifest("test:dup", "0", listOf(authManifest.destinations.first()))
        assertFailsWith<NavContractException> { resolveNav(listOf(authManifest, dup)) }.also {
            assertTrue(it.problems.single().startsWith("auth.login: declared twice"))
        }
        val badIcon = NavManifest(
            "test:icon", "0",
            listOf(dest("x.bad", "bad", HelpRoute.serializer(), PathCodec.constant(HelpRoute), icon = NavIcon("AppstoreOutlined"))),
        )
        assertFailsWith<NavContractException> { resolveNav(listOf(badIcon)) }.also {
            assertTrue(it.problems.single().startsWith("x.bad: icon 'AppstoreOutlined'"))
        }
        val typo = NavManifest(
            "test:typo", "0",
            listOf(dest("x.kid", "kid", HelpRoute.serializer(), PathCodec.constant(HelpRoute), placement = Placement.Submenu(DestinationId("profiles.setings")))),
        )
        val known = setOf(DestinationId("profiles.settings"))
        assertFailsWith<NavContractException> { resolveNav(listOf(typo), knownIds = known) }.also {
            assertTrue(it.problems.single().startsWith("x.kid: placement.parentId 'profiles.setings'"))
        }
        val sameRouteType = NavManifest(
            "test:route", "0",
            listOf(dest("x.other", "/other", LoginRoute.serializer(), PathCodec.constant(LoginRoute))),
        )
        assertFailsWith<NavContractException> { resolveNav(listOf(authManifest, sameRouteType)) }
    }

    @Test
    fun embedsAreCheckedAndOrphanEmbedsDropped() {
        val pageWithoutScope = NavManifest("t:e", "0", emptyList(), listOf(EmbedSpec(EmbedId("e.a"), SlotId("page.actions"), 1)))
        assertFailsWith<NavContractException> { resolveNav(listOf(pageWithoutScope)) }
        val chromeWithScope = NavManifest(
            "t:e", "0", emptyList(),
            listOf(EmbedSpec(EmbedId("e.b"), SlotId("topbar.end"), 1, scope = DestinationId("chat.inbox"))),
        )
        assertFailsWith<NavContractException> { resolveNav(listOf(chromeWithScope)) }
        val embeds = NavManifest(
            "t:e", "0", emptyList(),
            listOf(
                EmbedSpec(EmbedId("e.menu"), SlotId("topbar.end"), 90, opens = DestinationId("account.root")),
                EmbedSpec(EmbedId("e.ghost"), SlotId("topbar.end"), 10, opens = DestinationId("nobody.here")),
                EmbedSpec(EmbedId("e.web"), SlotId("footer"), 10),
            ),
        )
        val nav = resolveNav(listOf(authManifest, appManifest, embeds))
        assertEquals(listOf("e.ghost", "e.menu"), nav.embeds.map { it.id.value })
        assertEquals(DestinationId("account.root"), nav.embeds.single { it.id.value == "e.menu" }.opens)
        assertEquals(setOf("e.ghost#opens", "e.web"), nav.dropped.map { it.id }.toSet())
    }

    @Test
    fun anEmbedWhoseTargetIsNotInstalledKeepsItsSlotAndLosesOnlyItsOpenAction() {
        // An account menu whose section is not installed still carries sign-out.
        val menu = NavManifest(
            "t:e", "0", emptyList(),
            listOf(EmbedSpec(EmbedId("auth.account_menu"), SlotId("topbar.end"), 90, EmbedSurface.Member, opens = DestinationId("account.root"))),
        )
        val nav = resolveNav(listOf(authManifest, menu))
        val kept = nav.embeds.single()
        assertEquals("auth.account_menu", kept.id.value)
        assertEquals(null, kept.opens)
        assertEquals(EmbedSurface.Member, kept.surface)
        assertEquals("topbar.end", kept.slot.value)
        assertTrue("auth.account_menu#opens" in nav.dropped.map { it.id })
    }

    @Test
    fun childPathsJoinWithExactlyOneSlash() {
        val home = NavManifest(
            "t:g", "0",
            listOf(
                dest("g.home", "", LoginRoute.serializer(), PathCodec.constant(LoginRoute), requiresAuth = false),
                dest("g.catalog", "/c/:catalog", SecurityRoute.serializer(), PathCodec.constant(SecurityRoute), requiresAuth = false, placement = Placement.Submenu(DestinationId("g.home"))),
            ),
        )
        val nav = resolveNav(listOf(home))
        assertEquals("/", nav.byId.getValue(DestinationId("g.home")).absolutePath)
        assertEquals("/c/:catalog", nav.byId.getValue(DestinationId("g.catalog")).absolutePath)
        assertEquals("/gallery/c/:catalog", joinPath("/gallery", "/c/:catalog"))
        assertEquals("/app", joinPath("/app", ""))
        assertEquals("/", joinPath("/", ""))
    }

    @Test
    fun overridesChangeOrderVisibilityAndSurface() {
        val overrides = NavOverrides(
            mapOf(
                DestinationId("profiles.settings") to NavOverride(order = 0),
                DestinationId("feed.home") to NavOverride(menuVisible = false),
                DestinationId("chat.inbox") to NavOverride(surface = Surface.Public, requiresAuth = false),
            ),
        )
        val nav = resolveNav(listOf(authManifest, appManifest), overrides)
        assertEquals(listOf("profiles.settings", "chat.inbox", "account.root"), nav.menuFor(NavAuthState.Member).map { it.id.value })
        assertEquals("/chat", nav.byId.getValue(DestinationId("chat.inbox")).absolutePath, "a public relative top is hoisted")
        assertEquals(listOf("chat.inbox"), nav.menuFor(NavAuthState.Anonymous).map { it.id.value })
    }

    @Test
    fun syntheticStackBuildsAncestorsFromTheTargetsOwnParameters() {
        assertEquals(listOf(InboxRoute, ThreadRoute("9")), testNav.syntheticStack(ThreadRoute("9")))
        assertEquals(listOf(SectionRoute(DestinationId("account.root")), PrivacyRoute), testNav.syntheticStack(PrivacyRoute))
        assertEquals(listOf<Route>(ItemRoute("1")), testNav.syntheticStack(ItemRoute("1")))
    }
}
