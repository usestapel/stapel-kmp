package stapel.permissions.ui

import androidx.compose.runtime.Composable
import stapel.permissions.PermissionKind
import stapel.ui.StapelIcon
import stapel.ui.StapelIconIds
import stapel.ui.StapelTheme

/**
 * The icon of each predefined kind, keyed by the kind's id (a scenario's default icon id): ids of
 * stapel-ui's default set (`microphone`, `camera`, `image`, `map-pin`, `users`, `calendar`, `bluetooth`,
 * `activity`, `target`, `bell`). This module draws no glyph of its own; an app restyles them through its
 * theme icon set.
 */
public val PermissionKindIcons: Map<String, StapelIcon> = mapOf(
    PermissionKind.Notifications.id to StapelIconIds.Bell,
    PermissionKind.NotificationsProvisional.id to StapelIconIds.Bell,
    PermissionKind.Microphone.id to StapelIconIds.Microphone,
    PermissionKind.Camera.id to StapelIconIds.Camera,
    PermissionKind.PhotosRead.id to StapelIconIds.Image,
    PermissionKind.PhotosAdd.id to StapelIconIds.Image,
    PermissionKind.PhotosPick.id to StapelIconIds.Image,
    PermissionKind.LocationWhenInUse.id to StapelIconIds.MapPin,
    PermissionKind.LocationAlways.id to StapelIconIds.MapPin,
    PermissionKind.Contacts.id to StapelIconIds.Users,
    PermissionKind.Calendar.id to StapelIconIds.Calendar,
    PermissionKind.Bluetooth.id to StapelIconIds.Bluetooth,
    PermissionKind.Motion.id to StapelIconIds.Activity,
    PermissionKind.Tracking.id to StapelIconIds.Target,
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
