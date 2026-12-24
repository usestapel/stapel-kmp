package stapel.categories.internal

import stapel.categories.api.model.CategoryChild
import stapel.categories.api.model.CategoryLinkedChild
import stapel.categories.api.model.CategoryVirtualChild
import stapel.categories.api.model.ChildrenAs
import stapel.categories.catalog.parseTreenodeIds
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.ChildrenPresentation
import stapel.categories.api.model.Category as CategoryDto

/** The wire presentation as the domain's. */
internal fun ChildrenAs.toDomain(): ChildrenPresentation = when (this) {
    ChildrenAs.Tiles -> ChildrenPresentation.Tiles
    ChildrenAs.Chips -> ChildrenPresentation.Chips
    ChildrenAs.Transparent -> ChildrenPresentation.Transparent
    is ChildrenAs.Unknown -> ChildrenPresentation.Other
}

/** The wire row as a domain category. */
internal fun CategoryDto.toDomain(): Category = Category(
    id = id,
    name = name,
    nameIsKey = translatable != false,
    slug = slug,
    icon = catalogIcon?.takeIf { it.isNotBlank() },
    carouselIcon = carouselIcon?.takeIf { it.isNotBlank() },
    parentId = tnParent,
    ancestorIds = parseTreenodeIds(tnAncestorsPks),
    childIds = childrenPks,
    childCount = childrenCount,
    childrenAs = childrenAs?.toDomain(),
    axisLabel = childrenAxisLabel.takeIf { it.isNotBlank() },
    expandBy = childrenExpandBy.takeIf { it.isNotBlank() },
    hidden = deleted == true || active == false,
)

/** The target of a pointer as a domain category. */
internal fun CategoryLinkedChild.toDomain(): Category = Category(
    id = id,
    name = name,
    nameIsKey = translatable != false,
    slug = slug,
    icon = catalogIcon?.takeIf { it.isNotBlank() },
    carouselIcon = carouselIcon?.takeIf { it.isNotBlank() },
    parentId = tnParent,
    ancestorIds = parseTreenodeIds(tnAncestorsPks),
    childIds = childrenPks,
    childCount = childrenCount,
    childrenAs = childrenAs?.toDomain(),
    axisLabel = childrenAxisLabel.takeIf { it.isNotBlank() },
    expandBy = childrenExpandBy.takeIf { it.isNotBlank() },
    hidden = deleted == true || active == false,
)

/** The categories a reader may be offered, in the server's order. */
internal fun List<CategoryDto>.visible(): List<Category> = map { it.toDomain() }.filterNot { it.hidden }

/** The children a reader may be offered; an entry of a kind this client does not know is dropped. */
internal fun List<CategoryChild>.toEntries(): List<CategoryEntry> = mapNotNull { child ->
    when (child) {
        is CategoryVirtualChild -> CategoryEntry.Value(child.name, child.value, child.filter)
        is CategoryLinkedChild -> CategoryEntry.Link(child.toDomain()).takeUnless { it.target.hidden }
        is CategoryDto -> CategoryEntry.Row(child.toDomain()).takeUnless { it.category.hidden }
        is CategoryChild.Unknown -> null
    }
}
