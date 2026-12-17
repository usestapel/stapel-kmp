package stapel.auth.ui

import stapel.runtime.EventCatalog
import stapel.runtime.Prop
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
        "method" to Prop.oneOf("email, phone or password", "email", "phone", "password"),
        "via" to Prop.oneOf("tabs (the main methods), list (the alternatives under the form) or more (the full list)", "tabs", "list", "more"),
    )

    /** A one-time code was requested for an e-mail or phone sign-in. */
    public val CodeRequested: StapelEvent = event(
        "auth.code.requested",
        "A one-time sign-in code was requested",
        "method" to Prop.oneOf("email or phone", "email", "phone"),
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
        "to" to Prop.oneOf("login or register", "login", "register"),
    )

    /** An authenticator or backup code was submitted. */
    public val TotpSubmitted: StapelEvent = event(
        "auth.totp.submitted",
        "A two-factor code was submitted",
        "backup" to Prop.boolean("true for a backup code, false for an authenticator code"),
    )

    /** The two-factor step switched between an authenticator and a backup code. */
    public val TotpModeSwitched: StapelEvent = event(
        "auth.totp.mode_switched",
        "The two-factor step switched between an authenticator code and a backup code",
        "to" to Prop.oneOf("backup or app", "backup", "app"),
    )

    /** A forced password change was submitted. */
    public val NewPasswordSubmitted: StapelEvent = event("auth.new_password.submitted", "A required new password was submitted")

    /** The person went back from a step to the sign-in form. */
    public val SignInRestarted: StapelEvent = event("auth.sign_in.restarted", "The person left a sign-in step for the form")

    /** The sessions list was refreshed. */
    public val SessionsRefreshed: StapelEvent = event(
        "auth.sessions.refreshed",
        "The list of sessions and devices was refreshed",
        "via" to Prop.oneOf("pull (the gesture), button (the refresh action) or retry (the failed-load action)", "pull", "button", "retry"),
    )

    /** The sign-in methods were asked for again after they failed to load. */
    public val MethodsRetried: StapelEvent = event("auth.methods.retried", "Loading the sign-in methods was retried")

    /** One other session was signed out (confirmed). */
    public val SessionRevoked: StapelEvent = event(
        "auth.session.revoked",
        "Signing out a session, or every other session, was confirmed",
        "scope" to Prop.oneOf("one or others", "one", "others"),
    )

    /** A suspicious session was confirmed as the person's own. */
    public val SessionConfirmed: StapelEvent = event("auth.session.confirmed", "A session marked unrecognized was confirmed as the person's own")

    /** Signing out was confirmed. */
    public val SignedOut: StapelEvent = event("auth.sign_out.confirmed", "Signing out was confirmed")

    /** The guest wall was answered. */
    public val GuestWallAnswered: StapelEvent = event(
        "auth.guest_wall.answered",
        "A guest who reached something that needs an account chose what to do",
        "choice" to Prop.oneOf("sign_in, register or not_now", "sign_in", "register", "not_now"),
    )
}
