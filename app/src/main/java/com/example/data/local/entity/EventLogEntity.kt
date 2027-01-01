package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A lightweight audit trail (added in DB v2). Procrastinate / "not today" / redistribute / snooze were
 * previously invisible in the exported data, so we couldn't tell whether a user was actually keeping up or
 * silently pushing everything forward. Since then it also holds what a later analysis needs and a review's own
 * row cannot tell: the forecast a review was made with, corrections, reminders, the phone's builds and zones.
 */
@Entity(
    tableName = "event_logs",
    indices = [androidx.room.Index(value = ["type"], name = "index_event_logs_type")],
)
data class EventLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long = System.currentTimeMillis(),
    // STUDY_ACTION | PROCRASTINATE | PROCRASTINATE_ALL | REDISTRIBUTE ("Spread out", until 2026-10-09) | SNOOZE | MERGE | NOTIF_SHOWN |
    // PROJECTION_FAILED | MISSED_REMINDER_REPORT | PERSONAL_MODEL | PERSONAL_MODEL_FAILED | PERSONAL_MODEL_OFF |
    // PERSONAL_MODEL_DISCARDED | PERSONAL_MODEL_RETIRED (an active set with its grades out of order, at refresh) |
    // REMINDER_FIRED (every reminder alarm, ReminderTelemetry) | REMINDERS_ON | REMINDERS_OFF (the Settings switch) |
    // APP_OPENED (from a reminder, a topic's notification, the alarm or the widget) |
    // TOPIC_NOTIFICATION_HIDDEN (a topic's notification swiped away: com.example.notifications.TopicNotifications) |
    // REVIEW_FORECAST (the prediction a review was made with, never rewritten: com.example.data.ReviewForecast) |
    // RATING_CORRECTED (com.example.data.RecomputedPredictions) |
    // REVIEW_DATE_CORRECTED (the day a logged review happened, moved: log, upto, from, to, zone) |
    // DAILY_SNAPSHOT (the day's load, once a day: com.example.data.DailySnapshot) |
    // APP_VERSION (the first run of a new build: code, name, previous code; com.example.data.AppVersionLog) |
    // TIME_ZONE (the phone's zone, when it changes: com.example.data.TimeZoneLog) |
    // SETTINGS_CHANGED (the daily limit, the retention target or the reminder time: com.example.data.SettingsChangeLog)
    val type: String,
    val unitId: Long? = null,
    val detail: String? = null,
)
