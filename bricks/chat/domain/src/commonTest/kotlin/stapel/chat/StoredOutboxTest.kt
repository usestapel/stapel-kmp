package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.cache.PartitionId
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.StoredEntry
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.internal.ChatSpecs
import stapel.chat.internal.ContractSpecs
import stapel.chat.internal.StoredOutbox
import stapel.chat.model.OutboxEntry
import stapel.chat.thread.ChatThread
import stapel.realtime.testing.ServerFrames
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The mark and the key under which the versions in use stored the outbox, written out: they are data on devices. */
private const val MARK = "1136d50ab60076ef9953cb4556fc2ec2444b750eb445407987221ea2cff6b916:chat-store-1"
private const val KEY = "chat\u001Foutbox\u001F"

private const val TEXT = """{"clientMsgId":"old-text","conversationId":"c1","body":"written before the update","createdAt":"2026-08-24T09:00:00Z","attempts":2,"retryAt":"2026-08-24T09:00:10Z","accountId":"u1"}"""
private const val FILE = """{"clientMsgId":"old-file","conversationId":"c1","body":"see the file","replyTo":"m1","attachments":[{"key":"file/abc","type":"file"}],"createdAt":"2026-08-24T09:01:00Z","accountId":"u1","workspaceId":"w1"}"""
private const val VOICE = """{"clientMsgId":"old-voice","conversationId":"c1","body":"","createdAt":"2026-08-24T09:02:00Z","voice":{"path":"kept/v.m4a","fileName":"v.m4a","contentType":"audio/mp4","sizeBytes":3,"durationMs":4200,"waveform":[0.5,1.0]},"accountId":"u1"}"""

private class Recordings : MediaUploader {
    val uploads = mutableListOf<MediaPurpose>()

    override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> {
        uploads += purpose
        return StapelResult.Ok(StoredMedia("audio/new", "cdn"))
    }
}

/** What waits in the outbox of a device outlives an update of the app, whatever the update changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class StoredOutboxTest {
    private suspend fun stored(payload: String, account: String = ME): KeptStores = KeptStores().also {
        it.open(PartitionId.account(account)).entries.put(StoredEntry(KEY, "chat", payload.encodeToByteArray(), MARK, T0.toEpochMilliseconds(), false))
    }

    private suspend fun TestScope.open(stores: KeptStores, uploader: MediaUploader? = null, recordings: AudioStorage? = null): Pair<Fixture, ChatThread> {
        val fx = Fixture(this, stores = stores, media = uploader, recordings = recordings).apply { signIn() }
        fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
        fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        var seq = 0
        fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(++seq, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
        val thread = fx.chat.thread(CONV)
        thread.open()
        val socket = fx.server.nextConnection().accept()
        socket.awaitHello()
        socket.push(ServerFrames.welcome(STREAM, 0))
        socket.push(ServerFrames.replayDone(STREAM, 0))
        runCurrent()
        return fx to thread
    }

    private fun Fixture.sent() = calls(Ops.SEND).map { it.body as SendMessageRequest }

    @Test
    fun aTextAFileAndAVoiceOfTheVersionsInUseGoOutOnceUnderTheirIds() = runTest {
        assertEquals(KEY, ChatSpecs.outbox.key.storageKey)
        val recordings = AudioStorage.memory("kept")
        recordings.write(AudioHandle("kept/v.m4a"), byteArrayOf(1, 2, 3))
        val uploader = Recordings()
        val (fx, thread) = open(stored("[$TEXT,$FILE,$VOICE]"), uploader, recordings)
        val sent = fx.sent()
        assertEquals(listOf<String?>("old-text", "old-file", "old-voice"), sent.map { it.clientMsgId }, "each once, in order")
        assertEquals(listOf<String?>("written before the update", "see the file", ""), sent.map { it.body })
        assertEquals("m1", sent[1].replyTo)
        assertEquals("file/abc", (sent[1].attachments!!.single() as JsonObject).getValue("key").jsonPrimitive.content)
        assertEquals("audio/new", (sent[2].attachments!!.single() as JsonObject).getValue("key").jsonPrimitive.content)
        assertEquals(listOf(MediaPurpose.Audio), uploader.uploads)
        assertEquals(emptyList(), thread.state.value.pending)
        thread.close()
    }

    @Test
    fun theStoredFormIsStillTheOneTheVersionsInUseWrote() {
        val stored = "[$TEXT,$FILE,$VOICE]"
        assertEquals(stored, WireJson.encodeToString(StoredOutbox, WireJson.decodeFromString(StoredOutbox, stored)))
    }

    @Test
    fun aNewContractDropsServerDataAndNeverTheOutbox() = runTest {
        val next = ContractSpecs("the digest of the next contract")
        assertEquals(MARK, ChatSpecs.outbox.schemaHash)
        assertNotEquals(ChatSpecs.capabilities.schemaHash, next.capabilities.schemaHash)
        assertNotEquals(ChatSpecs.thread(CONV).schemaHash, next.thread(CONV).schemaHash)
        assertNotEquals(ChatSpecs.conversations.schemaHash, next.conversations.schemaHash)
        val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = backgroundScope, clock = kotlin.time.Clock.System, storeFactory = stored("[$TEXT]")))
        cache.setAccount(ME)
        assertEquals(listOf("old-text"), cache.peek(next.outbox)?.data?.map { it.clientMsgId })
    }

    @Test
    fun anEntryThatCannotBeReadIsKeptAsNotSentAndTheOthersGo() = runTest {
        val unreadable = """{"clientMsgId":"odd","conversationId":"c1","body":"my words","attachments":"not a list","createdAt":"2026-08-24T09:00:30Z","accountId":"u1"}"""
        val stores = stored("[$unreadable,$TEXT]")
        stores.open(PartitionId.account(ME)).entries.put(StoredEntry("chat\u001Fother\u001F", "chat", "1".encodeToByteArray(), "h", 1, false))
        val (fx, thread) = open(stores)
        assertEquals(listOf<String?>("old-text"), fx.sent().map { it.clientMsgId })
        val left = thread.state.value.pending.single()
        assertEquals("my words", left.body)
        assertEquals(OutboxEntry.UNREADABLE, left.failure)
        assertFalse(left.canRetry)
        thread.retry(left.clientMsgId)
        runCurrent()
        assertEquals(1, fx.sent().size, "what is left of it is never sent by itself")
        assertTrue(stores.open(PartitionId.account(ME)).entries.get("chat\u001Fother\u001F") != null, "nothing else in the store is touched")
        thread.discard(left.clientMsgId)
        assertEquals(emptyList(), thread.state.value.pending)
        thread.close()
    }

    @Test
    fun anotherAccountsMessagesStayItsOwn() = runTest {
        val stores = stored("[${TEXT.replace("\"u1\"", "\"u9\"")}]", account = "u9")
        val (fx, thread) = open(stores)
        assertEquals(emptyList(), thread.state.value.pending)
        assertEquals(emptyList(), fx.sent())
        assertEquals(MARK, stores.open(PartitionId.account("u9")).entries.get(KEY)?.schemaHash, "still there for its account")
        thread.close()
    }

    @Test
    fun anEntryStoredWithoutItsMakerIsTheAccountsWhoseStorageItIsIn() {
        val read = WireJson.decodeFromString(StoredOutbox, "[${TEXT.replace(",\"accountId\":\"u1\"", "")}]").single()
        assertNull(read.accountId)
        assertNull(read.failure)
    }
}
