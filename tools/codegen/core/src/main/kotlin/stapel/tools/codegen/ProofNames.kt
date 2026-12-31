package stapel.tools.codegen

import stapel.tools.codegen.ir.Body
import stapel.tools.codegen.ir.ObjectDecl
import stapel.tools.codegen.ir.Operation
import stapel.tools.codegen.ir.Parameter
import stapel.tools.codegen.ir.ScalarKind
import stapel.tools.codegen.ir.TypeDecl
import stapel.tools.codegen.ir.TypeRef
import stapel.tools.codegen.ir.UnionDecl

/**
 * Which operations look like they take a proof (a password, a one-time code, a link's token), by the names of what they are
 * given. A name proves nothing: a hit asks a person to decide, in `checks_proof` of the overlay.
 */
internal object ProofNames {
    private val WORDS = setOf(
        "code", "codes", "password", "passwords", "otp", "totp", "token", "tokens", "passcode", "pin",
        "secret", "credential", "credentials", "signature", "assertion",
    )

    /** Codes that name a thing (a country, a language), and the captcha's token, which `CaptchaRequirement` carries. */
    private val OTHER = Regex("(^|_)(captcha_token|(country|currency|language|locale|postal|zip|phone|status|error)_code)$")

    /** Addresses an identity provider sends the person back to: what they carry is in no contract. */
    private val RETURNS = setOf("callback", "acs")

    fun looksLikeProof(name: String): Boolean {
        val words = Names.words(name).map { it.lowercase() }
        return words.any { it in WORDS } && !OTHER.containsMatchIn(words.joinToString("_"))
    }

    /** What makes [op] look so, `<where>:<name>` each; empty when nothing does. */
    fun reasons(op: Operation, types: Map<String, TypeDecl>): List<String> {
        val out = sortedSetOf<String>()
        for (p in op.parameters) {
            // `/qr/{key}/`: the last secret of an address is often called just that.
            if (looksLikeProof(p.wireName) || p.location == Parameter.Location.PATH && p.wireName == "key") {
                out += p.location.name.lowercase() + ":" + p.wireName
            }
        }
        op.path.split('/').filter { it in RETURNS }.forEach { out += "path:$it" }
        val seen = mutableSetOf<String>()

        fun field(name: String, type: TypeRef, walk: (TypeRef) -> Unit) {
            if (looksLikeProof(name) && (type as? TypeRef.Scalar)?.kind != ScalarKind.BOOLEAN) out += "body:$name"
            walk(type)
        }

        fun walk(type: TypeRef) {
            when (type) {
                is TypeRef.ListOf -> walk(type.item)
                is TypeRef.MapOf -> walk(type.value)
                is TypeRef.Named -> if (seen.add(type.name)) {
                    when (val d = types[type.name]) {
                        is ObjectDecl -> d.properties.filterNot { it.readOnly }.forEach { field(it.wireName, it.type, ::walk) }
                        is UnionDecl -> d.variants.forEach { walk(TypeRef.Named(it)) }
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }
        when (val body = op.body) {
            is Body.Json -> walk(body.type)
            is Body.Parts -> body.parts.forEach { field(it.wireName, it.type, ::walk) }
            null -> Unit
        }
        return out.toList()
    }
}
