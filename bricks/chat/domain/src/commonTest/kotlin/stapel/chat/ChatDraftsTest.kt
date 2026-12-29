package stapel.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatDraftsTest {
    @Test
    fun whatWasTypedWaitsForItsAccountUnlessThePersonSignedOutOrAnotherCame() {
        for (then in listOf("ended by itself", "signed out", "another account")) {
            var viewer: String? = "a"
            val drafts = ChatDrafts { viewer }
            drafts["a", "c1"] = ChatDraft("hello")
            viewer = null
            assertNull(drafts["a", "c1"], "nobody is signed in")
            drafts[null, "c1"] = ChatDraft("")
            if (then == "signed out") drafts.forget("a")
            if (then == "another account") {
                viewer = "b"
                assertNull(drafts["b", "c1"])
            }
            viewer = "a"
            assertEquals("hello".takeIf { then == "ended by itself" }, drafts["a", "c1"]?.text, then)
        }
    }
}
