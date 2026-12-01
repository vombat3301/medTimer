package com.futsch1.medtimer.feature.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.futsch1.medtimer.core.common.LogTags
import com.futsch1.medtimer.core.common.time.TimeAccess
import com.futsch1.medtimer.core.datastore.PreferencesDataSource
import com.futsch1.medtimer.feature.reminders.ReminderProcessorBroadcastReceiver.Companion.receiverPermission
import com.futsch1.medtimer.feature.reminders.api.notificationData.ReminderNotificationData
import com.futsch1.medtimer.feature.reminders.notificationData.toPendingIntent
import com.futsch1.medtimer.feature.reminders.api.notificationData.writeTo
import com.futsch1.medtimer.feature.reminders.widgets.WidgetUpdateReceiver
import com.futsch1.medtimer.core.domain.repository.MedicineRepository
import com.futsch1.medtimer.core.domain.repository.ReminderRepository
import com.futsch1.medtimer.feature.reminders.notificationData.ringsAsAlarm
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject

class AlarmProcessor @Inject constructor(
    @param:ApplicationContext
    private val context: Context,
    private val alarmManager: AlarmManager,
    private val timeAccess: TimeAccess,
    private val preferencesDataSource: PreferencesDataSource,
    private val reminders: ReminderRepository,
    private val medicines: MedicineRepository
) {

    // Slot 0 — owns the next-scheduled-reminder alarm.
    // AlarmManager.set with same PendingIntent atomically replaces, so no explicit cancel.
    suspend fun setNextReminderAlarm(
        scheduledReminderNotificationData: ReminderNotificationData,
        reminderNotificationProcessor: ReminderNotificationProcessor,
        alarmClock: Boolean
    ): Boolean {
        scheduledReminderNotificationData.remindInstant = adjustTimestamp(timeAccess, scheduledReminderNotificationData.remindInstant)

        if (!scheduledReminderNotificationData.remindInstant.isAfter(timeAccess.now())) {
            Log.i(
                LogTags.REMINDER,
                String.format("Show reminder notification now: %s", scheduledReminderNotificationData)
            )
            reminderNotificationProcessor.processReminders(scheduledReminderNotificationData)
            return false
        }

        scheduleAlarm(scheduledReminderNotificationData.remindInstant, scheduledReminderNotificationData.toPendingIntent(context), alarmClock)

        Log.i(
            LogTags.REMINDER,
            String.format("Set alarm for reminder notification: %s", scheduledReminderNotificationData)
        )

        updateNextReminderWidget()

        return true
    }

    // Per-event slots — snooze/repeat/show/location-snooze. Leaves slot 0 untouched.
    suspend fun setSecondaryAlarm(reminderNotificationData: ReminderNotificationData): Boolean {
        lastSecondaryAlarmForTests = reminderNotificationData.remindInstant
        reminderNotificationData.remindInstant = adjustTimestamp(timeAccess, reminderNotificationData.remindInstant)

        for (reminderEventId in reminderNotificationData.reminderEventIds) {
            if (reminderEventId != 0) {
                cancelPendingReminderNotifications(reminderEventId)
            }
        }

        if (!reminderNotificationData.remindInstant.isAfter(timeAccess.now())) {
            Log.i(
                LogTags.REMINDER,
                String.format("Show reminder notification now: %s", reminderNotificationData)
            )
            val reminderIntent = getReminderAction(context)
            reminderNotificationData.writeTo(reminderIntent)
            context.sendBroadcast(reminderIntent, receiverPermission(context))
            return false
        }

        val alarmClock = reminderNotificationData.reminderIds.any { id ->
            val reminder = reminders.fetch(id) ?: return@any false
            medicines.fetch(reminder.medicineRelId)?.let { reminder.ringsAsAlarm(it) } == true
        }
        scheduleAlarm(reminderNotificationData.remindInstant, reminderNotificationData.toPendingIntent(context), alarmClock)

        Log.i(
            LogTags.REMINDER,
            String.format("Set secondary alarm for reminder notification: %s", reminderNotificationData)
        )

        updateNextReminderWidget()

        return true
    }

    // A delayed ordinary reminder must not hold up the next alarm-clock dose. This second
    // slot wakes the scheduler to reconcile due events under its usual scheduling lock.
    fun setNextAlarmClockWakeup(instant: Instant?) {
        val intent = PendingIntent.getBroadcast(context, 0, getRequestScheduleIntent(context), PendingIntent.FLAG_IMMUTABLE)
        if (instant == null) alarmManager.cancel(intent) else scheduleAlarm(instant, intent, alarmClock = true)
    }

    private fun scheduleAlarm(instant: Instant, pendingIntent: PendingIntent, alarmClock: Boolean) {
        val at = instant.toEpochMilli()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
            if (alarmClock) {
                val open = Intent(Intent.ACTION_MAIN).setClassName(context, "com.futsch1.medtimer.MainActivity")
                val show = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pendingIntent)
                return
            }
            if (preferencesDataSource.preferences.value.exactReminders) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent)
                return
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent)
    }

    fun cancelNextReminder() {
        val intent = getReminderAction(context)
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        alarmManager.cancel(pendingIntent)
    }

    fun cancelPendingReminderNotifications(reminderEventId: Int) {
        alarmManager.cancel(
            PendingIntent.getBroadcast(
                context, reminderEventId,
                getReminderAction(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        Log.d(LogTags.REMINDER, "Cancel pending reminder notification alarms for reID $reminderEventId")
    }

    fun cancelPendingReminderNotifications(reminderNotificationData: ReminderNotificationData) {
        for (id in reminderNotificationData.reminderEventIds) {
            cancelPendingReminderNotifications(id)
        }
    }

    private fun updateNextReminderWidget() {
        val intent = Intent(context, WidgetUpdateReceiver::class.java).apply {
            action = "com.futsch1.medtimer.NEXT_REMINDER_WIDGET_UPDATE"
        }

        context.sendBroadcast(intent, receiverPermission(context))
    }

    companion object {
        fun adjustTimestamp(timeAccess: TimeAccess, instant: Instant): Instant {
            return if (delay >= 0) {
                Log.d(LogTags.REMINDER, "Debug schedule reminder in $delay milliseconds")
                val instantDebug = timeAccess.now().plusMillis(delay)
                repeats -= 1
                if (repeats < 0) {
                    delay = -1
                }
                instantDebug
            } else {
                instant
            }
        }

        var delay: Long = -1
        var repeats: Int = -1

        /**
         * Test-only seam: the time the last per-event alarm (a snooze, a repeat) was asked for, before
         * [adjustTimestamp] moves it, so a test can check the interval without waiting it out.
         */
        @Volatile
        var lastSecondaryAlarmForTests: Instant? = null
    }
}
