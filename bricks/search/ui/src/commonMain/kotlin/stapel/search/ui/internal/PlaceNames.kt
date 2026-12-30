package stapel.search.ui.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import stapel.search.model.SearchArea
import stapel.search.ui.LocalSearchPlaces

/** What the host calls the middle of [area]; null while it is read and when nobody knows. */
@Composable
internal fun placeName(area: SearchArea.Around): String? {
    val places = LocalSearchPlaces.current ?: return null
    val name by produceState<String?>(null, places, area) { value = places.nameOf(area) }
    return name
}
