package sh.zeron.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatToolsTest {
    @Test
    fun a_chat_shows_only_the_tabs_it_can_use() {
        assertEquals(ChatTab.entries.toList(), chatTabs(git = true, agents = true, sideChats = true))
        assertEquals(listOf(ChatTab.Chat, ChatTab.SideChats, ChatTab.Terminals), chatTabs(git = false, agents = false, sideChats = true))
        assertEquals(listOf(ChatTab.Chat, ChatTab.Changes, ChatTab.History, ChatTab.Terminals), chatTabs(git = true, agents = false, sideChats = false))
    }

    @Test
    fun tabs_lose_their_names_only_as_far_as_needed_and_never_the_open_one() {
        val named = listOf(50f, 90f, 70f)
        val brief = listOf(30f, 40f, 30f)
        assertEquals(emptySet<Int>(), briefTabs(named, brief, listOf(5, 3, 2), 210f))
        assertEquals(setOf(2), briefTabs(named, brief, listOf(5, 3, 2), 200f))
        assertEquals(setOf(1), briefTabs(named, brief, listOf(5, 3, Int.MAX_VALUE), 200f))
        assertEquals(setOf(0, 1), briefTabs(named, brief, listOf(5, 3, Int.MAX_VALUE), 10f))
    }

    @Test
    fun another_terminal_is_never_one_already_asked_for() {
        assertNotEquals(newTerminal(), newTerminal())
    }

    @Test
    fun a_page_opened_from_the_chat_replaces_the_one_beside_it() {
        val shell = TabletShellState()
        shell.select("chat")
        shell.show("chat", InspectorPage.SideChat("a"))
        shell.push(InspectorPage.Terminal(null, "a"))
        shell.show("chat", InspectorPage.SideChat("b"))
        assertEquals(listOf<InspectorPage>(InspectorPage.SideChat("b")), shell.inspector.toList())
        shell.pop()
        assertTrue(!shell.inspectorShown)
    }

    @Test
    fun going_to_another_chat_puts_away_what_was_beside_the_last() {
        val shell = TabletShellState()
        shell.select("one")
        shell.show("one", InspectorPage.SideChat("a"))
        shell.select("two")
        assertNull(shell.inspectorChat)
        assertTrue(shell.inspector.isEmpty())
    }
}
