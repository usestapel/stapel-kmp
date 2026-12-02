// stapel-image: the pure image model brick UI compiles against — the backend media DTO (StapelImage,
// VariantMeta), the variant-ladder tier math ported from stapel-react's packages/image, the
// request / placeholder / error model of a load, and the upload half: the downscale policy, the
// header reader and the ImageTranscoder seam. No Compose, no Coil (stapel-image-compose loads), no
// pixel code (stapel-image-codec decodes and encodes).
plugins {
    id("stapel.substrate")
    id("stapel.serialization")
}

stapel {
    description = "Image model for Stapel clients: the media DTO, variant-ladder tier selection, load request, placeholder and error types, and the pre-upload downscale policy with its transcoder seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.io.core)
        }
    }
}
