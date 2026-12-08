package stapel.network

import stapel.di.SessionRequirement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionWiringTest {
    private val chat = SessionRequirement("stapel-chat")

    @Test
    fun sessionsAreWholeWhateverTheLibrariesNeed() {
        assertNull(sessionWiringProblem(SessionSupport.Sessions, listOf(chat)))
    }

    @Test
    fun noDeclarationFailsAndNamesTheLibrariesAndBothFixes() {
        val text = sessionWiringProblem(null, listOf(chat))!!
        assertTrue("stapel-chat" in text && "sessionModule()" in text && "noSessionsModule()" in text, text)
        assertTrue("sessionModule()" in sessionWiringProblem(null, emptyList())!!, "silence is never a default, even with nothing protected")
    }

    @Test
    fun declaredNoSessionsFailsOnlyBesideALibraryThatNeedsOne() {
        assertNull(sessionWiringProblem(SessionSupport.NoSessions, emptyList()))
        val text = sessionWiringProblem(SessionSupport.NoSessions, listOf(chat))!!
        assertEquals(true, "stapel-chat" in text, text)
    }
}
