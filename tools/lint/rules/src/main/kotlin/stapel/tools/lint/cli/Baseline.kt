package stapel.tools.lint.cli

import java.io.File

/**
 * One finding's ratchet key.
 *
 * @property rule the rule id (`StapelRawColor`)
 * @property file the file, relative to the module, `/`-separated
 * @property subject the code the finding is about (the backticked head of its message)
 */
public data class FindingKey(val rule: String, val file: String, val subject: String) : Comparable<FindingKey> {
    /** Orders by file, rule, subject (the baseline's line order). */
    override fun compareTo(other: FindingKey): Int = compareValuesBy(this, other, { it.file }, { it.rule }, { it.subject })
}

/**
 * A finding as reported.
 *
 * @property key its ratchet key
 * @property line its line (reporting only; never part of the key)
 * @property message the rule's message
 */
public data class Finding(val key: FindingKey, val line: Int, val message: String)

/** The verdict of [Baseline.compare]. */
public data class Verdict(
    /** Findings beyond what the baseline holds for their key (the newest by line when a key is partly held). */
    val new: List<Finding>,
    /** Baseline entries (with the surplus count) that no longer occur. */
    val stale: Map<FindingKey, Int>,
) {
    /** True when nothing is new and nothing is stale. */
    val green: Boolean get() = new.isEmpty() && stale.isEmpty()
}

/**
 * The per-module ratchet file: `rule<TAB>file<TAB>count<TAB>subject` lines (comments start with `#`).
 * Keys carry no line numbers, so moving code never touches the baseline; counts make a second
 * occurrence of a held finding new.
 */
public object Baseline {
    /** Header written above the entries. */
    public const val HEADER: String = "# Stapel lint baseline (a ratchet): findings this module carried when the gate landed.\n" +
        "# New findings fail checkStapelLint; so does an entry that no longer occurs. Never add lines by hand:\n" +
        "# fix the code, then shrink this file with ./gradlew <module>:stapelLintBaseline.\n" +
        "# rule\tfile\tcount\tsubject\n"

    /** Parses a baseline file; a missing file is an empty baseline. */
    public fun read(file: File): Map<FindingKey, Int> {
        if (!file.isFile) return emptyMap()
        return file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
            val parts = line.split('\t', limit = 4)
            require(parts.size == 4) { "${file.path}: malformed baseline line '$line' (rule<TAB>file<TAB>count<TAB>subject)" }
            FindingKey(parts[0], parts[1], parts[3]) to parts[2].toInt()
        }
    }

    /** The baseline text for [findings] (sorted, stable). */
    public fun render(findings: List<Finding>): String {
        val counts = findings.groupingBy { it.key }.eachCount().toSortedMap()
        return HEADER + counts.entries.joinToString("") { (k, n) -> "${k.rule}\t${k.file}\t$n\t${k.subject}\n" }
    }

    /** Compares the current findings with a baseline. */
    public fun compare(findings: List<Finding>, baseline: Map<FindingKey, Int>): Verdict {
        val byKey = findings.groupBy { it.key }
        val new = byKey.flatMap { (key, list) ->
            val held = baseline[key] ?: 0
            list.sortedBy { it.line }.drop(held)
        }.sortedWith(compareBy({ it.key.file }, { it.line }))
        val stale = baseline.mapNotNull { (key, held) ->
            val now = byKey[key]?.size ?: 0
            if (now < held) key to (held - now) else null
        }.toMap().toSortedMap()
        return Verdict(new, stale)
    }
}
