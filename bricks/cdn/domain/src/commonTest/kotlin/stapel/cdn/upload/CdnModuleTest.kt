package stapel.cdn.upload

import org.koin.dsl.module
import stapel.cdn.di.cdnModule
import stapel.di.stapelKoin
import stapel.image.ImageTranscoder
import stapel.testing.FakeApiTransport
import stapel.wire.ActiveAccount
import stapel.wire.ApiTransport
import stapel.wire.CallAccount
import stapel.wire.MediaUploader
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Koin factory: the flow is the app's MediaUploader, with the app's transcoder when one is bound. */
class CdnModuleTest {
    private val transport = module {
        single<ApiTransport> { FakeApiTransport() }
        single<ActiveAccount> { ActiveAccount { CallAccount("a") } }
    }

    @Test
    fun theFlowIsTheMediaUploaderAndPicksUpTheAppsTranscoder() {
        val codec = CountingTranscoder()
        val app = stapelKoin(listOf(transport, module { single<ImageTranscoder> { codec } }, cdnModule("product")), global = false)
        val uploader = app.koin.get<CdnUploader>()
        assertSame(uploader, app.koin.get<MediaUploader>())
        assertSame(codec, uploader.transcoder)
        app.close()
    }

    @Test
    fun withoutACodecPicturesGoAsPicked() {
        val app = stapelKoin(listOf(transport, cdnModule()), global = false)
        assertTrue(app.koin.get<CdnUploader>().transcoder === ImageTranscoder.Passthrough)
        app.close()
    }
}
