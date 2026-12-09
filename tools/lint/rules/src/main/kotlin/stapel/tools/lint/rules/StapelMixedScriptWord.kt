package stapel.tools.lint.rules

import dev.detekt.api.Config
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import stapel.tools.lint.StapelRule

/**
 * `StapelMixedScriptWord` (twin of `stapel/no-mixed-script-word`): one word that mixes Latin and
 * Cyrillic letters is a homoglyph — it reads as one script, greps as neither and survives review.
 * Looks inside string literals (the place `StapelNonEnglishSource` leaves alone), one literal run at a
 * time, so an escape (`\n`) or a template expression never glues two words; words shorter than four
 * characters are skipped (character-class noise such as `[a-zA-Я]`). No text mixes scripts mid-word,
 * so nothing is exempt.
 */
public class StapelMixedScriptWord(config: Config) : StapelRule(
    config,
    "A word in a string mixes Latin and Cyrillic letters (a homoglyph).",
) {
    override val defaultExemptPaths: List<String> = emptyList()

    /** detekt visitor: checks every literal string template entry. */
    override fun visitLiteralStringTemplateEntry(entry: KtLiteralStringTemplateEntry) {
        super.visitLiteralStringTemplateEntry(entry)
        WORD.findAll(entry.text).filter { isMixedScript(it.value) }.forEach { m ->
            report(entry, m.value, "mixes Latin and Cyrillic letters in one word. Retype it in one script.")
        }
    }

    /** Shared helpers, public for tests and tools. */
    public companion object {
        private val WORD = Regex("""[A-Za-zЀ-ӿ][A-Za-z0-9Ѐ-ӿ]*""")
        private val LATIN = Regex("[A-Za-z]")
        private val CYRILLIC = Regex("[Ѐ-ӿ]")

        /** True for a word of four or more characters holding both Latin and Cyrillic letters. */
        public fun isMixedScript(word: String): Boolean =
            word.length >= 4 && LATIN.containsMatchIn(word) && CYRILLIC.containsMatchIn(word)
    }
}
