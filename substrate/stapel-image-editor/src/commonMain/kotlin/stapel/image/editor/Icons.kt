package stapel.image.editor

import stapel.ui.StapelIcon
import stapel.ui.StapelIconIds

/** The icons the editor draws: ids of the default set (`StapelIconIds`), so a project's icon set restyles them by id. */
public object ImageEditorIconIds {
    /** Freehand. */
    public val Pencil: StapelIcon = StapelIconIds.Pencil

    /** Arrow tool. */
    public val Arrow: StapelIcon = StapelIconIds.ArrowUpRight

    /** Line tool. */
    public val Line: StapelIcon = StapelIconIds.Line

    /** Rectangle tool. */
    public val Rect: StapelIcon = StapelIconIds.Square

    /** Text tool. */
    public val Text: StapelIcon = StapelIconIds.Type

    /** Undo. */
    public val Undo: StapelIcon = StapelIconIds.Undo

    /** Redo. */
    public val Redo: StapelIcon = StapelIconIds.Redo

    /** Rotate counter-clockwise. */
    public val RotateLeft: StapelIcon = StapelIconIds.RotateCcw

    /** Rotate clockwise. */
    public val RotateRight: StapelIcon = StapelIconIds.RotateCw

    /** Flip left to right. */
    public val FlipHorizontal: StapelIcon = StapelIconIds.FlipHorizontal

    /** Flip top to bottom. */
    public val FlipVertical: StapelIcon = StapelIconIds.FlipVertical

    /** Crop. */
    public val Crop: StapelIcon = StapelIconIds.Crop

    /** Back to the original. */
    public val Reset: StapelIcon = StapelIconIds.RotateReset
}
