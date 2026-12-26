package stapel.session

import stapel.result.StapelError
import stapel.result.StapelResult

/** A name an account signs in with, or one typed into a sign-in. Two are equal when both the kind and the value are. */
public class SignInIdentifier(
    /** What sort of name it is: the same characters can be one account's phone number and another's username. */
    public val kind: Kind,
    /** The name as the server knows it, or as it was typed. */
    public val value: String,
) {
    /** The sorts of names. */
    public enum class Kind {
        /** An e-mail address. */
        Email,

        /** A phone number. */
        Phone,

        /** A username. */
        Username,

        /** Typed into a field that takes an e-mail address or a username; never what an account is said to have. */
        EmailOrUsername,
    }

    /** By kind and value. */
    override fun equals(other: Any?): Boolean = other is SignInIdentifier && other.kind == kind && other.value == value

    /** By kind and value. */
    override fun hashCode(): Int = 31 * kind.hashCode() + value.hashCode()

    /** Leaves out the value. */
    override fun toString(): String = "SignInIdentifier($kind)"
}

/**
 * What an account signs in with. Bound by the module that owns sign-in, for a library that must recognise the same
 * account at a later sign-in, when there is no session to ask any more.
 */
public fun interface SignInIdentifiers {
    /**
     * The e-mail, phone and username of the signed-in account [accountId]; empty when it has none. An error when they
     * could not be read, or somebody else is signed in.
     */
    public suspend fun of(accountId: String): StapelResult<Set<SignInIdentifier>, StapelError>
}
