---
level: minor
modules: [stapel-image-compose]
---
Images: an error response (404, 410, 5xx) is no longer stored in the disk cache, so a picture missing once is asked for again; an error an earlier version stored is ignored. `stapelImagesModule()` takes `configure: ImageLoader.Builder.() -> Unit` (a `diskCache` there replaces the module's), and on desktop its disk cache is a temp directory named by `client.appId` instead of Coil's machine-wide one.
