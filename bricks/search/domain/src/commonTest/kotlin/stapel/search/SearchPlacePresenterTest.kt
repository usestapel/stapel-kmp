@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.search

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.search.model.SearchArea
import stapel.search.place.HereAnswer
import stapel.search.place.PlaceChoice
import stapel.search.place.SearchPlace
import stapel.search.place.SearchPlaces
import stapel.search.presentation.SearchPlaceIntent
import stapel.search.presentation.SearchPlacePresenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class SearchPlacePresenterTest {
    private val north = SearchPlace("Northport", 60.0, 30.0)
    private val south = SearchPlace("Southport", 45.0, 39.0)

    /** A map that takes [slow] milliseconds for a name and as long for the device. */
    private class Map(private val slow: Long = 0, var here: HereAnswer = HereAnswer.Denied, val places: List<SearchPlace> = emptyList()) : SearchPlaces {
        val asked = mutableListOf<String>()

        override suspend fun find(text: String): StapelResult<List<SearchPlace>, StapelError> {
            asked += text
            delay(slow)
            return StapelResult.Ok(places.filter { it.name.startsWith(text, ignoreCase = true) })
        }

        override suspend fun here(): HereAnswer {
            delay(slow)
            return here
        }

        override suspend fun nameOf(area: SearchArea.Around): String? = null
        override fun last(): PlaceChoice? = null
        override fun remember(choice: PlaceChoice?) = Unit
    }

    @Test
    fun theLastNameTypedIsTheOneLookedForAndALateAnswerIsDropped() = runTest {
        val map = Map(slow = 500, places = listOf(north, south))
        val p = SearchPlacePresenter(map, PresenterContext(backgroundScope))
        p.dispatch(SearchPlaceIntent.Type("nor"))
        advanceTimeBy(400.milliseconds)
        p.dispatch(SearchPlaceIntent.Type("sou"))
        advanceTimeBy(2000.milliseconds)
        assertEquals(listOf("nor", "sou"), map.asked)
        assertEquals(listOf(south), p.state.value.found)
        p.dispatch(SearchPlaceIntent.Type("xyz"))
        advanceTimeBy(2000.milliseconds)
        assertTrue(p.state.value.nothing)
    }

    @Test
    fun aPickedPlaceIsChosenWithItsRadiusAndTypingLetsGoOfIt() = runTest {
        val p = SearchPlacePresenter(Map(places = listOf(north)), PresenterContext(backgroundScope), PlaceChoice(south, 50.0))
        assertEquals(PlaceChoice(south, 50.0), p.state.value.choice, "it opens with what is chosen already")
        p.dispatch(SearchPlaceIntent.Pick(north))
        p.dispatch(SearchPlaceIntent.Radius(10.0))
        runCurrent()
        assertEquals(SearchArea.Around(60.0, 30.0, 10.0), p.state.value.choice?.area)
        p.dispatch(SearchPlaceIntent.Type("Northpor"))
        runCurrent()
        assertNull(p.state.value.choice)
    }

    @Test
    fun eachReasonTheDeviceGivesNoPlaceIsKeptApart() = runTest {
        val map = Map()
        val p = SearchPlacePresenter(map, PresenterContext(backgroundScope))
        for (reason in listOf(HereAnswer.Denied, HereAnswer.SwitchedOff, HereAnswer.TimedOut, HereAnswer.NoCity)) {
            map.here = reason
            p.dispatch(SearchPlaceIntent.Here)
            runCurrent()
            assertEquals(reason, p.state.value.trouble)
            assertNull(p.state.value.choice)
        }
        map.here = HereAnswer.Found(north)
        p.dispatch(SearchPlaceIntent.Here)
        runCurrent()
        assertEquals(north, p.state.value.place)
        assertNull(p.state.value.trouble)
    }

    @Test
    fun whatAPersonDoesAfterAskingTheDeviceWins() = runTest {
        val p = SearchPlacePresenter(Map(slow = 5000, here = HereAnswer.Found(north)), PresenterContext(backgroundScope))
        p.dispatch(SearchPlaceIntent.Here)
        runCurrent()
        assertTrue(p.state.value.locating)
        p.dispatch(SearchPlaceIntent.Pick(south))
        advanceTimeBy(6000.milliseconds)
        assertEquals(south, p.state.value.place)
    }
}
