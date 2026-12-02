package stapel.cdn.upload

import stapel.image.extensionOf
import stapel.result.DomainError
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.Remediation

/**
 * The client-side mirror of stapel-cdn's own image intake gates: the byte ceiling and the extension
 * allowlist, checked on the PREPARED file (a 30 MB photo that downscales to 600 KB is not "too
 * large"). The pinned contract (stapel-cdn 0.31.3) publishes these only as prose, so the defaults
 * are constants copied from it (`MAX_IMAGE_SIZE` "20MB by default"; the `upload_image` file part's
 * "Images: jpg, jpeg, png, gif, webp, avif, heic, heif"), held to that text by `LimitsMirrorTest`.
 * A deployment that moves the setting passes its own [IntakeLimits]: a mirror that refuses what the
 * server would accept is worse than none. An unknown size is never refused.
 *
 * @property maxBytes the byte ceiling (`STAPEL_CDN["MAX_IMAGE_SIZE"]`).
 * @property extensions allowed extensions, lowercase, dot included.
 */
public data class IntakeLimits(val maxBytes: Long, val extensions: Set<String>) {
    /** The refusal of a file named [fileName] of [size] bytes (null = unknown), or null when it may be sent. */
    public fun check(fileName: String, size: Long?): IntakeRefusal? {
        if (size == 0L) return IntakeRefusal.Empty
        if (size != null && size > maxBytes) return IntakeRefusal.TooLarge(size, maxBytes)
        val ext = extensionOf(fileName)
        if (ext !in extensions) return IntakeRefusal.UnsupportedFormat(ext, extensions)
        return null
    }

    /** The library defaults. */
    public companion object {
        /** 20 MiB, `STAPEL_CDN["MAX_IMAGE_SIZE"]`'s default. */
        public const val MAX_IMAGE_BYTES: Long = 20L * 1024 * 1024

        /** The image extensions stapel-cdn accepts by default. */
        public val IMAGE_EXTENSIONS: Set<String> = setOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".avif", ".heic", ".heif")

        /** The default image intake. */
        public val Images: IntakeLimits = IntakeLimits(MAX_IMAGE_BYTES, IMAGE_EXTENSIONS)
    }
}

/**
 * A file refused on the device, in stapel-cdn's own vocabulary (the codes the server sends for the
 * same refusal), so one error text renders either way. Nothing was sent.
 */
public sealed interface IntakeRefusal : DomainError {
    /** The person picks another file. */
    override val remediation: Remediation get() = Remediation.FixInput

    /** An empty file (`error.400.no_file`). */
    public data object Empty : IntakeRefusal {
        /** The refusal in stapel-cdn's error shape (nothing came from a server). */
        override val envelope: ErrorEnvelope = ErrorEnvelope(ErrorCode("error.400.no_file"), 400)
    }

    /**
     * Over the byte ceiling (`error.413.file_too_large`, params `size`, `max_bytes`).
     *
     * @property size the prepared file's length.
     * @property maxBytes the ceiling.
     */
    public data class TooLarge(val size: Long, val maxBytes: Long) : IntakeRefusal {
        /** The refusal in stapel-cdn's error shape (nothing came from a server). */
        override val envelope: ErrorEnvelope = ErrorEnvelope(
            ErrorCode("error.413.file_too_large"),
            413,
            ErrorParams(mapOf("size" to size.toString(), "max_bytes" to maxBytes.toString())),
        )
    }

    /**
     * An extension outside the allowlist (`error.400.invalid_format`, params `extension`, `allowed`).
     *
     * @property extension the file's extension (`""` when it has none).
     * @property allowed the allowlist.
     */
    public data class UnsupportedFormat(val extension: String, val allowed: Set<String>) : IntakeRefusal {
        /** The refusal in stapel-cdn's error shape (nothing came from a server). */
        override val envelope: ErrorEnvelope = ErrorEnvelope(
            ErrorCode("error.400.invalid_format"),
            400,
            ErrorParams(mapOf("extension" to extension, "allowed" to allowed.joinToString(", "))),
        )
    }

    /**
     * The queue holds its maximum already. A rule of the caller (a gallery of ten), not of
     * stapel-cdn: its own code, status 0 because no server was asked.
     *
     * @property max the queue's capacity.
     */
    public data class QueueFull(val max: Int) : IntakeRefusal {
        /** The refusal in stapel-cdn's error shape (nothing came from a server). */
        override val envelope: ErrorEnvelope = ErrorEnvelope(
            ErrorCode("stapel.cdn.queue_full"),
            0,
            ErrorParams(mapOf("max" to max.toString())),
        )
    }
}
