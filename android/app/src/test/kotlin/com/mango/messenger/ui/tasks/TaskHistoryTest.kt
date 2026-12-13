package com.mango.messenger.ui.tasks

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskHistoryTest {
    @Test fun selfRemoval() {
        assertEquals("покинул(а) задачу", taskHistoryAction("UNASSIGNED", "a", "a"))
    }

    @Test fun removalBySomeoneElse() {
        assertEquals("снял(а) исполнителя", taskHistoryAction("UNASSIGNED", "a", "b"))
        assertEquals("снял(а) исполнителя", taskHistoryAction("UNASSIGNED", null, null))
    }

    @Test fun assignmentAndOtherEvents() {
        assertEquals("взял(а) задачу", taskHistoryAction("ASSIGNED", "b", "b"))
        assertEquals("назначил(а) исполнителя", taskHistoryAction("ASSIGNED", "a", "b"))
        assertEquals("изменил(а) срок", taskHistoryAction("DUE_DATE_CHANGED", null, null))
    }
}
