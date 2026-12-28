package stapel.chat.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import stapel.chat.model.SendRefusal
import stapel.chat.people.ChatContact
import stapel.chat.people.ChatPeopleAnswer
import stapel.chat.people.ChatPeopleDirectory
import stapel.navigation.DeepLinkConfig
import stapel.navigation.ExternalUris
import stapel.navigation.NavAuthState
import stapel.navigation.WidthClass
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.ServerFrames
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.testing.FakeAnswer
import stapel.ui.StapelIconIds
import stapel.runtime.Untracked
import stapel.ui.skin.IconButtonSpec
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val CREATE = "chat_api_v1_conversations_create"

/** Starting and opening direct conversations, through the real navigation host and presenters. */
@OptIn(ExperimentalTestApi::class)
class DirectChatTest {
    private var host: ChatHost? = null
    private val links = DeepLinkConfig(schemes = setOf("demo"), hosts = setOf("demo.example"))
    private val directory = ChatPeopleDirectory { query, _ ->
        ChatPeopleAnswer.Page(listOf(ChatContact("u-bo", "Bo Berg"), ChatContact(ANA, "Ana Lima")).filter { it.name.contains(query, ignoreCase = true) })
    }

    @AfterTest
    fun tearDown() {
        host?.close()
    }

    private fun ComposeUiTest.host(directory: ChatPeopleDirectory? = null, slots: ChatThreadSlots = ChatThreadSlots(), signIn: Boolean = false) =
        ChatHost(this, directory = directory, slots = slots, signIn = signIn).also { host = it }

    private fun refusal(code: String, status: Int) = FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

    private val refused = refusal(SendRefusal.REST_SEND_REFUSED, 403)

    private fun ChatHost.creates() = api.calls.count { it.first == CREATE }

    @Test
    fun choosingAPersonOpensTheirThreadAndBackReturnsToTheList() = runComposeUiTest {
        val h = host(directory).also { it.start() }
        h.tap(ChatTestTags.NEW_MESSAGE)
        awaitUntil(5_000) { h.exists(ChatTestTags.person("u-bo")) }
        assertFalse(h.exists(ChatTestTags.LIST), "the picker is in the list's place")
        h.node(ChatTestTags.PEOPLE_SEARCH).performTextInput("bo")
        awaitUntil(5_000) { !h.exists(ChatTestTags.person(ANA)) }
        h.tap(ChatTestTags.person("u-bo"))
        h.awaitThread("c2")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
        h.systemBack()
        h.node(ChatTestTags.LIST).assertIsDisplayed()
    }

    @Test
    fun backLeavesThePickerForTheList() = runComposeUiTest {
        val h = host(directory).also { it.start() }
        h.tap(ChatTestTags.NEW_MESSAGE)
        awaitUntil(5_000) { h.exists(ChatTestTags.person("u-bo")) }
        h.systemBack()
        h.node(ChatTestTags.LIST).assertIsDisplayed()
        assertEquals(listOf<Any>(ChatRoute()), h.routes())
    }

    @Test
    fun aPickLeftByBackOpensNothingThenOrWhenThePickerIsOpenedAgain() = runComposeUiTest {
        val stranger = ChatPeopleDirectory { _, _ -> ChatPeopleAnswer.Page(listOf(ChatContact("u-new", "Nia New"))) }
        val h = host(stranger)
        val gate = CompletableDeferred<Unit>()
        h.holds[CREATE] = gate
        h.start()
        h.tap(ChatTestTags.NEW_MESSAGE)
        h.tap(ChatTestTags.person("u-new"))
        h.systemBack()
        awaitUntil(5_000) { h.exists(ChatTestTags.LIST) }
        gate.complete(Unit)
        awaitUntil(5_000) { h.creates() == 1 }
        waitForIdle()
        assertEquals(listOf<Any>(ChatRoute()), h.routes())
        h.tap(ChatTestTags.NEW_MESSAGE)
        awaitUntil(5_000) { h.exists(ChatTestTags.person("u-new")) }
        waitForIdle()
        assertEquals(listOf<Any>(ChatRoute()), h.routes(), "nobody was chosen this time")
        h.tap(ChatTestTags.person("u-new"))
        h.awaitThread("c2")
    }

    @Test
    fun aRefusedPersonGetsTheNeutralLineAndThePickerStays() = runComposeUiTest {
        val stranger = ChatPeopleDirectory { _, _ -> ChatPeopleAnswer.Page(listOf(ChatContact("u-new", "Nia New"))) }
        val h = host(stranger)
        h.api.on(CREATE) { refused }
        h.start()
        h.tap(ChatTestTags.NEW_MESSAGE)
        h.tap(ChatTestTags.person("u-new"))
        awaitUntil(5_000) { h.exists(ChatTestTags.DIRECT_REFUSED) }
        assertTrue(h.showsText("This conversation can't be started."))
        assertTrue(h.exists(ChatTestTags.person("u-new")))
        assertEquals(listOf<Any>(ChatRoute()), h.routes())
    }

