package stapel.listings.seller.ui.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.drop
import stapel.i18n.CoreUiStrings
import stapel.listings.model.ListingText
import stapel.listings.model.MeasureUnits
import stapel.listings.seller.attributes.AttributeField
import stapel.listings.seller.attributes.AttributeKind
import stapel.listings.seller.attributes.AttributeOption
import stapel.listings.seller.attributes.AttributeState
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.ui.ListingsLook
import stapel.listings.ui.ListingsStrings
import stapel.listings.seller.ui.SellerStrings
import stapel.listings.seller.ui.SellerTestTags
import stapel.runtime.Untracked
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelButton
import stapel.ui.StapelChipGroup
import stapel.ui.StapelDialog
import stapel.ui.StapelListItem
import stapel.ui.StapelSelectField
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ChipSpec
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.TextFieldKind
import stapel.ui.skin.ToggleKind
import stapel.ui.stapelString

/** An answer changes the form, and the form records nothing a seller wrote. */
internal val FormOnly = Untracked("changes the form; what a seller writes is never recorded")

/** As many options as are shown as chips; more open a list. */
private const val CHIPS = 6

/**
 * A text field that is the seller's own: what is typed goes to [onChange]; the form's [value] replaces the text
 * only when [edition] says something else wrote it.
 */
@Composable
internal fun boundField(value: String, edition: Int, onChange: (String) -> Unit): TextFieldState {
    val field = rememberTextFieldState(value)
    val emit by rememberUpdatedState(onChange)
    val known by rememberUpdatedState(value)
    var followed by remember { mutableIntStateOf(edition) }
    LaunchedEffect(edition) {
        if (followed != edition) {
            followed = edition
            if (field.text.toString() != known) field.setTextAndPlaceCursorAtEnd(known)
        }
    }
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.drop(1).collect { if (it != known) emit(it) } }
    return field
}

/** A number as a person writes it: no exponent, no trailing zeroes. */
internal fun plain(number: Double): String {
    val whole = number.toLong()
    if (whole.toDouble() == number && whole != Long.MAX_VALUE) return whole.toString()
    val text = number.toString()
    val mark = text.indexOfFirst { it == 'e' || it == 'E' }
    if (mark < 0) return text
    val written = text.substring(0, mark).removePrefix("-")
    val digits = written.replace(".", "")
    val point = (written.indexOf('.').takeIf { it >= 0 } ?: written.length) + text.substring(mark + 1).removePrefix("+").toInt()
    val plain = when {
        point <= 0 -> "0." + "0".repeat(-point) + digits
        point >= digits.length -> digits + "0".repeat(point - digits.length)
        else -> digits.take(point) + "." + digits.drop(point)
    }
    return (if (number < 0) "-" else "") + if ('.' in plain) plain.trimEnd('0').trimEnd('.') else plain
}

/**
 * The answer [typed] into a field for a number: null for nothing, the number made by [answer], or the text itself
 * when it is no number. The form then holds what was typed, says so at the field, and sends it nowhere. A comma is
 * a decimal point too. Spaces between thousands are read over ("150 000"). In a [whole] field a point or a comma before
 * three digits is not read at all: "150.000" is a hundred and fifty thousand to whoever writes it so, never 150.
 */
internal fun amountOf(typed: String, whole: Boolean, answer: (Double) -> AttributeValue): AttributeValue? {
    val trimmed = typed.trim()
    if (trimmed.isEmpty()) return null
    val text = if (SPACED.matches(trimmed)) trimmed.filterNot { it in SPACES } else trimmed
    val number = text.takeUnless { whole && THOUSANDS.matches(it) }?.replace(',', '.')?.takeIf(NUMBER::matches)?.removeSuffix(".")?.toDoubleOrNull()?.takeIf { it.isFinite() }
    return if (number == null) AttributeValue.Text(typed) else answer(number)
}

private val NUMBER = Regex("-?\\d+(\\.\\d*)?")
private val THOUSANDS = Regex("-?\\d+[.,]\\d{3,}")

/** A space, the one that does not break a line, and its narrow kind. */
private const val SPACES = " \u00A0\u202F"
private val SPACED = Regex("-?\\d{1,3}([$SPACES]\\d{3})+([.,]\\d*)?")

/** What helps to answer [field], called [name]: without a first line that is the name again; null when nothing is left. */
@Composable
private fun wholeHelp(field: AttributeField, name: String): String? {
    val lines = field.help?.let { ListingsLook.words(ListingText(it, field.translatable)) }?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
    val repeats = lines.firstOrNull()?.trimEnd('.')?.equals(name.trim(), ignoreCase = true) == true
    return (if (repeats) lines.drop(1) else lines).joinToString("\n").ifEmpty { null }
}

/** The help of [field] that stands under it; a longer one is behind [LongHelp]. */
@Composable
internal fun helpOf(field: AttributeField, name: String): String? = wholeHelp(field, name)?.takeIf { it.length <= HELP_AT_A_GLANCE }

