package stapel.tools.lint

import com.intellij.psi.PsiElement
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtFile

/**
 * Base of every Stapel rule: path scoping from configuration and a finding message that starts with
 * its subject in backticks (the baseline ratchet keys a finding by rule, file and subject, so a line
 * moving never changes the baseline).
 *
 * Configuration common to every rule: `exemptPaths` (the rule's own default: test source sets and the
 * like) and `extraExemptPaths` (what a project adds — this repository's module exemptions live in
 * `gradle/stapel-lint.yml`). Both are globs over the file's absolute path with `/` separators
 * (`**` any directories, `*` one segment part).
 */
public abstract class StapelRule(config: Config, description: String) : Rule(config, description) {
    /** Path globs this rule never looks at by default. */
    protected open val defaultExemptPaths: List<String> = TEST_PATHS

    private val exemptPaths: List<String> by config(listOf<String>())
    private val extraExemptPaths: List<String> by config(listOf<String>())

    private val exempt: List<Regex> by lazy {
        (exemptPaths.ifEmpty { defaultExemptPaths } + extraExemptPaths).map(::globRegex)
    }

    /** The file being visited. */
    protected lateinit var file: KtFile
        private set

    /** The file's path, `/`-separated. */
    protected val path: String get() = filePath(file)

    /** Skips exempt paths, then visits the file. */
    override fun visit(root: KtFile) {
        file = root
        val p = filePath(root)
        if (exempt.any { it.matches(p) }) return
        super.visit(root)
    }

    /** Reports [element] with [subject] (kept short; part of the baseline key) and the fix. */
    protected fun report(element: PsiElement, subject: String, message: String) {
        report(Finding(Entity.from(element), "`${subject.oneLine()}` $message"))
    }

    /** Shared helpers, public for tests and tools. */
    public companion object {
        /**
         * Test source sets of any target (`src/commonTest`, `src/iosSimulatorArm64Test`, `src/test`, …) and
         * test fixtures (`src/testFixtures`, `src/jvmTestFixtures`).
         */
        public val TEST_PATHS: List<String> =
            listOf("**/src/*Test/**", "**/src/test/**", "**/src/testFixtures/**", "**/src/*TestFixtures/**")
    }
}

/** Absolute, `/`-separated path of [file] (the analysed file's path, or its name for an in-memory file). */
public fun filePath(file: KtFile): String =
    (file.viewProvider.virtualFile.path.takeIf { it.isNotEmpty() } ?: file.name).replace('\\', '/')

/** Source set of a path (`commonMain` for `…/src/commonMain/kotlin/…`), or null outside `src/<x>/kotlin`. */
public fun sourceSetOf(path: String): String? = SOURCE_SET.find(path)?.groupValues?.get(1)

private val SOURCE_SET = Regex("""/src/([^/]+)/kotlin/""")

/** A glob (`**` any directories, `*` within a segment, `?` one character) as a regex over a whole path. */
public fun globRegex(glob: String): Regex {
    val sb = StringBuilder()
    var i = 0
    while (i < glob.length) {
        val c = glob[i]
        when {
            glob.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 3; continue }
            glob.startsWith("**", i) -> { sb.append(".*"); i += 2; continue }
            c == '*' -> sb.append("[^/]*")
            c == '?' -> sb.append("[^/]")
            else -> sb.append(Regex.escape(c.toString()))
        }
        i++
    }
    val body = sb.toString()
    return Regex(if (glob.startsWith("/") || glob.startsWith("**")) body else "(?:.*/)?$body")
}

/** `name=value` entries of a configuration list as a map (an entry without `=` maps to ""). */
public fun keyValues(entries: List<String>): Map<String, String> =
    entries.associate { e -> e.substringBefore('=').trim() to e.substringAfter('=', "").trim() }

internal fun String.oneLine(max: Int = 60): String {
    val s = replace(Regex("""\s+"""), " ").trim()
    return if (s.length <= max) s else s.take(max - 3) + "..."
}
