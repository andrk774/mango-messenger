package com.mango.messenger.ui.tasks

import com.mango.core.model.*

internal fun filterTaskList(tasks: List<Task>, direction: Int, incoming: Set<TaskId>, userId: String?,
                            query: String, status: TaskStatus?, archived: Boolean): List<Task> = tasks.filter {
    (if (status != null) it.status == status else it.status.isTerminal == archived) &&
        (direction == 0 || direction == 1 && it.id in incoming || direction == 2 && it.createdBy.value == userId) &&
        (query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) || it.description.orEmpty().contains(query.trim(), ignoreCase = true))
}
