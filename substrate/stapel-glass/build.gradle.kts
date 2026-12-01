// stapel-glass: backdrop glass for Compose Multiplatform — a captured layer of content, drawn again
// under chrome through a blur and an edge lens. No Stapel dependency: a primitive under the glass skin.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Backdrop glass for Compose Multiplatform: blur, edge refraction and a flat fallback where the platform has neither."
    platformSubject("the render effect (blur, runtime shader) is a platform API: Android RenderEffect / RuntimeShader, Skia elsewhere")
}
