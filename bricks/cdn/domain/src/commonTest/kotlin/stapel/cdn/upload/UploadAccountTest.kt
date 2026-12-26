package stapel.cdn.upload

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.cdn.api.CdnApi
import stapel.cdn.api.CdnApiClient
import stapel.cdn.api.model.ImageUploadResponse
import stapel.cdn.media.CdnMediaUploader
import stapel.config.ClientInfo
import stapel.config.ClientPlatform
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.network.NetworkDependencies
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCaller
import stapel.network.SessionCredential
import stapel.network.StapelTransport
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.testing.FakeTransport
import stapel.testing.SequentialIdGenerator
import stapel.testing.TestClock
import stapel.wire.ActiveAccount
import stapel.wire.CallAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The app's session as the network sees it; another account can take over at any moment. */
internal class SwitchingSession(var account: String?) : RequestAuthenticator {
    private var generation = 1L

    val active: ActiveAccount = ActiveAccount { account?.let(::CallAccount) }

    fun become(other: String?) {
        account = other
        generation++
    }

    override suspend fun accessToken(): String? = null

    override suspend fun credential(): SessionCredential? = account?.let { SessionCredential.Bearer("token-$it", generation, it) }

    override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession

    override fun caller(): SessionCaller? = null
}

/** Uploads built by hand over the real request pipeline: whose credential the bytes went under. */
@OptIn(ExperimentalCoroutinesApi::class)
class UploadAccountTest {
    private val wire = FakeTransport()
    private val session = SwitchingSession("a")
    private val api = CdnApiClient(
        StapelTransport(
            NetworkDependencies(
                environment = StapelEnvironment.single(
                    "test", "https://api.example.com/", Posture.Prototype,
                    ClientInfo("com.example.app", "1.0.0", "1", ClientPlatform.Android, "Android", "15", "Pixel", "0.0.0"),
                ),
                clock = TestClock(Instant.fromEpochSeconds(1_800_000_000)),
                ids = SequentialIdGenerator(),
            ),
            authenticator = session,
            transport = wire,
        ),
    )

    private fun accept() = wire.enqueue(201, WireJson.encodeToString(ImageUploadResponse.serializer(), UploadKit.uploaded()))

    private fun sentAs(): List<String?> = wire.requests.map { it.header("Authorization") }

    @Test
    fun aPicturePickedByOneAccountIsNeverSentAsTheNext() = runTest {
        val uploader = CdnUploader(api, session.active, dedup = false)
        val queue = UploadQueue(uploader, UploadTarget.Image("product"), backgroundScope, parallelism = 1)
        val job = uploader.job(UploadTarget.Image("product"), UploadKit.source(name = "a.jpg"))
        wire.enqueueFailure(TransportFailure.ConnectionFailed(), requestSent = true)
        val (id) = queue.add(listOf(UploadKit.source(name = "b.jpg")))
        runCurrent()
        session.become("b")
        accept()
        job.run()
        accept()
        queue.retry(id)
        runCurrent()
        assertEquals(listOf<String?>("Bearer token-a"), sentAs(), "picked by a, uploaded as b")
        // A's session expired, and A is back: the same item goes, still as A.
        session.become(null)
        queue.retry(id)
        runCurrent()
        assertEquals(1, sentAs().size, "sent while nobody is signed in")
        session.become("a")
        accept()
        assertTrue(queue.retry(id), "its picker is back and cannot send it")
        runCurrent()
        assertEquals(listOf<String?>("Bearer token-a", "Bearer token-a"), sentAs())
        assertIs<UploadPhase.Done>(queue.items.value.single().phase)
    }

    /** The coroutine that runs a job does not make it its own: the picker is who it was made for. */
    @Test
    fun aJobStaysItsPickersInsideAnotherAccountsCall() = runTest {
        val job = CdnUploader(api, session.active, dedup = false).job(UploadTarget.Image("product"), UploadKit.source())
        session.become("b")
        accept()
        withContext(CallAccount("b")) { job.run() }
        assertEquals(emptyList(), sentAs(), "picked by a, uploaded as b")
    }

    @Test
    fun aPictureTakenWhileNobodyWasSignedInIsNobodys() = runTest {
        session.become(null)
        val uploader = CdnUploader(api, session.active, dedup = false)
        val queue = UploadQueue(uploader, UploadTarget.Image("product"), backgroundScope)
        val (id) = queue.add(listOf(UploadKit.source()))
        val bare = CdnMediaUploader(api, session.active)
        val refused = listOf(uploader.upload(MediaPurpose.Image, UploadKit.file(), onProgress = null), uploader.upload(MediaPurpose.Audio, UploadKit.file(), onProgress = null), bare.upload(MediaPurpose.Image, UploadKit.file(), onProgress = null))
        for (answer in refused) assertIs<TransportFailure.Unauthenticated>(assertIs<StapelResult.Err<StapelError>>(answer).error)
        session.become("b")
        accept()
        assertFalse(queue.retry(id))
        runCurrent()
        assertEquals(UploadPhase.Failed(UploadFailure.NoAccount), queue.items.value.single().phase)
        assertEquals(emptyList(), sentAs())
    }

    // MODULE.md, "A second asset type, prepared bytes".
    @Test
    fun aSecondAssetTypeAndPreparedBytesNeedNoUploaderOfTheHosts() = runTest {
        val types = mutableListOf<String?>()
        val seen = object : CdnApi by api {
            override suspend fun uploadImage(file: FilePart, type: String?, onProgress: ((sent: Long, total: Long?) -> Unit)?) =
                api.uploadImage(file, type, onProgress).also { types += type }
        }
        val transcoder = CountingTranscoder()
        val uploader = CdnUploader(seen, session.active, transcoder, imageType = "product", dedup = false)
        val file = UploadKit.file()
        repeat(3) { accept() }
        // recipe:begin
        // Another type through the bound MediaUploader:
        uploader.upload(MediaPurpose.image("receipt"), file, onProgress = null)
        // Bytes prepared earlier, perhaps before a restart: keep the picker's id beside them.
        val picker = session.active.current()!!.id
        val stored = uploader.uploadPrepared(CallAccount(picker), UploadTarget.Image("receipt"), file)
        // recipe:end
        assertEquals(1, transcoder.prepares, "prepared bytes go as they are")
        val again = uploader.uploadPrepared(CallAccount(picker), UploadTarget.Image("receipt"), file)
        assertEquals(stored, again, "the same bytes are one reference")
        CdnMediaUploader(seen, session.active, imageType = "product").let { bare ->
            accept()
            bare.upload(MediaPurpose.image("receipt"), file, onProgress = null)
            accept()
            bare.upload(MediaPurpose.Image, file, onProgress = null)
        }
        assertEquals(listOf<String?>("receipt", "receipt", "receipt", "receipt", "product"), types)
        val before = sentAs().size
        session.become("b")
        accept()
        assertIs<StapelResult.Err<StapelError>>(uploader.uploadPrepared(CallAccount(picker), UploadTarget.Image("receipt"), file))
        assertEquals(before, sentAs().size, "prepared by a, uploaded as b")
    }
}
