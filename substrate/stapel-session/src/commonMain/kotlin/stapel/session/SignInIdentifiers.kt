package stapel.session

/**
 * What an account signs in with. Bound by the module that owns sign-in, for a library that must recognise the same
 * account at a later sign-in, when there is no session to ask any more.
 */
public fun interface SignInIdentifiers {
    /**
     * The e-mail, phone and username of the signed-in account [accountId]; null when they could not be read, or
     * somebody else is signed in.
     */
    public suspend fun of(accountId: String): Set<String>?
}
