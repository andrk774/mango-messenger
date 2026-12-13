package com.mango.messenger.ui.tasks

/** An assignment can end without changing the user's group membership. */
internal fun taskHistoryAction(type: String, actorId: String?, assigneeId: String?): String = when (type) {
    "UNASSIGNED" -> if (!actorId.isNullOrBlank() && actorId == assigneeId) "покинул(а) задачу" else "снял(а) исполнителя"
    "ASSIGNED" -> if (!actorId.isNullOrBlank() && actorId == assigneeId) "взял(а) задачу" else "назначил(а) исполнителя"
    "CREATED" -> "создал(а) задачу"
    "TITLE_CHANGED" -> "изменил(а) название"
    "DESCRIPTION_CHANGED" -> "изменил(а) описание"
    "STATUS_CHANGED" -> "изменил(а) статус"
    "PRIORITY_CHANGED" -> "изменил(а) приоритет"
    "DUE_DATE_CHANGED" -> "изменил(а) срок"
    "REMINDER_CHANGED" -> "изменил(а) напоминание"
    "COMMENT_ADDED" -> "оставил(а) комментарий"
    "EDIT_REJECTED" -> "изменение отклонено из-за конфликта"
    "DELETED" -> "удалил(а) задачу"
    else -> "обновил(а) задачу"
}
