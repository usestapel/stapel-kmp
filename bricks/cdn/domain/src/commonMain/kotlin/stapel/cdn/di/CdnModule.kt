package stapel.cdn.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cdn.api.CdnApi
import stapel.cdn.api.CdnApiClient
import stapel.cdn.upload.CdnUploader
import stapel.image.ImageTranscoder
import stapel.wire.ActiveAccount
import stapel.wire.ApiTransport
import stapel.wire.MediaUploader
import stapel.di.requiresSession

/**
 * The media library's Koin module: [CdnApi] on the app's authenticated [ApiTransport], the picture
 * upload flow [CdnUploader], and that flow as the app's [MediaUploader] (what the profiles brick
 * stores avatars through). Pictures are prepared by the app's [ImageTranscoder] when one is bound
 * (`stapel-image-codec`'s `imageCodecModule()`: orient, downscale to Full HD, strip metadata) and
 * sent as picked otherwise. Install it with `stapelApp { modules(cdnModule()) }`. Needs
 * `networkModule()`.
 *
 * @param imageType the asset type [stapel.wire.MediaPurpose.Image] uploads are stored as (null = the
 *   deployment's default upload type).
 */
public fun cdnModule(imageType: String? = null): Module = module {
    single<CdnApi> { CdnApiClient(get<ApiTransport>()) }
    requiresSession("stapel-cdn")
    single { CdnUploader(get(), getOrNull<ImageTranscoder>() ?: ImageTranscoder.Passthrough, imageType, account = getOrNull<ActiveAccount>()) }
    single<MediaUploader> { get<CdnUploader>() }
}
