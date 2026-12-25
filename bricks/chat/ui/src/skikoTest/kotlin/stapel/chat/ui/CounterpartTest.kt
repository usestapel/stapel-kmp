package stapel.chat.ui

import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.api.model.ConversationResponseMembership
import stapel.chat.api.model.ParticipantResponse
import stapel.chat.api.model.ParticipantResponseRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Who a conversation is "with": the header's presence and the picture of the header and of the list row. */
class CounterpartTest {
    private val two = conversation()
    private val three = two.copy(participants = two.participants.orEmpty() + ParticipantResponse("u-third", ParticipantResponseRole.Member, 0))

    @Test
    fun aDirectConversationIsWithTheOtherPerson() {
        assertEquals(ANA, two.counterpart(ME)?.userId)
    }

    @Test
    fun aSupportConversationOfTwoShowsWhoAnswers() {
        assertEquals(ANA, two.copy(kind = ConversationResponseKind.Support).counterpart(ME)?.userId)
        assertNull(three.copy(kind = ConversationResponseKind.Support).counterpart(ME))
    }

    @Test
    fun aGroupOfTwoAndAKindUnknownHereAreRooms() {
        assertNull(two.copy(kind = ConversationResponseKind.Group).counterpart(ME))
        assertNull(two.copy(kind = ConversationResponseKind.Unknown("broadcast")).counterpart(ME))
    }

    @Test
    fun aScopeRoomIsNeverAPersonWhateverItsKind() {
        for (kind in ConversationResponseKind.known) {
            assertNull(two.copy(kind = kind, membership = ConversationResponseMembership.Scope).counterpart(ME), kind.wire)
        }
        assertEquals(ANA, two.copy(kind = ConversationResponseKind.Support, membership = ConversationResponseMembership.Explicit).counterpart(ME)?.userId)
    }
}
