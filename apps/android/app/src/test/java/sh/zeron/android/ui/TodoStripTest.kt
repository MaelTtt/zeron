package sh.zeron.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.zeron_core.TodoItem
import uniffi.zeron_core.TodoStatus

class TodoStripTest {
    private val half = listOf(
        TodoItem("Read", TodoStatus.COMPLETED),
        TodoItem("Plan", TodoStatus.PENDING),
        TodoItem("Build", TodoStatus.IN_PROGRESS),
    )
    private val finished = listOf(TodoItem("Read", TodoStatus.COMPLETED))

    @Test
    fun the_line_names_the_running_step_then_the_next_one() {
        assertEquals(TodoProgress(1, 3, 2, "Build"), TodoProgress.of(half))
        assertEquals("Plan", TodoProgress.of(half.take(2)).current)
        assertEquals("All done", TodoProgress.of(finished).current)
    }

    @Test
    fun a_finished_list_leaves_with_the_turn() {
        assertTrue(todosShown(finished, live = true, dismissed = null))
        assertFalse(todosShown(finished, live = false, dismissed = null))
        assertFalse(todosShown(emptyList(), live = true, dismissed = null))
    }

    @Test
    fun a_dismissed_list_comes_back_only_when_it_changes_or_runs() {
        val dismissed = half.hashCode()
        assertFalse(todosShown(half, live = false, dismissed = dismissed))
        assertTrue(todosShown(half, live = true, dismissed = dismissed))
        assertTrue(todosShown(half.take(2), live = false, dismissed = dismissed))
    }
}