    @Test
    fun withoutADirectoryTheListOffersNoNewMessage() = runComposeUiTest {
        val h = host().also { it.start() }
        awaitUntil(5_000) { h.api.calls.any { it.first == "chat_api_v1_capabilities_retrieve" } }
        waitForIdle()
        assertFalse(h.exists(ChatTestTags.NEW_MESSAGE))
    }

    @Test
    fun aLinkToAPersonOpensTheirThreadInItsPlace() = runComposeUiTest {
        val h = host().also { it.start(links) }
        ExternalUris.offer("demo://app/chat?u=u-new")
        h.awaitThread("c2")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes(), "the thread replaced the opening screen")
        assertEquals(1, h.creates())
        h.systemBack()
        h.node(ChatTestTags.LIST).assertIsDisplayed()
        assertEquals(1, h.creates(), "back does not open it again")
    }

    @Test
    fun aLinkToAPersonWhoCannotBeWrittenToSaysSoWithoutARetry() = runComposeUiTest {
        val h = host()
        h.api.on(CREATE) { refused }
        h.start(links)
        ExternalUris.offer("demo://app/chat?u=u-new")
        awaitUntil(5_000) { h.exists(ChatTestTags.DIRECT_REFUSED) }
        assertFalse(h.showsText("Retry"))
        h.systemBack()
        h.node(ChatTestTags.LIST).assertIsDisplayed()
    }

    /** A link to a person, answered while a dialog covers its opening screen. */
    private suspend fun ComposeUiTest.answeredUnderADialog(width: WidthClass): ChatHost {
        val h = host(signIn = true)
        h.width = width
        val gate = CompletableDeferred<Unit>()
        h.holds[CREATE] = gate
        h.start(links)
        ExternalUris.offer("demo://app/chat?u=u-new")
        awaitUntil(5_000) { h.routes().size == 2 }
        waitForIdle()
        runOnIdle { h.navigator.navigate(TestDialogRoute) }
        gate.complete(Unit)
        awaitUntil(5_000) { h.creates() == 1 }
        waitForIdle()
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute(userId = "u-new"), TestDialogRoute), h.routes(), "nothing is replaced behind the dialog")
        return h
    }

    private suspend fun ComposeUiTest.opensOnceTheDialogCloses(width: WidthClass) {
        val h = answeredUnderADialog(width)
        runOnIdle { h.navigator.back() }
        h.awaitThread("c2")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
        runOnIdle { h.navigator.back() }
        waitForIdle()
        assertEquals(listOf<Any>(ChatRoute()), h.routes(), "opened once")
        assertEquals(1, h.creates())
    }

    @Test
    fun aLinkAnsweredUnderADialogOpensItsThreadOnceTheDialogCloses() = runComposeUiTest { opensOnceTheDialogCloses(WidthClass.Phone) }

    @Test
    fun inTwoPanesALinkAnsweredUnderADialogOpensItsThreadOnceTheDialogCloses() = runComposeUiTest { opensOnceTheDialogCloses(WidthClass.Tablet) }

    @Test
    fun aLinkAnsweredUnderADialogOpensNothingOverTheScreenThePersonMovedTo() = runComposeUiTest {
        val h = answeredUnderADialog(WidthClass.Phone)
        runOnIdle {
            h.navigator.back()
            h.navigator.back()
            h.navigator.navigate(ChatRoute("c3"))
        }
        h.awaitThread("c3")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c3")), h.routes())
    }

    private suspend fun ComposeUiTest.pickAnsweredUnderADialog(width: WidthClass) {
        val stranger = ChatPeopleDirectory { _, _ -> ChatPeopleAnswer.Page(listOf(ChatContact("u-new", "Nia New"))) }
        val h = host(stranger, signIn = true)
        h.width = width
        val gate = CompletableDeferred<Unit>()
        h.holds[CREATE] = gate
        h.start()
        h.tap(ChatTestTags.NEW_MESSAGE)
        h.tap(ChatTestTags.person("u-new"))
        runOnIdle { h.navigator.navigate(TestDialogRoute) }
        gate.complete(Unit)
        awaitUntil(5_000) { h.creates() == 1 }
        waitForIdle()
        assertEquals(listOf<Any>(ChatRoute(), TestDialogRoute), h.routes())
        runOnIdle { h.navigator.back() }
        h.awaitThread("c2")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
        assertEquals(1, h.creates())
    }

    @Test
    fun aPickAnsweredUnderADialogOpensOnceTheDialogCloses() = runComposeUiTest { pickAnsweredUnderADialog(WidthClass.Phone) }

    @Test
    fun inTwoPanesAPickAnsweredUnderADialogOpensOnceTheDialogCloses() = runComposeUiTest { pickAnsweredUnderADialog(WidthClass.Tablet) }

    @Test
    fun thePathOfAPushOpensTheThreadAtItsMessage() = runComposeUiTest {
        val h = host().also { it.start(links) }
        ExternalUris.offer("/chat/c2?message=c2-m8")
        awaitUntil(10_000) { h.exists(ChatTestTags.bubble("c2-m8")) }
        assertFalse(h.exists(ChatTestTags.bubble("c2-m40")), "scrolled up to the linked message")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2", messageId = "c2-m8")), h.routes())
    }

    @Test
    fun aLinkThatStartsTheAppOpensItsThread() = runComposeUiTest {
        ExternalUris.offer("demo://app/chat?c=c2")
        val h = host().also { it.start(links, awaitTag = ChatTestTags.THREAD) }
        h.awaitThread("c2")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
    }

    @Test
    fun aLinkToAPersonWaitsForSignInAndThenOpens() = runComposeUiTest {
        ExternalUris.offer("demo://app/chat?u=u-new")
        val h = host(signIn = true)
        h.member.value = NavAuthState.Anonymous
        h.start(links, awaitTag = "login")
        waitForIdle()
        assertEquals(0, h.creates(), "nothing is asked without a session")
        h.member.value = NavAuthState.Member
        h.awaitThread("c2")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
    }

    @Test
    fun theAppsHeaderActionsGetTheConversation() = runComposeUiTest {
        val asked = mutableListOf<String>()
        val slots = ChatThreadSlots(headerActions = { conversation ->
            listOfNotNull(conversation?.let { c -> IconButtonSpec(StapelIconIds.Search, "Search", { asked += c.id }, testTag = "app.search", event = Untracked("a test")) })
        })
        val h = host(slots = slots).also { it.start() }
        h.open("c2")
        h.tap("app.search")
        assertEquals(listOf("c2"), asked)
    }

    @Test
    fun anEditTheServerFindsTooLateShowsItsTextAndKeepsTheEdit() = runComposeUiTest {
        val h = host()
        h.api.on("chat_api_v1_conversations_messages_partial_update") { refusal("error.400.chat_not_editable", 400) }
        h.start()
        h.open("c2")
        h.node(ChatTestTags.bubble("c2-m35")).performTouchInput { longClick() }
        h.tap(ChatTestTags.MENU_EDIT)
        h.tap(ChatTestTags.SEND)
        awaitUntil(5_000) { h.showsText("This message can no longer be edited") }
        assertTrue(h.exists(ChatTestTags.EDIT_STRIP))
    }

    /** The `viewing` frames sent since the last look. */
    private fun FakeConnection.viewing(): List<Boolean> =
        generateSequence { pendingFrame() }.filter { it.type == "viewing" }.map { it.payload.getValue("active").jsonPrimitive.boolean }.toList()

    @Test
    fun onlyTheThreadOnTopIsAnnouncedAsViewed() = runComposeUiTest {
        val h = host().also { it.start() }
        h.width = WidthClass.Phone
        h.open("c2")
        // The list has a socket of its own.
        var c = h.server.nextConnection()
        while ("/ws/chat/c2" !in c.request.url) c = h.server.nextConnection()
        c.accept()
        c.awaitHello()
        c.push(ServerFrames.welcome("chat:conv:c2", 40))
        c.push(ServerFrames.replayDone("chat:conv:c2", 40))
        val seen = mutableListOf<Boolean>()
        suspend fun step(n: Int, done: () -> Boolean) = try { awaitUntil(5_000, done) } catch (e: AssertionError) {
            throw AssertionError("step $n seen=$seen", e)
        }
        step(1) { seen += c.viewing(); seen.isNotEmpty() }
        assertEquals(true, seen.first())
        h.focused = false
        step(2) { seen += c.viewing(); !seen.last() }
        h.focused = true
        step(3) { seen += c.viewing(); seen.last() }
        // Another thread over it: composed or not, the lower one is not what the person sees.
        runOnIdle { h.navigator.navigate(ChatRoute("c3")) }
        step(4) { seen += c.viewing(); !seen.last() }
        assertEquals(2, seen.count { !it }, "released once by the focus and once by the thread on top")
    }
}