/** Help that would push the next question off the screen: behind a button under its field. */
@Composable
internal fun LongHelp(field: AttributeField) {
    val help = wholeHelp(field, ListingsLook.words(ListingText(field.name, field.translatable)))?.takeIf { it.length > HELP_AT_A_GLANCE } ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    StapelButton(
        stapelString(if (open) SellerStrings.HelpLess else SellerStrings.HelpMore), { open = !open }, variant = ButtonVariant.Text,
        testTag = SellerTestTags.help(field.slug), event = FormOnly,
    )
    if (open) StapelText(help, Modifier.fillMaxWidth(), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
}

/** An answer to show while there is none, said to be an example. */
@Composable
internal fun exampleOf(field: AttributeField): String? = field.example?.trim()?.takeIf { it.isNotEmpty() }?.let { stapelString(SellerStrings.Example, "example" to it) }

/** About two lines of a phone, as on the web. */
private const val HELP_AT_A_GLANCE = 140

/**
 * One field of a category's form.
 *
 * @param value the answer the form holds.
 * @param state what the other answers make of the field.
 * @param error what is wrong with the answer, ready to show.
 * @param assisted the answer is the assistant's.
 * @param edition see [boundField].
 */
@Composable
internal fun AttributeControl(
    field: AttributeField,
    value: AttributeValue?,
    state: AttributeState,
    error: String?,
    assisted: Boolean,
    edition: Int,
    onAnswer: (AttributeValue?) -> Unit,
) {
    // The server names a field, its help and its options by translation keys unless it says they are words.
    val name = ListingsLook.words(ListingText(field.name, field.translatable))
    val help = helpOf(field, name)
    val label = if (state.required) "$name *" else name
    val hint = if (assisted && error == null) stapelString(SellerStrings.AssistMark) else help
    val tag = SellerTestTags.field(field.slug)
    when (val kind = field.kind) {
        AttributeKind.Caption -> SectionHeader(name, size = SectionHeaderSize.Small, description = help, testTag = tag)
        is AttributeKind.Text -> when {
            kind.closed -> Options(
                field.slug, label, hint, error, kind.options.map { AttributeOption(it, it) }, setOfNotNull((value as? AttributeValue.Text)?.text), emptySet(), single = true,
            ) { picked -> onAnswer(picked.firstOrNull()?.let { AttributeValue.Text(it) }) }
            else -> {
                val text = boundField((value as? AttributeValue.Text)?.text.orEmpty(), edition) { onAnswer(it.takeIf(String::isNotEmpty)?.let(AttributeValue::Text)) }
                StapelTextField(
                    text, label, Modifier.fillMaxWidth(), if (kind.multiline) TextFieldKind.Multiline else TextFieldKind.Text,
                    placeholder = exampleOf(field), supportingText = hint, error = error, minLines = if (kind.multiline) 3 else 1, maxLines = if (kind.multiline) 8 else 1, testTag = tag,
                )
            }
        }
        is AttributeKind.Number -> {
            val prefix = kind.prefix?.let { ListingsLook.words(ListingText(it, true)) }
            val postfix = kind.postfix?.let { ListingsLook.words(ListingText(it, true)) }
            when {
            kind.closed -> Options(
                field.slug, label, hint, error, kind.options.map { AttributeOption(plain(it), listOfNotNull(prefix, plain(it), postfix).joinToString(" ")) },
                setOfNotNull((value as? AttributeValue.Number)?.let { plain(it.number) }), emptySet(), single = true,
            ) { picked -> onAnswer(picked.firstOrNull()?.toDoubleOrNull()?.let { AttributeValue.Number(it) }) }
            else -> Amount(value, (value as? AttributeValue.Number)?.number, edition, label, exampleOf(field), hint, error, postfix, tag, kind.whole, AttributeValue::Number, onAnswer)
            }
        }
        is AttributeKind.Flag -> {
            val yes = kind.yes?.let { ListingsLook.words(ListingText(it, true)) } ?: stapelString(ListingsStrings.Yes)
            val no = kind.no?.let { ListingsLook.words(ListingText(it, true)) } ?: stapelString(ListingsStrings.No)
            val on = (value as? AttributeValue.Flag)?.on
            Options(field.slug, label, hint, error, listOf(AttributeOption("true", yes), AttributeOption("false", no)), setOfNotNull(on?.toString()), emptySet(), single = true) { picked ->
                onAnswer(picked.firstOrNull()?.let { AttributeValue.Flag(it == "true") })
            }
        }
        is AttributeKind.Choice -> Options(
            field.slug, label, hint, error, kind.options.map { AttributeOption(it.code, ListingsLook.words(ListingText(it.label, kind.translatable))) }, (value as? AttributeValue.Choice)?.codes.orEmpty().toSet(), state.forbidden, single = kind.single,
        ) { picked -> onAnswer(kind.options.map { it.code }.filter { it in picked }.takeIf { it.isNotEmpty() }?.let(AttributeValue::Choice)) }
        is AttributeKind.Measure -> {
            val held = value as? AttributeValue.Measure
            // An amount the listing holds without a unit is in the base unit already: it is not given another one.
            var picked by remember { mutableStateOf(kind.units.firstOrNull()) }
            val unit = if (held != null) held.unit else picked
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
                Amount(
                    value, held?.amount, edition, label, exampleOf(field), hint, error, unit ?: MeasureUnits.families[kind.family]?.base, tag, whole = false,
                    answer = { AttributeValue.Measure(it, unit) },
                ) {
                    picked = unit
                    onAnswer(it)
                }
                if (kind.units.size > 1) {
                    StapelChipGroup(
                        kind.units.map { option ->
                            ChipSpec(
                                option, ChipKind.Choice, selected = option == unit, onClick = { held?.let { onAnswer(it.copy(unit = option)) } },
                                enabled = held != null, testTag = SellerTestTags.option(field.slug, option), event = FormOnly,
                            )
                        },
                        label = name,
                    )
                }
            }
        }
        // Drawn by [TermsControl], which has the open vocabulary.
        is AttributeKind.Terms -> Unit
        is AttributeKind.Unsupported -> StapelListItem(
            label,
            Modifier.fillMaxWidth(),
            supporting = error ?: stapelString(SellerStrings.ProblemUnsupported),
            testTag = tag,
        )
    }
}

