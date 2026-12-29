package stapel.categories.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.map
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.repo.CategoryRepository
import stapel.result.state.Resource
import stapel.result.state.map
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.StapelChip
import stapel.ui.StapelListItem
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ListItemAccessory
import stapel.ui.stapelString

/**
 * Picks one category of the catalogue, level by level, for a form that files something under it (a listing being
 * written): a category with subcategories opens them, one without is picked. The values a category is browsed
 * by are a filter, not categories, and are not offered.
 *
 * @param categories the catalogue.
 * @param picked the category the form holds, as it names it: its id as text.
 * @param label what the form calls [picked], when it knows.
 * @param onPick the person picked the category `id`; `label` is the path to it, ready to show.
 */
@Composable
public fun CategoryPicker(
    categories: CategoryRepository,
    picked: String?,
    label: String?,
    onPick: (id: String, label: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var trail by remember { mutableStateOf(emptyList<Category>()) }
    // Reading the same level again after a failure.
    var attempt by remember { mutableIntStateOf(0) }
    val parent = trail.lastOrNull()
    val level: Resource<List<Category>> by remember(categories, parent?.id, attempt) {
        if (parent == null) categories.shelf(CategoryShelf.Roots) else categories.entries(parent.id).map { read -> read.map { entries -> entries.mapNotNull(::categoryOf) } }
    }.collectAsState(Resource.Loading)
    val names = trail.map { categoryName(it) }
    Column(modifier.fillMaxWidth().testTag(CategoriesTestTags.PICKER), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        if (picked != null) {
            StapelText(
                stapelString(CategoriesStrings.PickerChosen, "name" to (label ?: picked)),
                Modifier.testTag(CategoriesTestTags.PICKED), style = StapelTheme.type.label,
            )
        }
        if (trail.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s1)) {
                StapelChip(
                    stapelString(CategoriesStrings.CatalogTitle),
                    onClick = { trail = emptyList() },
                    testTag = CategoriesTestTags.PICKER_TOP,
                    event = CategoriesUiEvents.PickerLevelOpened.with("depth" to "0"),
                )
                trail.forEachIndexed { index, step ->
                    StapelChip(
                        names[index],
                        selected = index == trail.lastIndex,
                        onClick = { trail = trail.take(index + 1) },
                        testTag = CategoriesTestTags.pickerStep(step.slug),
                        event = CategoriesUiEvents.PickerLevelOpened.with("depth" to (index + 1).toString()),
                    )
                }
            }
        }
        when (val read = level) {
            is Resource.Failed -> ErrorState(
                read.error,
                Modifier.fillMaxWidth(),
                retry = TrackedAction({ attempt++ }, CategoriesUiEvents.LoadRetried.with("screen" to "picker")),
                testTag = CategoriesTestTags.ERROR,
            )
            is Resource.Ready -> if (read.data.isEmpty()) {
                EmptyState(stapelString(if (parent == null) CategoriesStrings.CatalogEmpty else CategoriesStrings.NoSubcategories))
            } else {
                Column(Modifier.fillMaxWidth()) {
                    for (category in read.data) {
                        val name = categoryName(category)
                        val opens = category.hasSubcategories
                        StapelListItem(
                            name,
                            onClick = { if (opens) trail = trail + category else onPick(category.id.toString(), (names + name).joinToString(" / ")) },
                            selected = !opens && category.id.toString() == picked,
                            accessory = ListItemAccessory.Chevron.takeIf { opens },
                            testTag = CategoriesTestTags.pickerRow(category.slug),
                            event = if (opens) CategoriesUiEvents.PickerLevelOpened.with("depth" to (trail.size + 1).toString()) else CategoriesUiEvents.CategoryPicked,
                        )
                    }
                }
            }
            else -> StapelProgress(modifier = Modifier.fillMaxWidth())
        }
    }
}

/** The category behind an entry; a value has none. */
private fun categoryOf(entry: CategoryEntry): Category? = when (entry) {
    is CategoryEntry.Row -> entry.category
    is CategoryEntry.Link -> entry.target
    is CategoryEntry.Value -> null
}
