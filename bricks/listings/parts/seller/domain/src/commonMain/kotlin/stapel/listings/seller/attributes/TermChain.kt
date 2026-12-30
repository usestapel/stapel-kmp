package stapel.listings.seller.attributes

/** The term the field stands under for the fields below it: the first one picked. */
internal fun AttributeValue?.term(): String? = this?.takeUnless { it.blank }.readings().firstOrNull()

/**
 * What another answer to a field did to the fields below it.
 *
 * @property answers the answers after it.
 * @property cleared the fields whose answer was taken away.
 * @property returned the fields that have their earlier answer again.
 */
internal class ChainStep(val answers: Map<String, AttributeValue>, val cleared: Set<String>, val returned: Set<String>)

/**
 * The chain of a form's vocabulary fields: a model belongs to its make. Another make takes the model away, and
 * whatever hangs on the model; what was taken away is remembered with the make it was picked under, and is back when
 * that make is.
 */
internal class TermChain {
    private val aside = HashMap<Pair<String, String?>, AttributeValue>()

    /** Forgets everything: the form is another one. */
    fun clear() = aside.clear()

    /** The answers [after] a change of some of [before], with the fields below the changed ones set right; [set] are left as they are. */
    fun follow(schema: AttributeSchema, before: Map<String, AttributeValue>, after: Map<String, AttributeValue>, set: Set<String>): ChainStep {
        val answers = LinkedHashMap(after)
        val cleared = LinkedHashSet<String>()
        val returned = LinkedHashSet<String>()
        val settled = HashSet(set)
        val changed = ArrayDeque(set)
        while (changed.isNotEmpty()) {
            val above = changed.removeFirst()
            val was = before[above].term()
            val now = answers[above].term()
            if (was == now) continue
            for (field in schema.fields) {
                if ((field.kind as? AttributeKind.Terms)?.parent != above || !settled.add(field.slug)) continue
                val held = answers.remove(field.slug)?.takeUnless { it.blank }
                if (held != null) {
                    aside[field.slug to was] = held
                    cleared += field.slug
                }
                aside[field.slug to now]?.let {
                    answers[field.slug] = it
                    cleared -= field.slug
                    returned += field.slug
                }
                changed += field.slug
            }
        }
        return ChainStep(answers, cleared, returned)
    }
}
