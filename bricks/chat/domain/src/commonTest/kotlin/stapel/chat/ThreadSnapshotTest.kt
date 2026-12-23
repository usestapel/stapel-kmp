package stapel.chat

import stapel.chat.internal.ChatSocket
import stapel.chat.model.toChatMessage
import stapel.chat.thread.ThreadSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThreadSnapshotTest {
    private val empty = ThreadSnapshot(CONV)

    @Test
    fun messagesAreOrderedByPayloadSeqWhateverOrderTheyArrive() {
        val s = empty.upsertAll(listOf(rest(3), rest(1), rest(2)).map { it.toChatMessage() })
        assertEquals(listOf(1L, 2L, 3L), s.messages.map { it.seq })
    }

    @Test
    fun anEditKeepsItsPlaceAndOnlyMovesTheCursor() {
        val s = empty.upsertAll(listOf(rest(1), rest(2), rest(3)).map { it.toChatMessage() })
            .upsert(ChatSocket.message(wire(seq = 1, revSeq = 9, body = "edited"))!!, envelopeSeq = 9)
        assertEquals(listOf("m1", "m2", "m3"), s.messages.map { it.id })
        assertEquals("edited", s.messages.first().body)
        assertEquals(9L, s.cursor)
    }

    @Test
    fun anOlderRevisionNeverOverwritesANewerOne() {
        val s = empty.upsert(rest(1, revSeq = 9, body = "new").toChatMessage()).upsert(rest(1, revSeq = 1, body = "old").toChatMessage())
        assertEquals("new", s.messages.single().body)
    }

    @Test
    fun aTombstonePurgesItsIdForGood() {
        val s = empty.upsertAll(listOf(rest(1), rest(2)).map { it.toChatMessage() })
            .upsert(ChatSocket.message(wire(seq = 1, revSeq = 5, deleted = true))!!, envelopeSeq = 5)
        assertEquals(listOf("m2"), s.messages.map { it.id })
        // A history page fetched before the delete lands afterwards: the purged id stays gone.
        val late = s.upsert(rest(1).toChatMessage())
        assertEquals(listOf("m2"), late.messages.map { it.id })
        assertTrue("m1" in late.purged)
    }

    @Test
    fun theCursorOnlyMovesForward() {
        val s = empty.upsert(rest(4).toChatMessage(), envelopeSeq = 7).upsert(rest(5).toChatMessage(), envelopeSeq = 6)
        assertEquals(7L, s.cursor)
        assertEquals(listOf(4L, 5L), s.messages.map { it.seq })
    }

    @Test
    fun markersNeverMoveBack() {
        val s = empty.copy(conversation = conversation()).withRead(PEER, 5).withRead(PEER, 3).withDelivered(PEER, 4).withDelivered(PEER, 2)
        val peer = s.conversation!!.participants!!.first { it.userId == PEER }
        assertEquals(5, peer.lastReadSeq)
        assertEquals(4, peer.lastDeliveredSeq)
    }

    @Test
    fun theSocketShapeAndTheRestShapeBecomeTheSameMessage() {
        val fromSocket = ChatSocket.message(wire(seq = 12, revSeq = 19, clientMsgId = "c-7"))!!
        assertEquals("m12", fromSocket.id)
        assertEquals(12L, fromSocket.seq)
        assertEquals(19L, fromSocket.revSeq)
        assertEquals("c-7", fromSocket.clientMsgId)
        assertEquals(rest(12, revSeq = 19, clientMsgId = "c-7").toChatMessage().copy(edited = true), fromSocket)
    }

    @Test
    fun aConversationRowReadLateNeverMovesAMarkerBack() {
        val held = ThreadSnapshot(CONV, conversation = conversation(lastSeq = 9, myRead = 8, peerRead = 7)).withDelivered(PEER, 9)
        val merged = held.withConversation(conversation(lastSeq = 9, myRead = 3, peerRead = 5))
        assertEquals(8L, merged.readMarker(ME))
        assertEquals(7L, merged.readMarker(PEER))
        assertEquals(9, merged.conversation?.participants?.single { it.userId == PEER }?.lastDeliveredSeq)
        assertEquals(9L, held.withConversation(conversation(peerRead = 9)).readMarker(PEER), "a newer row moves it forward")
    }
}
