package stapel.profiles.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the profiles screens record when a person acts. Names, addresses and codes are never props. */
public object ProfilesUiEvents : EventCatalog("profiles") {
    /** A person's row was opened. */
    public val PersonOpened: StapelEvent = event("profiles.person.opened", "A person's profile was opened from a list")

    /** The connections list switched between followers, following and blocked. */
    public val ConnectionsFiltered: StapelEvent = event(
        "profiles.connections.filtered",
        "The connections list switched what it shows",
        "kind" to "followers, following or blocked",
    )

    /** A relationship was changed from a person's row. */
    public val RelationshipChanged: StapelEvent = event(
        "profiles.relationship.changed",
        "A relationship was changed from a person's row",
        "action" to "unfollow or unblock",
    )

    /** The app theme preference changed. */
    public val ThemeChanged: StapelEvent = event(
        "profiles.theme.changed",
        "The theme preference was picked",
        "theme" to "light, dark or system",
    )

    /** A settings section was opened. */
    public val SectionOpened: StapelEvent = event(
        "profiles.section.opened",
        "A settings section was opened",
        "section" to "The section's destination id",
    )

    /** The app language was picked. */
    public val LanguageChanged: StapelEvent = event(
        "profiles.language.changed",
        "The app language was picked",
        "language" to "device, or the picked language's code",
        "checked" to "Always true (a radio only reports turning on)",
    )

    /** Content translation was switched. */
    public val AutoTranslateToggled: StapelEvent = event(
        "profiles.auto_translate.toggled",
        "Automatic translation of content was switched",
        "checked" to "The new state",
    )

    /** A notification channel of a category was switched. */
    public val NotificationToggled: StapelEvent = event(
        "profiles.notification.toggled",
        "A notification channel of a category was switched",
        "category" to "The notification category",
        "channel" to "The delivery channel",
        "checked" to "The new state",
    )

    /** Who may reach the person through a contact changed. */
    public val ContactPolicyChanged: StapelEvent = event(
        "profiles.contact_policy.changed",
        "The visibility policy of a contact was picked",
        "policy" to "The picked policy",
    )

    /** A contact was switched on or off. */
    public val ContactToggled: StapelEvent = event(
        "profiles.contact.toggled",
        "A contact was switched on or off",
        "checked" to "The new state",
    )
}
