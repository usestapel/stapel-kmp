package stapel.session

import kotlinx.coroutines.withContext
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.session.vault.defaultVaultDirectory
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Files beside the token vault. */
public actual fun platformSignOutMarks(platform: PlatformContext, dispatchers: StapelDispatchers, namespace: String): DeviceOnlyStore =
    DirectoryStore(defaultVaultDirectory(namespace), dispatchers)

internal class DirectoryStore(private val directory: Path, private val dispatchers: StapelDispatchers) : DeviceOnlyStore {
    override suspend fun read(key: String): String? = withContext(dispatchers.io) {
        try {
            Files.readString(directory.resolve(key))
        } catch (_: NoSuchFileException) {
            null
        }
    }

    override suspend fun write(key: String, value: String?) {
        withContext(dispatchers.io) {
            val file = directory.resolve(key)
            if (value == null) {
                Files.deleteIfExists(file)
            } else {
                Files.createDirectories(directory)
                val temp = Files.createTempFile(directory, ".$key", ".tmp")
                try {
                    Files.writeString(temp, value)
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
        }
    }
}
