package stapel.navigation

/**
 * Layout constants of the two-pane (list-detail) layout, in dp. They are layout constants of the
 * shell for now; the proper home is a design token (`layout.list-pane-width` and its wide step),
 * shared with the web, once the token source declares one. Kept here, in one place, so the host
 * and the shell cannot disagree.
 *
 * Whether two panes are shown at all is decided by the token breakpoints alone ([WidthClass]): two
 * panes from [WidthClass.Tablet] up, one on a [WidthClass.Phone]. These constants only size the
 * list pane once the split is on.
 */
public object PaneMetrics {
    /** Width of the list pane in a window up to [WideWindowAboveDp] wide. */
    public const val ListPaneWidthDp: Int = 350

    /** Width of the list pane in a window wider than [WideWindowAboveDp]. */
    public const val WideListPaneWidthDp: Int = 450

    /** A window strictly wider than this gets [WideListPaneWidthDp]. */
    public const val WideWindowAboveDp: Int = 1100

    /**
     * The list pane's width for a window [windowWidthDp] wide whose token width class is [width];
     * null on a phone (one pane). The detail pane takes the rest.
     */
    public fun listPaneWidthDp(width: WidthClass, windowWidthDp: Float): Int? = when {
        width == WidthClass.Phone -> null
        windowWidthDp > WideWindowAboveDp -> WideListPaneWidthDp
        else -> ListPaneWidthDp
    }
}

/**
 * The entries on screen split between the list pane and the detail pane: a pure, stateless image
 * of ONE stack. The same stack gives the same split at every width; only [twoPane] says whether
 * the split is drawn side by side. Crossing the breakpoint therefore changes nothing in
 * [NavState]: there is no migration, nothing to debounce, and repeated flips cannot thrash.
 *
 * The split of the shown stack (bottom to top):
 * - [list]: the selected tab's root (when the tab host is shown) and the [PaneRole.List]
 *   destinations directly above it — the app's own navigation, drawn narrow on the left;
 * - [detail]: what was drilled into from there, up to the first entry that is not a plain screen —
 *   the detail pane's own back stack;
 * - [above]: a cover, dialog or sheet and everything above it, drawn over both panes.
 *
 * In two panes the detail pane holds one screen: a push replaces it (`NavCommand.Push` with
 * `twoPane`). A deeper [detail] exists only when the stack was built on a phone and the window then
 * widened; back pops it one entry at a time, but no arrow offers it.
 *
 * @property twoPane the split is drawn side by side (a wide window and a non-empty [list]).
 * @property list entries of the list pane; the last one is drawn.
 * @property detail entries of the detail pane; the last one is drawn, none = the placeholder.
 * @property above entries drawn over both panes, topmost last.
 */
public data class PaneLayout(
    public val twoPane: Boolean,
    public val list: List<StackEntry>,
    public val detail: List<StackEntry>,
    public val above: List<StackEntry>,
) {
    /**
     * What is open in the detail pane, for the list to highlight: the first detail entry (the one
     * the list opened; screens pushed above it inside the pane keep the same selection). Null on a
     * phone and while the detail pane is empty.
     */
    public val selected: StackEntry? get() = if (twoPane) detail.firstOrNull() else null

    /**
     * Whether the screen on top shows a back arrow. In two panes the detail pane shows none: it holds
     * one screen, replaced by whatever is opened next (`NavCommand.Push` with `twoPane`), and the list
     * that opened it is right there. With the detail empty the list pane's own depth decides. On a
     * phone (and for a cover above the panes) every screen above the first shows one.
     */
    public val showsBack: Boolean
        get() = when {
            !twoPane || above.isNotEmpty() -> list.size + detail.size + above.size > 1
            detail.isNotEmpty() -> false
            else -> list.size > 1
        }
}

/**
 * Splits [shown] (bottom to top) into panes; see [PaneLayout].
 *
 * @param tabRoot the selected tab's root entry when the tab host is shown (it must be `shown[0]`
 *   to count), else null — without a tab host only leading [PaneRole.List] entries form a list.
 * @param twoPane the window is wide enough for two panes (token width class Tablet or Desktop).
 */
public fun paneLayout(shown: List<StackEntry>, tabRoot: StackEntry?, nav: ResolvedNav, twoPane: Boolean): PaneLayout {
    val cut = shown.indexOfFirst { (nav.destinationOf(it.route)?.presentation ?: Presentation.Screen) != Presentation.Screen }
    val base = if (cut < 0) shown else shown.take(cut)
    val above = if (cut < 0) emptyList() else shown.drop(cut)
    var listEnd = if (tabRoot != null && base.firstOrNull() == tabRoot) 1 else 0
    while (listEnd < base.size && nav.destinationOf(base[listEnd].route)?.spec?.pane == PaneRole.List) listEnd++
    return PaneLayout(twoPane = twoPane && listEnd > 0, list = base.take(listEnd), detail = base.drop(listEnd), above = above)
}

/** [paneLayout] of everything on screen. */
public fun NavState.panes(nav: ResolvedNav, twoPane: Boolean): PaneLayout =
    paneLayout(visible, selectedStack.firstOrNull(), nav, twoPane)
