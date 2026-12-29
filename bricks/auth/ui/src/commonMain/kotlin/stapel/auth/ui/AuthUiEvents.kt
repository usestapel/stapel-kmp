package stapel.auth.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/**
 * What the auth screens record when a person acts (the brick's generated `AuthEvents` holds its flow
 * ids; these are the screens' own interactions). Identifiers, codes and passwords are never props.
 */
public object AuthUiEvents : EventCatalog("auth") {
    /** A sign-in method was picked. */
    public val MethodSelected: StapelEvent = event(
        "auth.method.selected",
        "A sign-in method was picked",
        "method" to "email, phone or password",
        "via" to "tabs (the main methods), list (the alternatives under the form) or more (the full list)",
    )

    /** A one-time code was requested for an e-mail or phone sign-in. */
    public val CodeRequested: StapelEvent = event(
        "auth.code.requested",
        "A one-time sign-in code was requested",
        "method" to "email or phone",
    )

    /** A complete one-time code was entered. */
    public val CodeSubmitted: StapelEvent = event("auth.code.submitted", "A complete one-time code was entered")

    /** The one-time code was asked for again. */
    public val CodeResent: StapelEvent = event("auth.code.resent", "The one-time code was sent again")

    /** The password form was submitted. */
    public val PasswordSubmitted: StapelEvent = event("auth.password.submitted", "The password sign-in form was submitted")

    /** The registration form was submitted. */
    public val RegistrationSubmitted: StapelEvent = event("auth.registration.submitted", "The registration form was submitted")

    /** The person continued as a guest. */
    public val GuestContinued: StapelEvent = event("auth.guest.continued", "The person chose to continue as a guest")

    /** The form switched between signing in and registering. */
    public val VariantSwitched: StapelEvent = event(
        "auth.variant.switched",
        "The sign-in form switched between signing in and registering",
        "to" to "login or register",
    )

    /** An authenticator or backup code was submitted. */
    public val TotpSubmitted: StapelEvent = event(
        "auth.totp.submitted",
        "A two-factor code was submitted",
        "backup" to "true for a backup code, false for an authenticator code",
    )

    /** The two-factor step switched between an authenticator and a backup code. */
    public val TotpModeSwitched: StapelEvent = event(
        "auth.totp.mode_switched",
        "The two-factor step switched between an authenticator code and a backup code",
        "to" to "backup or app",
    )

    /** A forced password change was submitted. */
    public val NewPasswordSubmitted: StapelEvent = event("auth.new_password.submitted", "A required new password was submitted")

    /** The person went back from a step to the sign-in form. */
    public val SignInRestarted: StapelEvent = event("auth.sign_in.restarted", "The person left a sign-in step for the form")

    /** The sessions list was refreshed. */
    public val SessionsRefreshed: StapelEvent = event(
        "auth.sessions.refreshed",
        "The list of sessions and devices was refreshed",
        "via" to "pull (the gesture), button (the refresh action) or retry (the failed-load action)",
    )

    /** The sign-in methods were asked for again after they failed to load. */
    public val MethodsRetried: StapelEvent = event("auth.methods.retried", "Loading the sign-in methods was retried")

    /** The session that could not be opened at start was asked about again. */
    public val SessionReopened: StapelEvent = event("auth.session.reopened", "Opening the session was retried by hand")

    /** The sign-in form was opened although the session at start could not be. */
    public val UnopenedSkipped: StapelEvent = event("auth.session.unopened_skipped", "Signing in was chosen over a session that did not open")

    /** One other session was signed out (confirmed). */
    public val SessionRevoked: StapelEvent = event(
        "auth.session.revoked",
        "Signing out a session, or every other session, was confirmed",
        "scope" to "one or others",
    )

    /** A suspicious session was confirmed as the person's own. */
    public val SessionConfirmed: StapelEvent = event("auth.session.confirmed", "A session marked unrecognized was confirmed as the person's own")

    /** Signing out was confirmed. */
    public val SignedOut: StapelEvent = event("auth.sign_out.confirmed", "Signing out was confirmed")

    /** A sign-in form met an account that is already signed in, and the person chose. */
    public val AlreadySignedInAnswered: StapelEvent = event(
        "auth.already_signed_in.answered",
        "A sign-in form was refused because an account is signed in, and the person chose what to do",
        "choice" to "continue or sign_out",
    )

    /** The person read that signing in removed the password. */
    public val PasswordRemovalAcknowledged: StapelEvent = event(
        "auth.password_removed.acknowledged",
        "The person read that signing in removed the account's password and went on",
    )

    /** The person read that a proved contact was removed from another account. */
    public val ContactReleaseAcknowledged: StapelEvent = event(
        "auth.contact_released.acknowledged",
        "The person read that the proved contact was removed from another account and went on",
    )

    /** The set-password screen was opened. */
    public val SetPasswordOpened: StapelEvent = event(
        "auth.set_password.opened",
        "The person chose to set a password",
        "from" to "sign_in or security",
    )

    /** A code for setting a password was requested. */
    public val SetPasswordCodeRequested: StapelEvent = event(
        "auth.set_password.code_requested",
        "A code to set a password was requested",
        "method" to "email or phone",
    )

    /** The new password was submitted with its code. */
    public val SetPasswordSubmitted: StapelEvent = event("auth.set_password.submitted", "A new password was submitted with its code")

    /** The guest wall was answered. */
    public val GuestWallAnswered: StapelEvent = event(
        "auth.guest_wall.answered",
        "A guest who reached something that needs an account chose what to do",
        "choice" to "sign_in, register or not_now",
    )
}
