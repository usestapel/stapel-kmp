package stapel.image.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.ui.LocalStapelStrings

/** Typed keys of the editor's copy (`stapel.image_editor.*`), in [ImageEditorBundle]. */
public object ImageEditorStrings {
    /** "Pencil". */
    public val ToolPencil: StringKey = StringKey("stapel.image_editor.tool.pencil")

    /** "Arrow". */
    public val ToolArrow: StringKey = StringKey("stapel.image_editor.tool.arrow")

    /** "Line". */
    public val ToolLine: StringKey = StringKey("stapel.image_editor.tool.line")

    /** "Rectangle". */
    public val ToolRect: StringKey = StringKey("stapel.image_editor.tool.rect")

    /** "Text". */
    public val ToolText: StringKey = StringKey("stapel.image_editor.tool.text")

    /** "Red". */
    public val ColorRed: StringKey = StringKey("stapel.image_editor.color.red")

    /** "Orange". */
    public val ColorOrange: StringKey = StringKey("stapel.image_editor.color.orange")

    /** "Green". */
    public val ColorGreen: StringKey = StringKey("stapel.image_editor.color.green")

    /** "Blue". */
    public val ColorBlue: StringKey = StringKey("stapel.image_editor.color.blue")

    /** "White". */
    public val ColorWhite: StringKey = StringKey("stapel.image_editor.color.white")

    /** "Black". */
    public val ColorBlack: StringKey = StringKey("stapel.image_editor.color.black")

    /** "Thin". */
    public val Thin: StringKey = StringKey("stapel.image_editor.thickness.thin")

    /** "Medium". */
    public val Medium: StringKey = StringKey("stapel.image_editor.thickness.medium")

    /** "Bold". */
    public val Bold: StringKey = StringKey("stapel.image_editor.thickness.bold")

    /** "Undo". */
    public val Undo: StringKey = StringKey("stapel.image_editor.undo")

    /** "Redo". */
    public val Redo: StringKey = StringKey("stapel.image_editor.redo")

    /** "Reset". */
    public val Reset: StringKey = StringKey("stapel.image_editor.reset")

    /** "Crop and rotate": switches to crop mode. */
    public val CropMode: StringKey = StringKey("stapel.image_editor.mode.crop")

    /** "Draw": switches to draw mode. */
    public val DrawMode: StringKey = StringKey("stapel.image_editor.mode.draw")

    /** "Rotate left". */
    public val RotateLeft: StringKey = StringKey("stapel.image_editor.rotate.left")

    /** "Rotate right". */
    public val RotateRight: StringKey = StringKey("stapel.image_editor.rotate.right")

    /** "Flip horizontally". */
    public val FlipHorizontal: StringKey = StringKey("stapel.image_editor.flip.horizontal")

    /** "Flip vertically". */
    public val FlipVertical: StringKey = StringKey("stapel.image_editor.flip.vertical")

    /** The warning that marks lie outside the crop. */
    public val MarksOutside: StringKey = StringKey("stapel.image_editor.crop.marks_outside")

    /** "Discard changes?". */
    public val DiscardTitle: StringKey = StringKey("stapel.image_editor.discard.title")

    /** What is lost on discard. */
    public val DiscardMessage: StringKey = StringKey("stapel.image_editor.discard.message")

    /** "Discard". */
    public val Discard: StringKey = StringKey("stapel.image_editor.discard.confirm")

    /** "Keep editing". */
    public val KeepEditing: StringKey = StringKey("stapel.image_editor.discard.keep")

    /** "Add text": the text dialog's title. */
    public val TextTitle: StringKey = StringKey("stapel.image_editor.text.title")

    /** "Text": the text field's label. */
    public val TextLabel: StringKey = StringKey("stapel.image_editor.text.label")

    /** "Add": commits the text. */
    public val TextAdd: StringKey = StringKey("stapel.image_editor.text.add")

    /** The accessible name of the picture being edited. */
    public val Canvas: StringKey = StringKey("stapel.image_editor.canvas")

