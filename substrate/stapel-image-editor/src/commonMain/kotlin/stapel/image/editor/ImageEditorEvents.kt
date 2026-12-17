package stapel.image.editor

import stapel.runtime.EventCatalog
import stapel.runtime.Prop
import stapel.runtime.StapelEvent

/** What the picture editor records as a person edits. Nothing about the picture's content is a prop. */
public object ImageEditorEvents : EventCatalog("image_editor") {
    /** A drawing tool was picked. */
    public val ToolSelected: StapelEvent = event("image_editor.tool.selected", "A drawing tool was picked", "tool" to Prop.oneOf("pencil, arrow, line, rect or text", "pencil", "arrow", "line", "rect", "text"))

    /** The editor switched between cropping and drawing. */
    public val ModeSwitched: StapelEvent = event("image_editor.mode.switched", "The editor switched mode", "mode" to Prop.oneOf("crop or draw", "crop", "draw"))

    /** A drawing colour was picked. */
    public val ColorPicked: StapelEvent = event("image_editor.color.picked", "A drawing colour was picked", "index" to Prop.number("The colour's place in the palette, 0-based"))

    /** A stroke thickness was picked. */
    public val ThicknessPicked: StapelEvent = event("image_editor.thickness.picked", "A stroke thickness was picked", "thickness" to Prop.oneOf("thin, medium or bold", "thin", "medium", "bold"))

    /** The last change was undone. */
    public val Undone: StapelEvent = event("image_editor.edit.undone", "The last change was undone")

    /** An undone change was redone. */
    public val Redone: StapelEvent = event("image_editor.edit.redone", "An undone change was redone")

    /** Every change was reset. */
    public val Reset: StapelEvent = event("image_editor.edit.reset", "The picture was reset to how it opened")

    /** The picture was turned a quarter. */
    public val Rotated: StapelEvent = event("image_editor.image.rotated", "The picture was turned a quarter", "direction" to Prop.oneOf("left or right", "left", "right"))

    /** The picture was mirrored. */
    public val Flipped: StapelEvent = event("image_editor.image.flipped", "The picture was mirrored", "axis" to Prop.oneOf("horizontal or vertical", "horizontal", "vertical"))

    /** A text mark was added. */
    public val TextAdded: StapelEvent = event("image_editor.text.added", "A text mark was added to the picture")

    /** The edit was accepted. */
    public val Done: StapelEvent = event("image_editor.edit.done", "The edit was accepted")

    /** The editor's cancel was pressed (with changes it asks first). */
    public val Cancelled: StapelEvent = event("image_editor.edit.cancelled", "The editor's cancel was pressed")

    /** Discarding the changes was confirmed. */
    public val Discarded: StapelEvent = event("image_editor.edit.discarded", "Discarding the changes was confirmed")

    /** The preview was left without confirming. */
    public val PreviewCancelled: StapelEvent = event(
        "image_editor.preview.cancelled",
        "The picture preview was left without confirming",
        "via" to Prop.oneOf("back (the top bar) or cancel (the bottom action)", "back", "cancel"),
    )

    /** The preview's editor was opened. */
    public val PreviewEditorOpened: StapelEvent = event(
        "image_editor.preview.editor_opened",
        "The crop or draw editor was opened from the picture preview",
        "mode" to Prop.oneOf("crop or draw", "crop", "draw"),
    )

    /** The preview was confirmed. */
    public val PreviewConfirmed: StapelEvent = event("image_editor.preview.confirmed", "The picture preview was confirmed (sent or kept)")
}
