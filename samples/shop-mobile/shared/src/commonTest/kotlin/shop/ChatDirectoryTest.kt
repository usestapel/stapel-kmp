package shop

import stapel.profiles.model.Person
import kotlin.test.Test
import kotlin.test.assertEquals

/** The people picker's list from the profiles brick's following and followers. */
class ChatDirectoryTest {
    @Test
    fun aPersonInBothListsIsShownOnceAndAnUnnamedOneOnlyWithoutAQuery() {
        val people = listOf(Person("u1", null), Person("u2", null), Person("u1", null))
        assertEquals(listOf("u1", "u2"), contactsMatching(people, " ").map { it.userId })
        assertEquals(emptyList(), contactsMatching(people, "ana"))
    }
}
