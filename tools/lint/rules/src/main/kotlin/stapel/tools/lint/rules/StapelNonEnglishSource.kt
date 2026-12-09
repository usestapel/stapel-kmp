package stapel.tools.lint.rules

import com.intellij.psi.PsiComment
import dev.detekt.api.Config
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import stapel.tools.lint.StapelRule

/**
 * `StapelNonEnglishSource` (twin of `stapel/no-cyrillic-source`, widened to every non-Latin script):
 * source is English — identifiers, comments and KDoc carry no Cyrillic, Greek, CJK or other non-Latin
 * letters. Latin letters with diacritics pass (English loanwords: façade, Bézier). String literals are
 * exempt by design (translated copy, fixtures whose script is the subject), and so are resource files
 * (the rule reads Kotlin only), so no path allow-list is needed. Each offending word is reported where
 * it stands.
 */
public class StapelNonEnglishSource(config: Config) : StapelRule(
    config,
    "A comment or identifier carries non-Latin letters; source is English.",
) {
    override val defaultExemptPaths: List<String> = emptyList()

    /** detekt visitor: checks every file. */
    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        for (comment in file.collectDescendantsOfType<PsiComment>()) {
            NON_LATIN_WORD.findAll(comment.text).forEach { m ->
                report(comment, m.value, "is a non-English word in a comment. Write comments in English; copy belongs in an i18n bundle.")
            }
        }
        for (decl in file.collectDescendantsOfType<KtNamedDeclaration>()) {
            val name = decl.nameIdentifier ?: continue
            if (NON_LATIN_WORD.containsMatchIn(name.text)) {
                report(name, name.text.trim('`'), "is a non-English identifier. Name declarations (test names included) in English.")
            }
        }
    }

    private companion object {
        /** A word holding at least one letter outside the Latin script. */
        val NON_LATIN_WORD = Regex("""[\p{L}\p{M}\d_]*[\p{L}&&[^\p{IsLatin}]][\p{L}\p{M}\d_]*""")
    }
}
