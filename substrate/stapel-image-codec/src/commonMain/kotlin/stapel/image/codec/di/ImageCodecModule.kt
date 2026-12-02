package stapel.image.codec.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.image.ImageTranscoder
import stapel.image.codec.PlatformImageTranscoder
import stapel.runtime.StapelDispatchers

/**
 * The codec's Koin module: [PlatformImageTranscoder] on the app's `StapelDispatchers.io` as the
 * [ImageTranscoder] (what `stapel-cdn` prepares pictures with before upload). Needs `runtimeModule()`.
 */
public fun imageCodecModule(): Module = module {
    single<ImageTranscoder> { PlatformImageTranscoder(get<StapelDispatchers>().io) }
}
