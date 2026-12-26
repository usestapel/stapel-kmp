package stapel.tools.lint.rules

import dev.detekt.api.Config

/**
 * `StapelRawDirectory`: what a device backup carries is decided in one place, `stapel-runtime`'s
 * `deviceOnlyDirectory`. A file written straight into iOS's Application Support or Documents, or into Android's
 * `filesDir`, databases or external files, leaves the device with its next backup or transfer: account names,
 * unsent work and device ids with it. Android's `noBackupFilesDir` is reported too, so that the seam stays the
 * one place to read. Caches and temporary directories are in no backup and pass.
 */
public class StapelRawDirectory(config: Config) : SeamRule(
    config,
    "A persistent directory looked up outside the device-only seam.",
    defaultImports = emptyList(),
    defaultCalls = listOf(
        "getFilesDir", "getNoBackupFilesDir", "getDatabasePath", "getExternalFilesDir", "getExternalFilesDirs",
        "openFileOutput", "openOrCreateDatabase", "NSHomeDirectory",
    ),
    defaultReferences = listOf("filesDir", "noBackupFilesDir", "NSApplicationSupportDirectory", "NSDocumentDirectory", "NSLibraryDirectory"),
) {
    override val fix: String = "Keep the files in stapel-runtime's deviceOnlyDirectory(…), or small values in deviceOnlyStore(…); " +
        "what may leave in a backup says why in a suppression."
}