    /** "Tools": the tool group's name. */
    public val Tools: StringKey = StringKey("stapel.image_editor.tools")

    /** "Colour": the palette's name. */
    public val Palette: StringKey = StringKey("stapel.image_editor.palette")

    /** "Thickness": the thickness group's name. */
    public val Thickness: StringKey = StringKey("stapel.image_editor.thickness")

    /** "Crop": the confirm overlay's crop button. */
    public val Crop: StringKey = StringKey("stapel.image_editor.confirm.crop")

    /** "Draw on it": the confirm overlay's edit button. */
    public val Annotate: StringKey = StringKey("stapel.image_editor.confirm.annotate")

    /** Preparing the edited picture failed. */
    public val PrepareFailed: StringKey = StringKey("stapel.image_editor.confirm.failed")

    /** The confirm overlay's picture, for screen readers. */
    public val Preview: StringKey = StringKey("stapel.image_editor.confirm.preview")
}

private val EN: Map<String, String> = mapOf(
    "stapel.image_editor.tool.pencil" to "Pencil",
    "stapel.image_editor.tool.arrow" to "Arrow",
    "stapel.image_editor.tool.line" to "Line",
    "stapel.image_editor.tool.rect" to "Rectangle",
    "stapel.image_editor.tool.text" to "Text",
    "stapel.image_editor.color.red" to "Red",
    "stapel.image_editor.color.orange" to "Orange",
    "stapel.image_editor.color.green" to "Green",
    "stapel.image_editor.color.blue" to "Blue",
    "stapel.image_editor.color.white" to "White",
    "stapel.image_editor.color.black" to "Black",
    "stapel.image_editor.thickness.thin" to "Thin",
    "stapel.image_editor.thickness.medium" to "Medium",
    "stapel.image_editor.thickness.bold" to "Bold",
    "stapel.image_editor.undo" to "Undo",
    "stapel.image_editor.redo" to "Redo",
    "stapel.image_editor.reset" to "Reset",
    "stapel.image_editor.mode.crop" to "Crop and rotate",
    "stapel.image_editor.mode.draw" to "Draw",
    "stapel.image_editor.rotate.left" to "Rotate left",
    "stapel.image_editor.rotate.right" to "Rotate right",
    "stapel.image_editor.flip.horizontal" to "Flip horizontally",
    "stapel.image_editor.flip.vertical" to "Flip vertically",
    "stapel.image_editor.crop.marks_outside" to "Some marks are outside the frame and will be cut off",
    "stapel.image_editor.discard.title" to "Discard changes?",
    "stapel.image_editor.discard.message" to "Your marks and crop will be lost.",
    "stapel.image_editor.discard.confirm" to "Discard",
    "stapel.image_editor.discard.keep" to "Keep editing",
    "stapel.image_editor.text.title" to "Add text",
    "stapel.image_editor.text.label" to "Text",
    "stapel.image_editor.text.add" to "Add",
    "stapel.image_editor.canvas" to "Picture being edited",
    "stapel.image_editor.tools" to "Tools",
    "stapel.image_editor.palette" to "Colour",
    "stapel.image_editor.thickness" to "Thickness",
    "stapel.image_editor.confirm.crop" to "Crop",
    "stapel.image_editor.confirm.annotate" to "Draw on it",
    "stapel.image_editor.confirm.preview" to "Picture to send",
    "stapel.image_editor.confirm.failed" to "Couldn't prepare the picture. Try again.",
)

