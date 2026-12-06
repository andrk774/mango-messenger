package com.mango.messenger.ui.tasks

import com.mango.core.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TaskListFilterTest {
    private fun task(id: String, status: TaskStatus, creator: String = "me") = Task(
        id = TaskId(id), title = "Подготовить $id", status = status, priority = TaskPriority.MEDIUM,
        createdBy = UserId(creator), createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH)
    private val tasks = listOf(task("one",TaskStatus.TODO),task("two",TaskStatus.IN_PROGRESS,"friend"),
        task("three",TaskStatus.DONE),task("four",TaskStatus.CANCELLED,"friend"))
    @Test fun `active and archive partition without losing cancelled tasks`() {
        val active=filterTaskList(tasks,0,emptySet(),"me","",null,false)
        val archive=filterTaskList(tasks,0,emptySet(),"me","",null,true)
        assertEquals(listOf("one","two"),active.map {it.id.value})
        assertEquals(listOf("three","four"),archive.map {it.id.value})
    }
    @Test fun `direction search and status apply together`() {
        assertEquals(listOf("two"),filterTaskList(tasks,1,setOf(TaskId("two")),"me"," TWO ",TaskStatus.IN_PROGRESS,false).map {it.id.value})
        assertEquals(listOf("three"),filterTaskList(tasks,2,emptySet(),"me","",null,true).map {it.id.value})
        assertTrue(filterTaskList(tasks,2,emptySet(),"me","two",null,false).isEmpty())
    }
}
