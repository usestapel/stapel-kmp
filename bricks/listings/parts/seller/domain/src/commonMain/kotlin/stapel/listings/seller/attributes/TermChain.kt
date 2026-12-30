package stapel.listings.seller.attributes

/** The term the field stands under for the fields below it: the first one picked. */
internal fun AttributeValue?.term(): String? = this?.takeUnless { it.blank }.readings().firstOrNull()

/**
 * What another answer to a field did to the fields below it.
 *
 * @property answers the answers after it.
 * @property cleared the fields whose answer was taken away.
 * @property returned the fields that have their earlier answer again.
 * @property loose the fields that were answered before the field above them was: they keep their answer, and whether it
 * belongs under the one above is to be seen.
 */
internal class ChainStep(
    val answers: Map<String, AttributeValue>,
    val cleared: Set<String> = emptySet(),
    val returned: Set<String> = emptySet(),
    val loose: Set<String> = emptySet(),
)

/**
 * The chain of a form's vocabulary fields: a model belongs to its make. Another make takes the model away, and
 * whatever hangs on the model; what was taken away is remembered with the make it was picked under, and is back when
 * that make is, unless the seller took it back. A model picked before any make stays when a make is given.
 */
internal class TermChain {
    private val aside = HashMap<Pair<String, String?>, AttributeValue>()

    /** The same memory, to try a change on. */
    fun copy(): TermChain = TermChain().also { it.aside.putAll(aside) }

    /** Forgets everything: the form is another one. */
    fun clear() = aside.clear()

    /** Remembers [value] of the field [slug], picked while nothing stood above it, for when that is so again. */
    fun remember(slug: String, value: AttributeValue) {
        aside[slug to null] = value
    }

    /** The answers [after] a change of some of [before], with the fields below the changed ones set right; [set] are left as they are. */
    fun follow(schema: AttributeSchema, before: Map<String, AttributeValue>, after: Map<String, AttributeValue>, set: Set<String>): ChainStep {
        val answers = LinkedHashMap(after)
        val cleared = LinkedHashSet<String>()
        val returned = LinkedHashSet<String>()
        val loose = LinkedHashSet<String>()
        val settled = HashSet(set)
        val changed = ArrayDeque(set)
        while (changed.isNotEmpty()) {
            val above = changed.removeFirst()
            val was = before[above].term()
            val now = answers[above].term()
            if (was == now) continue
            for (field in schema.fields) {
                if ((field.kind as? AttributeKind.Terms)?.parent != above || !settled.add(field.slug)) continue
                val held = answers[field.slug]?.takeUnless { it.blank }
                if (held != null && was == null) {
                    loose += field.slug
                    continue
                }
                answers -= field.slug
                if (held != null) {
                    aside[field.slug to was] = held
                    cleared += field.slug
                } else {
                    aside -= field.slug to was
                }
                aside[field.slug to now]?.let {
                    answers[field.slug] = it
                    cleared -= field.slug
                    returned += field.slug
                }
                changed += field.slug
            }
        }
        return ChainStep(answers, cleared, returned, loose)
    }
}
