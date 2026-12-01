package com.futsch1.medtimer.feature.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import com.futsch1.medtimer.core.common.LogTags
import com.futsch1.medtimer.core.common.time.TimeAccess
import com.futsch1.medtimer.core.datastore.PreferencesDataSource
import com.futsch1.medtimer.feature.reminders.ReminderProcessorBroadcastReceiver.Companion.receiverPermission
import com.futsch1.medtimer.feature.reminders.api.notificationData.ReminderNotificationData
import com.futsch1.medtimer.feature.reminders.alarm.AlarmPlaybackService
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

    suspend fun setNextReminderAlarm(
        scheduledReminderNotificationData: ReminderNotificationData,
        reminderNotificationProcessor: ReminderNotificationProcessor,
        alarmClock: Boolean
    ): Boolean {
        scheduledReminderNotificationData.remindInstant = adjustTimestamp(timeAccess, scheduledReminderNotificationData.remindInstant)

        if (!alarmClock && !scheduledReminderNotificationData.remindInstant.isAfter(timeAccess.now())) {
            Log.i(
                LogTags.REMINDER,
                String.format("Show reminder notification now: %s", scheduledReminderNotificationData)
            )
            reminderNotificationProcessor.processReminders(scheduledReminderNotificationData)
            return false
        }

        scheduleAlarm(scheduledReminderNotificationData, if (alarmClock) CLOCK_SLOT else 0, alarmClock)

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

        val alarmClock = reminderNotificationData.reminderIds.any { id ->
            val reminder = reminders.fetch(id) ?: return@any false
            medicines.fetch(reminder.medicineRelId)?.let { reminder.ringsAsAlarm(it) } == true
        }
        if (!alarmClock && !reminderNotificationData.remindInstant.isAfter(timeAccess.now())) {
            Log.i(
                LogTags.REMINDER,
                String.format("Show reminder notification now: %s", reminderNotificationData)
            )
            val reminderIntent = getReminderAction(context)
            reminderNotificationData.writeTo(reminderIntent)
            context.sendBroadcast(reminderIntent, receiverPermission(context))
            return false
        }

        scheduleAlarm(reminderNotificationData, reminderNotificationData.reminderEventIds.first(), alarmClock)

        Log.i(
            LogTags.REMINDER,
            String.format("Set secondary alarm for reminder notification: %s", reminderNotificationData)
        )

        updateNextReminderWidget()

        return true
    }

    private fun scheduleAlarm(data: ReminderNotificationData, slot: Int, alarmClock: Boolean) {
        val at = data.remindInstant.toEpochMilli()
        val exactAccess = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (alarmClock && exactAccess) {
            // PendingIntent identity includes the data URI, but ignores extras. Distinguish
            // a changed batch and a snooze sharing the same wall-clock time as a primary dose.
            val identity = Uri.Builder().scheme("medtimer").authority("alarm").appendPath(slot.toString())
                .appendPath(data.reminderIds.joinToString(",")).build()
            val open = Intent(Intent.ACTION_MAIN, identity).setClassName(context, "com.futsch1.medtimer.MainActivity")
            val show = PendingIntent.getActivity(context, slot, open, PendingIntent.FLAG_IMMUTABLE)
            val armed = if (slot == CLOCK_SLOT) alarmManager.nextAlarmClock else null
            // Replacing an unchanged imminent alarm lets Android's minimum scheduling lead time
            // push it back by seconds. Preserve the actual alarm registered by the OS.
            if (armed != null && armed.triggerTime == at && armed.showIntent == show) return

            val delivery = AlarmPlaybackService.deliveryIntent(context)
            data.writeTo(delivery)
            val operation = PendingIntent.getForegroundService(context, slot, delivery, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            cancelBroadcast(slot) // An Android 12 alarm may previously have used the inexact fallback.
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), operation)
        } else {
            val operation = data.toPendingIntent(context, slot)
            if (exactAccess && preferencesDataSource.preferences.value.exactReminders) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
            }
        }
    }

    private fun cancelBroadcast(slot: Int) {
        PendingIntent.getBroadcast(context, slot, getReminderAction(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
            ?.let(alarmManager::cancel)
    }

    fun cancelNextReminder(alarmClock: Boolean) {
        if (alarmClock) cancelPendingReminderNotifications(CLOCK_SLOT) else cancelBroadcast(0)
    }

    fun cancelPendingReminderNotifications(reminderEventId: Int) {
        cancelBroadcast(reminderEventId)
        PendingIntent.getForegroundService(context, reminderEventId, AlarmPlaybackService.deliveryIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let(alarmManager::cancel)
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
        private const val CLOCK_SLOT = -1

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
