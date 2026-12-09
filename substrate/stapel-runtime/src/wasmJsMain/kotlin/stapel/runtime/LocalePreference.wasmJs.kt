package stapel.runtime

/** The `localStorage` key of the chosen language (per origin, like every web storage). */
internal const val LOCALE_STORAGE_KEY: String = "stapel.locale.app"

/**
 * `localStorage` `stapel.locale.app`. Where web storage is disabled the choice lasts for the page only:
 * a failed write keeps the value in memory, so the picker still applies it.
 */
public actual fun platformLocalePreferenceStorage(platform: PlatformContext): LocalePreferenceStorage =
    object : LocalePreferenceStorage {
        private var unsaved: String? = null
        private var useUnsaved = false

        override fun read(): String? = if (useUnsaved) unsaved else storageRead(LOCALE_STORAGE_KEY)

        override fun write(tag: String?) {
            useUnsaved = if (tag == null) {
                storageRemove(LOCALE_STORAGE_KEY)
                false
            } else {
                !storageWrite(LOCALE_STORAGE_KEY, tag)
            }
            unsaved = tag
        }
    }