private val RU: Map<String, String> = mapOf(
    "stapel.image_editor.tool.pencil" to "Карандаш",
    "stapel.image_editor.tool.arrow" to "Стрелка",
    "stapel.image_editor.tool.line" to "Линия",
    "stapel.image_editor.tool.rect" to "Рамка",
    "stapel.image_editor.tool.text" to "Текст",
    "stapel.image_editor.color.red" to "Красный",
    "stapel.image_editor.color.orange" to "Оранжевый",
    "stapel.image_editor.color.green" to "Зелёный",
    "stapel.image_editor.color.blue" to "Синий",
    "stapel.image_editor.color.white" to "Белый",
    "stapel.image_editor.color.black" to "Чёрный",
    "stapel.image_editor.thickness.thin" to "Тонкая",
    "stapel.image_editor.thickness.medium" to "Средняя",
    "stapel.image_editor.thickness.bold" to "Толстая",
    "stapel.image_editor.undo" to "Отменить",
    "stapel.image_editor.redo" to "Повторить",
    "stapel.image_editor.reset" to "Сбросить",
    "stapel.image_editor.mode.crop" to "Обрезать и повернуть",
    "stapel.image_editor.mode.draw" to "Рисовать",
    "stapel.image_editor.rotate.left" to "Повернуть влево",
    "stapel.image_editor.rotate.right" to "Повернуть вправо",
    "stapel.image_editor.flip.horizontal" to "Отразить по горизонтали",
    "stapel.image_editor.flip.vertical" to "Отразить по вертикали",
    "stapel.image_editor.crop.marks_outside" to "Часть пометок за рамкой — они будут обрезаны",
    "stapel.image_editor.discard.title" to "Отменить изменения?",
    "stapel.image_editor.discard.message" to "Пометки и обрезка не сохранятся.",
    "stapel.image_editor.discard.confirm" to "Отменить",
    "stapel.image_editor.discard.keep" to "Продолжить",
    "stapel.image_editor.text.title" to "Добавить текст",
    "stapel.image_editor.text.label" to "Текст",
    "stapel.image_editor.text.add" to "Добавить",
    "stapel.image_editor.canvas" to "Редактируемое изображение",
    "stapel.image_editor.tools" to "Инструменты",
    "stapel.image_editor.palette" to "Цвет",
    "stapel.image_editor.thickness" to "Толщина",
    "stapel.image_editor.confirm.crop" to "Обрезать",
    "stapel.image_editor.confirm.annotate" to "Нарисовать",
    "stapel.image_editor.confirm.preview" to "Изображение для отправки",
    "stapel.image_editor.confirm.failed" to "Не удалось подготовить изображение. Попробуйте ещё раз.",
)

/**
 * The editor's copy in `en` and `ru`, registered like any bundle:
 * `StapelStrings { register(CoreUiBundle); register(ImageEditorBundle) }`. Apps add locales or
 * override entries. Unregistered, the editor still shows this copy (English, or Russian under a
 * Russian locale) instead of raw keys.
 */
public val ImageEditorBundle: I18nBundle = I18nBundle(
    namespace = "stapel.image_editor",
    locales = mapOf("en" to { EN }, "ru" to { RU }),
)

/** [key] from the app's strings, else this module's own copy for the active language, else English. */
@Composable
internal fun editorString(key: StringKey): String {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    strings.lookup(key.key)?.let { return it }
    val own = if (locale.substringBefore('-').substringBefore('_').lowercase() == "ru") RU else EN
    return own[key.key] ?: EN[key.key] ?: key.key
}

/** Every key of the bundle, for the completeness test. */
internal val EDITOR_KEYS: Set<String> get() = EN.keys
internal val EDITOR_RU_KEYS: Set<String> get() = RU.keys

/** Every typed key, for the completeness test. */
internal val EDITOR_TYPED_KEYS: Set<String>
    get() = with(ImageEditorStrings) { setOf(ToolPencil, ToolArrow, ToolLine, ToolRect, ToolText, ColorRed, ColorOrange, ColorGreen, ColorBlue, ColorWhite, ColorBlack, Thin, Medium, Bold, Undo, Redo, Reset, CropMode, DrawMode, RotateLeft, RotateRight, FlipHorizontal, FlipVertical, MarksOutside, DiscardTitle, DiscardMessage, Discard, KeepEditing, TextTitle, TextLabel, TextAdd, Canvas, Tools, Palette, Thickness, Crop, Annotate, PrepareFailed, Preview).map { it.key }.toSet() }
