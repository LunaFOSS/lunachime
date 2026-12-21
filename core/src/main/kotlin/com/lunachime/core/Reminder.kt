package com.lunachime.core

const val MAX_REMINDERS = 200
const val MAX_REMINDER_TITLE_LENGTH = 120

data class Reminder(
    val id: String = newId(),
    val title: String,
    val dueAt: Long,
    val completed: Boolean = false,
    val noticeHandled: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "Empty reminder ID" }
        require(title.isNotBlank() && title.length <= MAX_REMINDER_TITLE_LENGTH) { "Invalid reminder title" }
        require(dueAt > 0) { "Invalid reminder time" }
    }
}
