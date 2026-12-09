// stapel-image-codec: the platform pixel work behind stapel-image's ImageTranscoder seam — decode
// memory-bounded, apply the EXIF orientation, resize into the downscale policy's box and re-encode with
// no metadata. Android: BitmapFactory (two-pass inSampleSize) + the framework ExifInterface; iOS: ImageIO
// thumbnails with the transform + CoreGraphics; desktop JVM: javax.imageio; browser: createImageBitmap +
// OffscreenCanvas. No Compose, no Skia.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Platform image codec for Stapel uploads: memory-bounded decode, EXIF orientation, Full HD downscale and metadata-free re-encode behind stapel-image's ImageTranscoder."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelImage)
            implementation(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
        }
        // Codec tests: real pictures encoded and decoded by each platform's own codec.
        jvmTest {
            kotlin.srcDir("src/codecTest/kotlin")
        }
        iosTest {
            kotlin.srcDir("src/codecTest/kotlin")
        }
        // The browser: createImageBitmap, OffscreenCanvas and convertToBlob in a headless Chrome.
        wasmJsMain.dependencies {
            implementation(libs.kotlinx.browser)
        }
        wasmJsTest {
            kotlin.srcDir("src/codecTest/kotlin")
        }
        // Android: BitmapFactory, Canvas and Bitmap.compress need real Skia — Robolectric's native graphics.
        getByName("androidHostTest") {
            kotlin.srcDir("src/codecTest/kotlin")
            dependencies {
                implementation(libs.robolectric)
                implementation(libs.androidx.test.core)
            }
        }
    }
}
