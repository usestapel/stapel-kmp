package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.audio.AccountAudioStorage
import stapel.audio.AudioStorage
import stapel.cache.PartitionId
import stapel.cache.StoredEntry
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.internal.ChatSpecs
import stapel.chat.model.OutboxVoice
import stapel.realtime.testing.ServerFrames
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import stapel.wire.CallAccount
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** A voice that waited while an update of the app moved its container. */
@OptIn(ExperimentalCoroutinesApi::class)
class MovedRecordingsTest {
    private fun fresh() = Path(SystemTemporaryDirectory, "chat-moved-${Random.nextLong().toULong()}")

    private fun recordings(container: Path) = Path(container, "Library", "stapel-audio").toString()

    @Test
    fun aVoiceKeptByItsAbsolutePathOrByItsIdIsSentAfterTheMove() = runTest {
        for (absolute in listOf(true, false)) {
            val container = fresh()
            val before = AccountAudioStorage(AudioStorage.files(recordings(container))) { CallAccount(ME) }
            val made = before.create("v.m4a").also { before.write(it, byteArrayOf(1, 2, 3)) }
            val id = if (absolute) Path(recordings(container), "account-$ME", "v.m4a").toString() else made.id
            val entry = """[{"clientMsgId":"waiting","conversationId":"$CONV","body":"","createdAt":"2026-08-24T09:02:00Z","voice":{"path":"$id","fileName":"v.m4a","contentType":"audio/mp4","sizeBytes":3,"durationMs":4200,"waveform":[0.5,1.0]},"accountId":"$ME"}]"""
            val stores = KeptStores()
            stores.open(PartitionId.account(ME)).entries.put(
                StoredEntry(ChatSpecs.outbox.key.storageKey, "chat", entry.encodeToByteArray(), ChatSpecs.outbox.schemaHash, T0.toEpochMilliseconds(), false),
            )
            val moved = fresh().also { SystemFileSystem.atomicMove(container, it) }
            val now = AccountAudioStorage(AudioStorage.files(recordings(moved))) { CallAccount(ME) }
            val uploaded = mutableListOf<List<Byte>>()
            val uploader = MediaUploader { _, file, _ ->
                uploaded += file.open().buffered().use { it.readByteArray() }.toList()
                StapelResult.Ok(StoredMedia("audio/new", "cdn"))
            }

            val fx = Fixture(this, stores = stores, media = uploader, recordings = now).apply { signIn() }
            fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
            fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
            fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(1, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
            val thread = fx.chat.thread(CONV)
            thread.open()
            val socket = fx.server.nextConnection().accept()
            socket.awaitHello()
            socket.push(ServerFrames.welcome(STREAM, 0))
            socket.push(ServerFrames.replayDone(STREAM, 0))
            runCurrent()

            assertEquals(listOf(listOf<Byte>(1, 2, 3)), uploaded, "kept as $id")
            val sent = fx.calls(Ops.SEND).map { it.body as SendMessageRequest }.single()
            assertEquals("audio/new", (sent.attachments!!.single() as JsonObject).getValue("key").jsonPrimitive.content)
            assertEquals(emptyList(), thread.state.value.pending)
            assertEquals(-1, now.length(made), "left on the device")
            thread.close()
        }
    }

    @Test
    fun aVoiceMarkedMissingByAnEarlierVersionCanBeSentByThePersonOnceItsFileIsFound() = runTest {
        for (there in listOf(true, false)) {
            val container = fresh()
            val before = AccountAudioStorage(AudioStorage.files(recordings(container))) { CallAccount(ME) }
            val made = before.create("v.m4a").also { before.write(it, byteArrayOf(1, 2, 3)) }
            val id = Path(recordings(container), "account-$ME", "v.m4a").toString()
            if (!there) before.delete(made)
            val entry = """[{"clientMsgId":"waiting","conversationId":"$CONV","body":"","createdAt":"2026-08-24T09:02:00Z","failure":"voice_file_missing","voice":{"path":"$id","fileName":"v.m4a","contentType":"audio/mp4","sizeBytes":3,"durationMs":4200,"waveform":[0.5,1.0]},"accountId":"$ME"}]"""
            val stores = KeptStores()
            stores.open(PartitionId.account(ME)).entries.put(
                StoredEntry(ChatSpecs.outbox.key.storageKey, "chat", entry.encodeToByteArray(), ChatSpecs.outbox.schemaHash, T0.toEpochMilliseconds(), false),
            )
            val moved = fresh().also { SystemFileSystem.atomicMove(container, it) }
            val now = AccountAudioStorage(AudioStorage.files(recordings(moved))) { CallAccount(ME) }
            var uploads = 0
            val uploader = MediaUploader { _, _, _ ->
                uploads++
                StapelResult.Ok(StoredMedia("audio/new", "cdn"))
            }

            val fx = Fixture(this, stores = stores, media = uploader, recordings = now).apply { signIn() }
            fx.api.on(Ops.GET) { FakeAnswer.Value(conversation()) }
            fx.api.on(Ops.HISTORY) { FakeAnswer.Value(page()) }
            fx.api.on(Ops.SEND) { call -> FakeAnswer.Value(rest(1, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) }
            val thread = fx.chat.thread(CONV)
            thread.open()
            val socket = fx.server.nextConnection().accept()
            socket.awaitHello()
            socket.push(ServerFrames.welcome(STREAM, 0))
            socket.push(ServerFrames.replayDone(STREAM, 0))
            runCurrent()

            val left = thread.state.value.pending.single()
            assertEquals(there, left.canRetry, "file there: $there")
            assertEquals(there, left.failure != OutboxVoice.FILE_MISSING, "file there: $there")
            assertEquals(0, uploads, "nothing is sent by itself")
            assertEquals(0, fx.calls(Ops.SEND).size, "nothing is sent by itself")

            thread.retry(left.clientMsgId)
            runCurrent()
            assertEquals(if (there) 1 else 0, uploads)
            assertEquals(if (there) 1 else 0, fx.calls(Ops.SEND).size)
            assertEquals(if (there) 0 else 1, thread.state.value.pending.size)
            thread.close()
        }
    }
}
