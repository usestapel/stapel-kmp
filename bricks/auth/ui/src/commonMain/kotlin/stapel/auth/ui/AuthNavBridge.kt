package stapel.auth.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import stapel.auth.StapelAuth
import stapel.auth.model.RemovedCredential
import stapel.auth.session.AuthState
import stapel.auth.session.SignOutReason
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavCommand
import stapel.navigation.Route
import stapel.navigation.StapelNavigator

/** The navigation image of an auth state. */
public fun AuthState.toNavAuthState(): NavAuthState = when (this) {
    AuthState.Restoring, AuthState.Undetermined -> NavAuthState.Unresolved
    is AuthState.SignedOut -> NavAuthState.Anonymous
    is AuthState.Guest -> NavAuthState.Guest
    is AuthState.SignedIn -> NavAuthState.Member
}

/**
 * Adapts the auth session to navigation ([NavAuthSource]) and brings the user back after an
 * involuntary sign-out: when a session ends for any reason but the user's own (expired, revoked,
 * disabled), the screens that were open are remembered before navigation resets to sign-in, and are
 * reopened (through the guard) when the same account signs in again. Another account (or one whose identity
 * is not known) starts clean, and a voluntary sign-out, in another tab too, forgets the screens. No step of the sign-in
 * destination's flow is ever remembered.
 *
 * A member whose session ended any other way than by signing out, here or in another tab, is shown the sign-in screen, which says why, also in an app
 * with a public start: the jump to a public home screen would tell nothing. So is one whose session a start found expired.
 *
 * Navigation's reducer resets the stack on every sign-out (it cannot tell the reasons apart); this
 * bridge is where the reason is known.
 *
 * A sign-in with something to tell is not published while a screen that says so is up
 * (`StapelAuth.removedCredentials`, `StapelAuth.releasedContact`): navigation would close sign-in before the person
 * read it.
 */
public class AuthNavBridge(private val auth: StapelAuth, private val scope: CoroutineScope) : NavAuthSource {
    private val nav = MutableStateFlow(auth.session.state.value.toNavAuthState())
    private var navigator: StapelNavigator? = null
    private val pending = MutableStateFlow<List<Route>?>(null)

    /** The account the remembered screens belong to; they are reopened for it and nobody else. */
    private var pendingOwner: String? = null

    /** The account acting now, as the session names it (null while signed out or not yet known). */
    private var acting: String? = null
    private var navAuth: NavAuthState = NavAuthState.Unresolved

    /** A member's session ended without them: sign-in is opened as soon as navigation has reset. */
    private var explain = false

    /** The screens to reopen after the next sign-in, if any (for tests and diagnostics). */
    public val returnTo: StateFlow<List<Route>?> = pending.asStateFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val removed = auth.removedCredentials
            val released = auth.releasedContact
            // The values are read here, not taken from the flows: the latest ones decide.
            combine(auth.session.state, removed.pending, removed.screens, released.pending, released.screens) { s, _, _, _, _ ->
                s.takeUnless {
                    (it is AuthState.SignedIn || it is AuthState.Guest) &&
                        (removed.screens.value > 0 && RemovedCredential.Password in removed.pending.value ||
                            released.screens.value > 0 && released.pending.value)
                }
            }.filterNotNull().distinctUntilChanged().collect { s ->
                if (s is AuthState.SignedOut) {
                    val reason = s.reason
                    explain = reason != null && reason != SignOutReason.UserRequested && reason != SignOutReason.OtherTab &&
                        (nav.value == NavAuthState.Member || nav.value == NavAuthState.Unresolved && reason == SignOutReason.Expired)
                    if (reason != null && reason != SignOutReason.UserRequested && reason != SignOutReason.OtherTab) {
                        openScreens()?.let {
                            pending.value = it
                            pendingOwner = acting
                        }
                    } else {
                        pending.value = null
                        pendingOwner = null
                    }
                }
                val before = acting.takeIf { nav.value == NavAuthState.Member }
                acting = when (s) {
                    is AuthState.SignedIn -> s.accountId ?: s.user?.id
                    is AuthState.Guest -> s.accountId ?: s.user?.id
                    else -> null
                }
                nav.value = s.toNavAuthState()
                if (s is AuthState.SignedIn && before != null && acting != null && acting != before) startClean()
                restorePending()
                showSignIn()
            }
        }
    }

    /** The navigation image of the session state, set after the open screens were remembered. */
    override fun authState(): StateFlow<NavAuthState> = nav.asStateFlow()

    /** Connects the app's navigator (call once, after creating it). */
    public fun attach(navigator: StapelNavigator) {
        this.navigator = navigator
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            navigator.state.collect { st ->
                navAuth = st.auth
                restorePending()
                showSignIn()
            }
        }
    }

    /** Reopens the remembered screens once a session exists again, for the account that owned them only. */
    private fun restorePending() {
        val routes = pending.value ?: return
        val navigator = navigator ?: return
        if (navAuth != NavAuthState.Member && navAuth != NavAuthState.Guest) return
        val account = acting ?: return // the new session's identity is not known yet
        pending.value = null
        val owner = pendingOwner
        pendingOwner = null
        if (owner != null && owner == account) navigator.dispatch(NavCommand.OpenStack(routes))
    }

    private fun showSignIn() {
        val navigator = navigator ?: return
        if (!explain || navAuth != NavAuthState.Anonymous || nav.value != NavAuthState.Anonymous) return
        explain = false
        val signIn = navigator.policy.signIn ?: return
        if (navigator.state.value.top?.route?.let { navigator.nav.destinationOf(it)?.id } == signIn) return
        navigator.nav.defaultRoute(signIn)?.let { navigator.dispatch(NavCommand.Push(it)) }
    }

    /** One member replaced another without a signed-out state in between: the previous one's screens are closed. */
    private fun startClean() {
        val navigator = navigator ?: return
        navigator.dispatch(NavCommand.AuthChanged(NavAuthState.Anonymous))
        navigator.dispatch(NavCommand.AuthChanged(NavAuthState.Member))
    }

    private fun openScreens(): List<Route>? {
        val n = navigator ?: return null
        val signIn = n.policy.signIn
        val signInFlow = signIn?.let { n.nav.byId[it]?.spec?.flow }
        // Every step of the sign-in flow is left out, not only its first screen: the navigator removes the
        // whole flow on sign-in, and restoring a step would reopen sign-in for a signed-in user.
        val routes = n.state.value.visible.map { it.route }.filter { route ->
            val dest = n.nav.destinationOf(route)
            dest?.id != signIn && (signInFlow == null || dest?.spec?.flow != signInFlow)
        }
        return routes.takeIf { it.isNotEmpty() }
    }
}