/** A number typed as text; text that is no number stays in the form as text, and says so at once. */
@Composable
private fun Amount(
    value: AttributeValue?,
    amount: Double?,
    edition: Int,
    label: String,
    placeholder: String?,
    hint: String?,
    error: String?,
    suffix: String?,
    tag: String,
    whole: Boolean,
    answer: (Double) -> AttributeValue,
    onAnswer: (AttributeValue?) -> Unit,
) {
    val unread = (value as? AttributeValue.Text)?.text
    val held by rememberUpdatedState(value)
    val text = boundField(unread ?: amount?.let(::plain).orEmpty(), edition) { typed ->
        val read = amountOf(typed, whole, answer)
        // "1." and "1.0" are the number the form already holds.
        if (read != held) onAnswer(read)
    }
    StapelTextField(
        text, label, Modifier.fillMaxWidth(), TextFieldKind.Number,
        placeholder = placeholder, supportingText = hint, error = if (unread != null) stapelString(SellerStrings.ProblemFormat) else error, suffix = suffix, testTag = tag,
        outputTransformation = NumberLook(ListingsLook.point(), grouped = false),
    )
}

/** Takes back the one answer of a list: pressing it again only confirms it. */
@Composable
internal fun clearing(onClear: () -> Unit): ButtonSpec = ButtonSpec(stapelString(SellerStrings.ClearAnswer), onClear, ButtonVariant.Text, event = FormOnly)

/** One or several of a list: chips while they fit on a glance, a list in a dialog beyond. */
@Composable
private fun Options(
    slug: String,
    label: String,
    hint: String?,
    error: String?,
    options: List<AttributeOption>,
    picked: Set<String>,
    forbidden: Set<String>,
    single: Boolean,
    onPicked: (Set<String>) -> Unit,
) {
    fun toggled(code: String): Set<String> = when {
        code in picked -> picked - code
        single -> setOf(code)
        else -> picked + code
    }
    val tag = SellerTestTags.field(slug)
    if (options.size <= CHIPS) {
        Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
            SectionHeader(label, size = SectionHeaderSize.Small)
            StapelChipGroup(
                options.map { option ->
                    ChipSpec(
                        option.label, if (single) ChipKind.Choice else ChipKind.Filter, selected = option.code in picked, onClick = { onPicked(toggled(option.code)) },
                        enabled = option.code !in forbidden || option.code in picked, testTag = SellerTestTags.option(slug, option.code), event = FormOnly,
                    )
                },
                label = label,
            )
            Note(hint, error)
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    val shown = options.filter { it.code in picked }.joinToString(", ") { it.label }.ifEmpty { null }
    StapelSelectField(
        label, shown, { open = true }, Modifier.fillMaxWidth(),
        placeholder = stapelString(SellerStrings.Choose), supportingText = hint, error = error, testTag = tag, event = Untracked("opens the options of a field"),
    )
    if (open) {
        StapelDialog(
            onDismiss = { open = false },
            title = label,
            scrollContent = true,
            actions = listOfNotNull(
                clearing { onPicked(emptySet()); open = false }.takeIf { single && picked.isNotEmpty() },
                ButtonSpec(stapelString(CoreUiStrings.Done), { open = false }, event = Untracked("closes the options of a field")),
            ),
        ) {
            Column(Modifier.fillMaxWidth()) {
                for (option in options) {
                    val on = option.code in picked
                    StapelListItem(
                        option.label,
                        onClick = null,
                        enabled = option.code !in forbidden || on,
                        accessory = ListItemAccessory.Toggle(if (single) ToggleKind.Radio else ToggleKind.Checkbox, on) {
                            if (!single || !on) onPicked(toggled(option.code))
                            if (single) open = false
                        },
                        testTag = SellerTestTags.option(slug, option.code),
                        event = FormOnly,
                    )
                }
            }
        }
    }
}

/** What stands under a control that has no line of its own for it. */
@Composable
internal fun Note(hint: String?, error: String?) {
    when {
        error != null -> StapelText(error, style = StapelTheme.type.caption, color = StapelTheme.colors.error)
        hint != null -> StapelText(hint, style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
    }
}
