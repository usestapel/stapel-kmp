package stapel.chat.ui

import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.cache.session.CacheSessionBinding
import stapel.chat.StapelChat
import stapel.chat.ui.di.ChatBrick
import stapel.network.SessionMode
import stapel.realtime.RealtimeConfig
import stapel.runtime.PlatformContext
import stapel.session.SessionConfig
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** An app of [brick] and [modules] over fakes. */
internal fun chatApp(brick: ChatBrick, vararg modules: org.koin.core.module.Module) = stapelApp(PlatformContext()) {
    environment(testEnvironment())
    session(SessionConfig(mode = SessionMode.BearerTokens))
    bricks(brick)
    modules(*modules)
    overrides(module {
        single<TokenVault> { InMemoryTokenVault() }
        single<ApiTransport> { FakeApiTransport() }
        single<stapel.session.TokenRefresher> { stapel.session.TokenRefresher { stapel.session.RefreshOutcome.Transient("test") } }
    })
    global(false)
}

/** `ChatBrick()` is the whole chat wiring of an app. */
class ChatBrickTest {
    private fun app(brick: ChatBrick = ChatBrick()) = chatApp(brick)

    @Test
    fun theDescriptorAloneWiresTheDomainNavigationStringsAndErrorTexts() {
        app().use { app ->
            assertNotNull(app.koin.getOrNull<StapelChat>())
            assertNotNull(app.koin.getOrNull<CacheSessionBinding>(), "exactly one cache-session binding (the builder's)")
            assertEquals(listOf(CHAT_UI_ARTIFACT), app.contributions.map { it.manifest.artifact })
            assertEquals(listOf("chat.conversations"), app.contributions.single().manifest.destinations.map { it.id.value })
            assertTrue(app.strings.t(ChatStrings.NavConversations) != ChatStrings.NavConversations.key, "the chat bundle is registered")
            val crop = stapel.image.editor.ImageEditorStrings.Crop
            assertTrue(app.strings.t(crop) != crop.key, "the picture editor's bundle is registered")
        }
    }

    @Test
    fun anAppThatInstallsItsOwnRealtimeClientGetsOnlyTheChatModule() {
        assertEquals(2, ChatBrick(realtime = RealtimeConfig()).modules().size)
        assertEquals(1, ChatBrick(realtime = null).modules().size)
    }

    @Test
    fun theRouteCarriesTheOpenConversationInItsQuery() {
        val nav = stapel.navigation.resolveNav(listOf(chatNavContribution("0") {}.manifest))
        val list = nav.addressOf(ChatRoute())
        val thread = nav.addressOf(ChatRoute("c1"))
        assertEquals(emptyMap(), list?.query)
        assertEquals(mapOf("c" to listOf("c1")), thread?.query)
        assertEquals(mapOf("u" to listOf("u2")), nav.addressOf(ChatRoute(userId = "u2"))?.query)
        assertEquals(mapOf("c" to listOf("c1"), "message" to listOf("m7")), nav.addressOf(ChatRoute("c1", messageId = "m7"))?.query)
    }

    @Test
    fun everyFormOfALinkOpensTheSameDestination() {
        val nav = stapel.navigation.resolveNav(listOf(chatNavContribution("0") {}.manifest))
        val links = stapel.navigation.DeepLinkResolver(nav, stapel.navigation.DeepLinkConfig(setOf("demo"), setOf("demo.example")))
        fun stack(uri: String) = links.resolve(uri)?.stack
        assertEquals<Any?>(listOf(ChatRoute()), stack("demo://app/chat"))
        assertEquals(stack("demo://app/chat?c=c1"), stack("/chat/c1"), "the path of a push")
        assertEquals(stack("https://demo.example/app/chat?c=c1&message=m7"), stack("/chat/c1?message=m7"))
        assertEquals<Any?>(ChatRoute("c1", messageId = "m7"), stack("/chat/c1?message=m7")?.last())
        assertEquals<Any?>(ChatRoute(userId = "u2"), stack("demo://app/chat?u=u2")?.last())
        assertEquals<Any?>(ChatRoute("c1"), stack("demo://app/chat?c=c1&u=u2")?.last(), "a conversation wins over a person")
        assertEquals<Any?>(ChatRoute(), stack("demo://app/chat?message=m7")?.last(), "a message of no conversation is nothing")
    }
}
