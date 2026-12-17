package stapel.profiles.ui

import stapel.runtime.EventCatalog
import stapel.runtime.Prop
import stapel.runtime.StapelEvent

/** What the profiles screens record when a person acts. Names, addresses and codes are never props. */
public object ProfilesUiEvents : EventCatalog("profiles") {
    /** A person's row was opened. */
    public val PersonOpened: StapelEvent = event("profiles.person.opened", "A person's profile was opened from a list")

    /** The connections list switched between followers, following and blocked. */
    public val ConnectionsFiltered: StapelEvent = event(
        "profiles.connections.filtered",
        "The connections list switched what it shows",
        "list" to Prop.oneOf("followers, following or blocked", "followers", "following", "blocked"),
    )

    /** A relationship was changed from a person's row. */
    public val RelationshipChanged: StapelEvent = event(
        "profiles.relationship.changed",
        "A relationship was changed from a person's row",
        "action" to Prop.oneOf("follow, unfollow, block or unblock", "follow", "unfollow", "block", "unblock"),
    )

    /** The app theme preference changed. */
    public val ThemeChanged: StapelEvent = event(
        "profiles.theme.changed",
        "The theme preference was picked",
        "theme" to Prop.oneOf("light, dark or system", "light", "dark", "system"),
    )

    /** A settings section was opened. */
    public val SectionOpened: StapelEvent = event(
        "profiles.section.opened",
        "A settings section was opened",
        "section" to Prop.qualifiedId("The section's destination id"),
    )

    /** The app language was picked. */
    public val LanguageChanged: StapelEvent = event(
        "profiles.language.changed",
        "The app language was picked",
        "choice" to Prop.oneOf("What was picked: the device's language, or a language of the list", "device", "language"),
        "language" to Prop.languageTag("The picked language's code (BCP 47, `pt-BR`); absent for the device's language"),
        "checked" to Prop.boolean("Always true (a radio only reports turning on)"),
    )

    /** Content translation was switched. */
    public val AutoTranslateToggled: StapelEvent = event(
        "profiles.auto_translate.toggled",
        "Automatic translation of content was switched",
        "checked" to Prop.boolean("The new state"),
    )

    /** A notification channel of a category was switched. */
    public val NotificationToggled: StapelEvent = event(
        "profiles.notification.toggled",
        "A notification channel of a category was switched",
        "category" to Prop.qualifiedId("The notification category"),
        "channel" to Prop.qualifiedId("The delivery channel"),
        "checked" to Prop.boolean("The new state"),
    )

    /** Who may reach the person through a contact changed. */
    public val ContactPolicyChanged: StapelEvent = event(
        "profiles.contact_policy.changed",
        "The visibility policy of a contact was picked",
        "policy" to Prop.qualifiedId("The picked policy"),
    )

    /** Loading a screen's data was tried again after it failed. */
    public val LoadRetried: StapelEvent = event(
        "profiles.load.retried",
        "Loading a profile screen was retried after it failed",
        "screen" to Prop.oneOf("profile, connections, settings, language or notifications", "profile", "connections", "settings", "language", "notifications"),
    )

    /** The picture picker for the avatar was opened. */
    public val AvatarChangeRequested: StapelEvent = event("profiles.avatar.change_requested", "Changing the avatar was requested")

    /** The display name was saved. */
    public val DisplayNameSaved: StapelEvent = event("profiles.display_name.saved", "The display name was saved")

    /** A contact's number was shown or hidden. */
    public val NumberToggled: StapelEvent = event(
        "profiles.contact.number_toggled",
        "A contact's number was shown or hidden on screen",
        "shown" to Prop.boolean("The new state"),
    )

    /** A confirmation code was requested for a contact. */
    public val VerificationRequested: StapelEvent = event("profiles.contact.verification_requested", "A confirmation code was requested for a contact")

    /** A confirmation code was entered. */
    public val VerificationConfirmed: StapelEvent = event("profiles.contact.verification_confirmed", "A confirmation code for a contact was submitted")

    /** Verifying a contact was cancelled. */
    public val VerificationCancelled: StapelEvent = event("profiles.contact.verification_cancelled", "Verifying a contact was cancelled")

    /** A contact was added. */
    public val ContactAdded: StapelEvent = event("profiles.contact.added", "A contact was added")

    /** Deleting a contact was confirmed. */
    public val ContactDeleted: StapelEvent = event("profiles.contact.deleted", "Deleting a contact was confirmed")

    /** A contact was switched on or off. */
    public val ContactToggled: StapelEvent = event(
        "profiles.contact.toggled",
        "A contact was switched on or off",
        "checked" to Prop.boolean("The new state"),
    )
}
