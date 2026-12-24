package stapel.navigation

import stapel.navigation.NavAuthState.Anonymous
import stapel.navigation.NavAuthState.Guest
import stapel.navigation.NavAuthState.Member
import stapel.navigation.NavAuthState.Unresolved
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

private val FEED = DestinationId("feed.home")
private val CHAT = DestinationId("chat.inbox")

private val publicPolicy = NavPolicy(signIn = DestinationId("auth.login"), home = FEED, publicStart = true)

class PublicStartTest {
    private fun start(auth: NavAuthState, policy: NavPolicy = publicPolicy) = initialNavState(testNav, policy, auth)

    private fun NavState.everyRoute(): List<Route> = (tabStacks.values.flatten() + root + overlays).map { it.route }

    @Test
    fun anonymousStartShowsHomeWithThePublicTabsOnly() {
        val state = start(Anonymous)
        assertEquals(listOf(FEED), state.tabs)
        assertEquals(FEED, state.selectedTab)
        assertEquals(listOf<Route>(FeedRoute), state.visibleRoutes())
    }

    @Test
    fun aHomeThatNeedsASessionFallsToTheFirstPublicTab() {
        val state = start(Anonymous, NavPolicy(signIn = DestinationId("auth.login"), home = CHAT, publicStart = true))
        assertEquals(listOf<Route>(FeedRoute), state.visibleRoutes())
    }

    @Test
    fun withNothingPublicToShowTheStartIsSignIn() {
        val nav = resolveNav(listOf(authManifest))
        val state = initialNavState(nav, NavPolicy(signIn = DestinationId("auth.login"), publicStart = true), Anonymous)
        assertEquals(listOf<Route>(LoginRoute), state.visibleRoutes())
    }

    @Test
    fun publicStartIsOffByDefault() {
        val policy = NavPolicy(signIn = DestinationId("auth.login"), home = FEED)
        assertFalse(policy.publicStart)
        assertEquals(listOf<Route>(LoginRoute), start(Anonymous, policy).visibleRoutes())
    }

    @Test
    fun aProtectedTargetRedirectsToSignInAndOpensAfterIt() {
        val refused = reduceNav(start(Anonymous), NavCommand.Push(ThreadRoute("7")), testNav, publicPolicy)
        assertEquals(GuardDecision.SignIn(UnauthenticatedMode.Redirect, listOf(InboxRoute, ThreadRoute("7"))), refused.refused)
        assertEquals(listOf(FeedRoute, LoginRoute), refused.state.visibleRoutes())
        val after = reduceNav(refused.state, NavCommand.AuthChanged(Member), testNav, publicPolicy).state
        assertEquals(listOf(InboxRoute, ThreadRoute("7")), after.visibleRoutes())
        assertNull(after.pendingReturn)
        assertFalse(LoginRoute in after.everyRoute())
    }

    @Test
    fun signingInWithoutATargetStaysWhereTheUserWas() {
        val browsing = reduceAll(start(Anonymous), publicPolicy, NavCommand.Push(ItemRoute("42")), NavCommand.Push(QrRoute("k"))).state
        val after = reduceNav(browsing, NavCommand.AuthChanged(Member), testNav, publicPolicy).state
        assertEquals(FEED, after.selectedTab)
        assertEquals(listOf(FeedRoute, ItemRoute("42"), QrRoute("k")), after.visibleRoutes())
    }

    @Test
    fun signOutReturnsToThePublicHome() {
        val inside = reduceAll(start(Member), publicPolicy, NavCommand.Push(ThreadRoute("1"))).state
        val out = reduceNav(inside, NavCommand.AuthChanged(Anonymous), testNav, publicPolicy).state
        assertEquals(listOf(FEED), out.tabs)
        assertEquals(listOf<Route>(FeedRoute), out.visibleRoutes())
    }

    @Test
    fun resolvingToAnonymousLandsOnThePublicHome() {
        val state = reduceNav(start(Unresolved), NavCommand.AuthChanged(Anonymous), testNav, publicPolicy).state
        assertEquals(listOf<Route>(FeedRoute), state.visibleRoutes())
    }

    @Test
    fun aGuestWhoOpenedSignInFromATabLeavesItAfterSigningIn() {
        val asked = reduceNav(start(Guest), NavCommand.Push(LoginRoute), testNav, publicPolicy).state
        assertEquals(listOf(FeedRoute, LoginRoute), asked.selectedStack.map { it.route })
        val after = reduceNav(asked, NavCommand.AuthChanged(Member), testNav, publicPolicy).state
        assertEquals(listOf<Route>(FeedRoute), after.visibleRoutes())
        assertFalse(LoginRoute in after.everyRoute())
    }

    @Test
    fun anAnonymousUserWhoOpenedSignInFromATabLeavesItAfterSigningIn() {
        val asked = reduceAll(start(Anonymous), publicPolicy, NavCommand.Push(ItemRoute("1")), NavCommand.Push(LoginRoute)).state
        assertEquals(listOf(FeedRoute, ItemRoute("1"), LoginRoute), asked.selectedStack.map { it.route })
        val after = reduceNav(asked, NavCommand.AuthChanged(Member), testNav, publicPolicy).state
        assertEquals(listOf(FeedRoute, ItemRoute("1")), after.visibleRoutes())
        assertFalse(LoginRoute in after.everyRoute())
    }

    @Test
    fun aTabStackHoldingOnlySignInFallsBackToItsRoot() {
        val restored = start(Guest).let { it.copy(tabStacks = mapOf(FEED to listOf(StackEntry("e9", LoginRoute))), nextUid = 10) }
        val after = reduceNav(restored, NavCommand.AuthChanged(Member), testNav, publicPolicy).state
        assertEquals(listOf<Route>(FeedRoute), after.visibleRoutes())
    }
}
