package com.example.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager
import java.time.LocalDate
import java.time.ZoneId

/**
 * The buttons on a reminder do what they say, whatever the reminder settings are (2027-01-01). "Send a test reminder"
 * works with reminders switched off, and there its Dismiss left the full-screen alarm ringing and its "Not today" moved
 * no topic: the receiver took every tap for an alarm that should not have fired.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReminderActionsTest {

    private val day = 86_400_000L
    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()
    private val settings get() = app.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)
    private val nm get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val alarms get() = shadowOf(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms

    @Before fun grant() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun tap(action: String) {
        app.sendBroadcast(Intent(app, ReviewReminderReceiver::class.java).setAction(action))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun dueReview(title: String): Long {
        val now = System.currentTimeMillis()
        return app.repository.insertUnit(
            StudyUnitEntity(
                title = title, studyType = "Topic", stability = 3.0, difficulty = 5.0, retrievability = 0.9, state = "Building",
                studiedAt = now - 30 * day, lastReviewedAt = now - 5 * day, nextReviewAt = now - 2 * day, modelDueAt = now - 2 * day,
                currentIntervalDays = 3.0, reviewCount = 2, memoryModel = "FSRS-6",
            )
        )
    }

    private suspend fun waitFor(type: String) {
        repeat(100) {
            if (app.database.eventLogDao().getAll().any { it.type == type }) return
            Thread.sleep(50)
        }
        error("no $type event")
    }

    @Test
    fun `with reminders off, Dismiss on a test reminder stops the full-screen alarm`() {
        settings.edit(commit = true) { putBoolean("daily_reminder", false) }
        val ringer = Robolectric.buildActivity(AlarmRingActivity::class.java).setup()
        assertFalse(ringer.get().isFinishing)
        tap(NotificationScheduler.ACTION_DISMISS)
        assertTrue("it rang on", ringer.get().isFinishing)
    }

    @Test
    fun `with reminders off, Not today on a test reminder moves the day's reviews and arms nothing`() = runBlocking {
        val ids = listOf(dueReview("A"), dueReview("B"))
        settings.edit(commit = true) { putBoolean("daily_reminder", false) }
        tap(NotificationScheduler.ACTION_NOT_TODAY)
        waitFor("PROCRASTINATE_ALL")
        val tomorrow = LocalDate.now().plusDays(1).atTime(8, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        for (id in ids) assertEquals(tomorrow, app.repository.getUnitById(id)!!.nextReviewAt)
        // The receiver's thread re-arms after the event: give it time to arm something it should not.
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("off means off", emptyList<Any>(), alarms.toList())
    }

    @Test
    fun `Not today answers a ringing alarm`() = runBlocking {
        dueReview("A")
        val ringer = Robolectric.buildActivity(AlarmRingActivity::class.java).setup()
        tap(NotificationScheduler.ACTION_NOT_TODAY)
        assertTrue("the ringer under the shade rang on", ringer.get().isFinishing)
        waitFor("PROCRASTINATE_ALL")
    }

    @Test
    fun `a test sent with reminders off offers no snooze that could not come back`() = runBlocking {
        dueReview("A")
        fun labels(): List<String> {
            NotificationScheduler.showReviewNotification(app, markShown = false, source = "test")
            return nm.activeNotifications.single { it.id == NotificationScheduler.NOTIFICATION_ID }.notification.actions.map { it.title.toString() }
        }
        val snooze = setOf("This evening", "Tomorrow")
        assertEquals(1, labels().count { it in snooze })
        settings.edit(commit = true) { putBoolean("daily_reminder", false) }
        assertEquals(0, labels().count { it in snooze })
        assertTrue("the others stay", labels().containsAll(listOf("Review now", "Not today")))
    }

    /** Full-screen access, which Robolectric's Android 16 refuses. */
    @Implements(NotificationManager::class)
    class FullScreenAllowed : ShadowNotificationManager() {
        @Implementation
        fun canUseFullScreenIntent(): Boolean = true
    }

    @Test
    @Config(shadows = [FullScreenAllowed::class])
    fun `in alarm mode the health check looks at the alarm channel`() {
        settings.edit(commit = true) { putBoolean("alarm_enabled", true) }
        NotificationScheduler.createNotificationChannel(app)
        NotificationScheduler.createAlarmChannel(app)
        assertTrue(NotificationScheduler.alarmModeActive(app))
        assertTrue(NotificationScheduler.isReminderChannelEnabled(app))
        nm.notificationChannels.single { !it.id.startsWith("medreview_reminder") && "alarm" in it.id }.importance = NotificationManager.IMPORTANCE_NONE
        assertFalse("green while nothing could appear", NotificationScheduler.isReminderChannelEnabled(app))
        settings.edit(commit = true) { putBoolean("alarm_silenced", true) }
        assertTrue("silenced, it goes to the ordinary channel, which is on", NotificationScheduler.isReminderChannelEnabled(app))
    }
}
