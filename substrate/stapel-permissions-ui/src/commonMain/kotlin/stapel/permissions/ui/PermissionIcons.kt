package stapel.permissions.ui

import androidx.compose.runtime.Composable
import stapel.ui.StapelIcon
import stapel.ui.StapelIconIds
import stapel.ui.StapelTheme

/**
 * The icon of each predefined kind, keyed by the kind's id (a scenario's default icon id; no kind artifact
 * is needed): ids of stapel-ui's default set (`microphone`, `camera`, `image`, `map-pin`, `users`, `calendar`, `bluetooth`,
 * `activity`, `target`, `bell`). This module draws no glyph of its own; an app restyles them through its
 * theme icon set.
 */
public val PermissionKindIcons: Map<String, StapelIcon> = mapOf(
    "notifications" to StapelIconIds.Bell,
    "notifications.provisional" to StapelIconIds.Bell,
    "microphone" to StapelIconIds.Microphone,
    "camera" to StapelIconIds.Camera,
    "photos.read" to StapelIconIds.Image,
    "photos.add" to StapelIconIds.Image,
    "photos.pick" to StapelIconIds.Image,
    "location.when_in_use" to StapelIconIds.MapPin,
    "location.always" to StapelIconIds.MapPin,
    "contacts" to StapelIconIds.Users,
    "calendar" to StapelIconIds.Calendar,
    "bluetooth" to StapelIconIds.Bluetooth,
    "motion" to StapelIconIds.Activity,
    "tracking" to StapelIconIds.Target,
)

/** The icon of a custom scenario whose icon id no set draws. */
internal val GENERIC_ICON: StapelIcon = StapelIconIds.ShieldCheck

/**
 * The prompt's icon for a scenario's icon [id]: the id itself when the theme's icon set draws it (an app
 * glyph for its own scenario), else the predefined kind's default-set id, else the generic shield.
 */
@Composable
internal fun promptIcon(id: String): StapelIcon =
    if (StapelTheme.icons.resolve(id) != null) StapelIcon(id) else PermissionKindIcons[id] ?: GENERIC_ICON
