package stapel.chat.ui

import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.cache.session.CacheSessionBinding
import stapel.chat.StapelChat
import stapel.chat.ui.di.ChatBrick
import stapel.realtime.RealtimeConfig
import stapel.runtime.PlatformContext
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `ChatBrick()` is the whole chat wiring of an app. */
class ChatBrickTest {
    private fun app(brick: ChatBrick = ChatBrick()) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(brick)
        overrides(module {
            single<TokenVault> { InMemoryTokenVault() }
            single<ApiTransport> { FakeApiTransport() }
            single<stapel.session.TokenRefresher> { stapel.session.TokenRefresher { stapel.session.RefreshOutcome.Transient("test") } }
        })
        global(false)
    }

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
    }
}
