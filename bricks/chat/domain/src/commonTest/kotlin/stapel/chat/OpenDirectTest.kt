package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.chat.api.model.ChatCapabilitiesResponseChatKindsItem
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.CreateConversationRequest
import stapel.chat.api.model.CreateConversationRequestKind
import stapel.chat.api.model.PaginatedConversationResponseList
import stapel.chat.api.model.SubjectResponse
import stapel.chat.people.ChatContact
import stapel.chat.people.ChatPeopleAnswer
import stapel.chat.people.ChatPeopleDirectory
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.DirectOpenEffect
import stapel.chat.presentation.DirectOpenIntent
import stapel.chat.presentation.DirectOpenPresenter
import stapel.chat.presentation.PeoplePickerEffect
import stapel.chat.presentation.PeoplePickerIntent
import stapel.chat.presentation.PeoplePickerPresenter
import stapel.chat.presentation.isDirectRefusal
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class OpenDirectTest {
    private fun Fixture.list(vararg rows: ConversationResponse) =
        api.on(Ops.LIST) { FakeAnswer.Value(PaginatedConversationResponseList(rows.toList(), hasNext = false, hasPrev = false, count = rows.size)) }

    private fun StapelResult<ConversationResponse, *>.id(): String = assertIs<StapelResult.Ok<ConversationResponse>>(this).value.id

    @Test
    fun repeatedAndSimultaneousCallsEndInOneConversation() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        val gate = fx.hold(Ops.CREATE)
        val calls = List(3) { async { fx.chat.openDirect(PEER) } }
        runCurrent()
        gate.complete(Unit)
        assertEquals(setOf(CONV), calls.awaitAll().map { it.id() }.toSet())
        assertEquals(1, fx.calls(Ops.CREATE).size, "one request for all of them")
        val body = fx.calls(Ops.CREATE).single().body as CreateConversationRequest
        assertEquals(CreateConversationRequestKind.Direct, body.kind)
        assertEquals(listOf(PEER), body.participantIds)
        assertEquals(CONV, fx.chat.openDirect(PEER).id(), "and later the same one again")
    }

    @Test
    fun aCallerThatLeavesDoesNotEndTheOpeningForAnother() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        val gate = fx.hold(Ops.CREATE)
        val leaving = launch { fx.chat.openDirect(PEER) }
        val staying = async { fx.chat.openDirect(PEER) }
        runCurrent()
        leaving.cancel()
        gate.complete(Unit)
        assertEquals(CONV, staying.await().id())
        assertEquals(1, fx.calls(Ops.CREATE).size)
    }

    @Test
    fun aHeldConversationIsAnsweredWithoutARequestUnlessItIsAboutASubject() = runTest {
        val fx = Fixture(this).apply { signIn() }
        val about = conversation().copy(id = "c9", subject = SubjectResponse(type = "order", key = "7"))
        fx.list(about)
        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        fx.chat.inbox.conversations.first { it is stapel.result.state.Resource.Ready }
        assertEquals(CONV, fx.chat.openDirect(PEER).id(), "the pair's plain thread, not the one about an order")
        fx.list(conversation(), about)
        fx.chat.inbox.refreshQuietly()
        runCurrent()
        val asked = fx.calls(Ops.CREATE).size
        assertEquals(CONV, fx.chat.openDirect(PEER).id())
        assertEquals(asked, fx.calls(Ops.CREATE).size)
    }

    @Test
    fun aRefusalIsReturnedAndNotRemembered() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        fx.api.on(Ops.CREATE) { refusal("error.403.chat_send_refused", 403) }
        val refused = assertIs<StapelResult.Err<stapel.chat.api.error.ChatApiError>>(fx.chat.openDirect(PEER))
        assertTrue(isDirectRefusal(refused.error))
        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        assertEquals(CONV, fx.chat.openDirect(PEER).id())
    }

    @Test
    fun aLinkToAPersonOpensOrSaysWhyAndRetriesOnlyWhatCanHelp() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        fx.api.on(Ops.CREATE) { FakeAnswer.Failure(TransportFailure.Offline()) }
        val presenter = DirectOpenPresenter(fx.chat, PEER, PresenterContext(backgroundScope))
        val effects = mutableListOf<DirectOpenEffect>()
        backgroundScope.launch { presenter.effects.toList(effects) }
        runCurrent()
        assertTrue(presenter.state.value.canRetry, "offline: asking again can help")
        fx.api.on(Ops.CREATE) { refusal("error.403.chat_send_refused", 403) }
        presenter.dispatch(DirectOpenIntent.Retry)
        runCurrent()
        assertNotNull(presenter.state.value.error)
        assertTrue(!presenter.state.value.canRetry, "a refusal is final")

        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        val second = DirectOpenPresenter(fx.chat, PEER, PresenterContext(backgroundScope))
        backgroundScope.launch { second.effects.toList(effects) }
        runCurrent()
        assertEquals(listOf<DirectOpenEffect>(DirectOpenEffect.Opened(CONV)), effects)
    }

    private val ana = ChatContact(PEER, "Ana")
    private val ben = ChatContact("u3", "Ben")

    @Test
    fun thePickerPagesLeavesTheViewerOutAndOpensTheChosenPerson() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        val asked = mutableListOf<Pair<String, String?>>()
        val presenter = PeoplePickerPresenter(fx.chat, { q, cursor ->
            asked += q to cursor
            if (cursor == null) ChatPeopleAnswer.Page(listOf(ana, ChatContact(ME, "Me")), "p2") else ChatPeopleAnswer.Page(listOf(ana, ben))
        }, PresenterContext(backgroundScope))
        val effects = mutableListOf<PeoplePickerEffect>()
        backgroundScope.launch { presenter.effects.toList(effects) }
        runCurrent()
        assertEquals(listOf(ana), presenter.state.value.people)
        assertTrue(presenter.state.value.hasMore)
        presenter.dispatch(PeoplePickerIntent.LoadMore)
        runCurrent()
        assertEquals(listOf(ana, ben), presenter.state.value.people)
        assertEquals(listOf("" to null, "" to "p2"), asked)
        presenter.dispatch(PeoplePickerIntent.Pick(PEER))
        presenter.dispatch(PeoplePickerIntent.Pick(PEER))
        runCurrent()
        assertEquals(listOf<PeoplePickerEffect>(PeoplePickerEffect.Opened(CONV)), effects)
    }

    @Test
    fun leavingThePickerForgetsThePickWheneverItsAnswerComes() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        fx.api.on(Ops.CREATE) { FakeAnswer.Value(conversation()) }
        val presenter = PeoplePickerPresenter(fx.chat, { _, _ -> ChatPeopleAnswer.Page(listOf(ana)) }, PresenterContext(backgroundScope))
        runCurrent()
        // Left before the answer.
        val gate = fx.hold(Ops.CREATE)
        presenter.dispatch(PeoplePickerIntent.QueryChanged("an"))
        presenter.dispatch(PeoplePickerIntent.Pick(PEER))
        runCurrent()
        assertEquals(PEER, presenter.state.value.opening)
        presenter.dispatch(PeoplePickerIntent.Leave)
        runCurrent()
        assertNull(presenter.state.value.opening)
        assertEquals("", presenter.state.value.query)
        gate.complete(Unit)
        runCurrent()
        // Left after the answer, with nobody there to receive it.
        presenter.dispatch(PeoplePickerIntent.Pick(PEER))
        runCurrent()
        presenter.dispatch(PeoplePickerIntent.Leave)
        runCurrent()
        val effects = mutableListOf<PeoplePickerEffect>()
        backgroundScope.launch { presenter.effects.toList(effects) }
        runCurrent()
        assertEquals(emptyList(), effects)
        presenter.dispatch(PeoplePickerIntent.Pick(PEER))
        runCurrent()
        assertEquals(listOf<PeoplePickerEffect>(PeoplePickerEffect.Opened(CONV)), effects, "a new pick opens")
    }

    @Test
    fun aNewQueryCancelsTheOldOneAndItsLateAnswerIsIgnored() = runTest {
        val fx = Fixture(this).apply { signIn() }
        var cancelled = false
        val late = CompletableDeferred<Unit>()
        val presenter = PeoplePickerPresenter(fx.chat, ChatPeopleDirectory { q, _ ->
            when (q) {
                "a" -> try { awaitCancellation() } finally { cancelled = true }
                "an" -> { withContext(NonCancellable) { late.await() }; ChatPeopleAnswer.Page(listOf(ben)) }
                else -> ChatPeopleAnswer.Page(listOf(ana))
            }
        }, PresenterContext(backgroundScope))
        fun type(text: String) { presenter.dispatch(PeoplePickerIntent.QueryChanged(text)); advanceTimeBy(301.milliseconds); runCurrent() }
        runCurrent()
        type("a")
        type("an")
        assertTrue(cancelled, "the call of the superseded query is cancelled")
        type("ana")
        late.complete(Unit)
        runCurrent()
        assertEquals(listOf(ana), presenter.state.value.people)
        assertTrue(!presenter.state.value.loading)
    }

    @Test
    fun thePickerSaysNoPermissionFailureAndRefusal() = runTest {
        val fx = Fixture(this).apply { signIn(); list() }
        var answer: ChatPeopleAnswer = ChatPeopleAnswer.NoPermission
        val presenter = PeoplePickerPresenter(fx.chat, { _, _ -> answer }, PresenterContext(backgroundScope))
        runCurrent()
        assertTrue(presenter.state.value.noPermission)
        answer = ChatPeopleAnswer.Failed(TransportFailure.Offline())
        presenter.dispatch(PeoplePickerIntent.Retry)
        runCurrent()
        assertNotNull(presenter.state.value.error)
        answer = ChatPeopleAnswer.Page(listOf(ana))
        presenter.dispatch(PeoplePickerIntent.Retry)
        runCurrent()
        assertNull(presenter.state.value.error)
        fx.api.on(Ops.CREATE) { refusal("error.403.chat_send_refused", 403) }
        presenter.dispatch(PeoplePickerIntent.Pick(PEER))
        runCurrent()
        assertTrue(isDirectRefusal(assertNotNull(presenter.state.value.openError)))
        assertNull(presenter.state.value.opening)
    }

    @Test
    fun directConversationsAreOfferedOnlyWhereTheServerHasThem() = runTest {
        for ((kinds, offered) in listOf(
            ChatCapabilitiesResponseChatKindsItem.known to true,
            listOf(ChatCapabilitiesResponseChatKindsItem.Support) to false,
        )) {
            val fx = Fixture(this).apply { signIn(); list() }
            fx.api.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(kinds = kinds)) }
            val presenter = ConversationListPresenter(fx.chat, PresenterContext(backgroundScope))
            runCurrent()
            assertEquals(offered, presenter.state.value.canStartDirect)
        }
    }
}
