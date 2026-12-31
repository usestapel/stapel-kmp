package stapel.runtime

import stapel.result.InternalStapelApi

/**
 * A text stored with its SHA-256, so that a changed byte is noticed on every platform: Android, a desktop and a
 * browser turn a byte that is no UTF-8 into another character without a word, and a changed letter is valid text.
 *
 * Stored is `<version> <SHA-256>`, a line feed and the text. The checksum covers the version and the text, and this
 * first line stays the same in every version: damage in it is damage, not a newer version.
 */
@InternalStapelApi
public sealed interface CheckedText {
    /** The text as it was written. */
    @InternalStapelApi
    public class Text(
        /** What was given to [wrap]. */
        public val text: String,
    ) : CheckedText

    /** Nothing was written. */
    @InternalStapelApi
    public data object None : CheckedText

    /** Something was written and it is not what is there now; [toString] does not repeat it. */
    @InternalStapelApi
    public class Damaged(
        /**
         * What is there, as far as it is text. A name in it may be the damaged part, so it can prove that something
         * is named here, never that it is not: whoever deletes what nobody names has to stop while there is one.
         */
        public val raw: String,
    ) : CheckedText

    /**
     * Where the work goes on.
     *
     * @property key the place to write to: its text is [text], or nothing is there yet.
     * @property text the text in use; null when there is none.
     * @property damaged what lies untouched in the places before [key], oldest first ([Damaged.raw]).
     */
    @InternalStapelApi
    public class Place(public val key: String, public val text: String?, public val damaged: List<String>)

    /** Writing and reading. */
    @InternalStapelApi
    public companion object {
        private const val VERSION = "1"

        /** [text] as it is to be stored. */
        public fun wrap(text: String): String {
            // A lone half of a surrogate pair is no UTF-8: it is replaced here, not on the way to the disk.
            val clean = text.encodeToByteArray().decodeToString()
            return "$VERSION ${sum(VERSION, clean)}\n$clean"
        }

        /**
         * Reads what [wrap] made. What [stored] throws is passed on, except [NotTextException]: "cannot be read now"
         * is not damage and is to be tried again.
         *
         * @throws IllegalStateException for an undamaged text of a newer version of this format.
         */
        public suspend fun read(stored: suspend () -> String?): CheckedText {
            val raw = try {
                stored() ?: return None
            } catch (e: NotTextException) {
                return Damaged(e.readable)
            }
            val version = raw.substringBefore(' ')
            val line = raw.substringBefore('\n')
            val text = raw.substringAfter('\n', "")
            if (line.length == raw.length || line != "$version ${sum(version, text)}") return Damaged(raw)
            check(version == VERSION) { "a stored text was written by a newer version ($version)" }
            return Text(text)
        }

        /**
         * Finds the text in use: under [key], or, while what is there is damaged, under `key.1`, `key.2` and so on.
         * A damaged text is left where it is and nothing is copied, so no crash and no second damage can write over
         * it. Write only to [Place.key], and only what [wrap] made.
         *
         * @param isUsable false for a text that was written as it is and is still none of the caller's: it counts as
         *   damaged. Throw for one of a newer version.
         * @param stored reads one place; see [read] for what it throws.
         */
        public suspend fun find(key: String, isUsable: (String) -> Boolean = { true }, stored: suspend (key: String) -> String?): Place {
            val damaged = mutableListOf<String>()
            while (true) {
                val place = if (damaged.isEmpty()) key else "$key.${damaged.size}"
                when (val found = read { stored(place) }) {
                    None -> return Place(place, null, damaged)
                    is Damaged -> damaged += found.raw
                    is Text -> if (isUsable(found.text)) return Place(place, found.text, damaged) else damaged += found.text
                }
            }
        }

        private fun sum(version: String, text: String): String =
            Sha256().apply { update("$version\n$text".encodeToByteArray()) }.hexDigest()
    }
}

/**
 * A [DeviceOnlyStore] read a value whole and it is not UTF-8 text: reading again gives the same. Only a store that
 * decodes strictly throws it (iOS); any other failure to read is one that may pass.
 *
 * @property readable what is there, with a replacement character for what is no text; not part of the message.
 */
@InternalStapelApi
public class NotTextException(message: String, public val readable: String) : IllegalStateException(message)
