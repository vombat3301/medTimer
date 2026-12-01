package com.futsch1.medtimer.feature.reminders

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.futsch1.medtimer.core.common.LogTags
import com.futsch1.medtimer.core.datastore.PreferencesDataSource
import com.futsch1.medtimer.core.domain.model.ReminderEvent
import com.futsch1.medtimer.core.domain.repository.ReminderEventRepository
import com.futsch1.medtimer.feature.reminders.api.notificationData.ReminderNotificationData
import com.futsch1.medtimer.feature.reminders.notificationData.ReminderNotification
import com.futsch1.medtimer.feature.reminders.notificationData.ReminderNotificationFactory
import com.futsch1.medtimer.feature.reminders.alarm.AlarmPlayback
import com.futsch1.medtimer.feature.reminders.notificationData.effectiveShowAsAlarm
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

@Singleton
class ReminderNotificationProcessor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val notifications: Notifications,
    val notificationProcessor: NotificationProcessor,
    val repeatProcessor: RepeatProcessor,
    private val reminderNotificationFactory: ReminderNotificationFactory,
    private val reminderEventRepository: ReminderEventRepository,
    private val preferencesDataSource: PreferencesDataSource,
    private val alarmPlayback: AlarmPlayback
) {
    private val deliveryMutex = Mutex()

    suspend fun processReminders(data: ReminderNotificationData) = deliveryMutex.withLock {
        if (!data.valid) return@withLock
        if (data.reminderIds.size > 1 && data.reminderEventIds.all { it == 0 } && !preferencesDataSource.preferences.value.combineNotifications) {
            for (id in data.reminderIds) {
                processBatch(ReminderNotificationData(data.remindInstant, listOf(id), listOf(0)))
            }
        } else {
            processBatch(data)
        }
    }

    private suspend fun processBatch(data: ReminderNotificationData) {
        // A scheduler wakeup and a previously dispatched primary broadcast may race.
        // An existing event can ring again only through an explicit repeat/snooze.
        val fresh = data.reminderIds.indices.filter { i ->
            data.reminderEventIds.getOrNull(i) != 0 || reminderEventRepository.fetch(data.reminderIds[i], data.remindInstant.epochSecond) == null
        }
        val reminderNotificationData = if (fresh.size == data.reminderIds.size) data else ReminderNotificationData(
            data.remindInstant, fresh.map { data.reminderIds[it] }, fresh.map { data.reminderEventIds[it] }, data.notificationId
        )
        // Create reminder events and filter those that are already processed
        val reminderNotification =
            reminderNotificationFactory.create(reminderNotificationData)?.filterAlreadyProcessed() ?: return

        val nonTakenReminderNotification = handleAutomaticallyTaken(reminderNotification)
        if (nonTakenReminderNotification.reminderNotificationParts.isEmpty()) {
            Log.d(LogTags.REMINDER, "No reminders left to process in $nonTakenReminderNotification")
        } else {
            Log.d(LogTags.REMINDER, "Processing reminder notification $nonTakenReminderNotification")
            notificationAction(nonTakenReminderNotification)
        }
    }

    private suspend fun handleAutomaticallyTaken(reminderNotification: ReminderNotification): ReminderNotification {
        for (reminderNotificationPart in reminderNotification.reminderNotificationParts) {
            if (reminderNotificationPart.reminder.automaticallyTaken) {
                notificationProcessor.setReminderEventStatus(
                    ReminderEvent.ReminderStatus.TAKEN,
                    listOf(reminderNotificationPart.reminderEvent)
                )
                Log.i(
                    LogTags.REMINDER,
                    String.format(
                        "Mark reminder reID %d as automatically taken for %s",
                        reminderNotificationPart.reminderEvent.reminderEventId,
                        reminderNotificationPart.reminderEvent.medicineName
                    )
                )
            }
        }
        return reminderNotification.filterAutomaticallyTaken()
    }

    private suspend fun notificationAction(reminderNotification: ReminderNotification) {
        if (reminderNotification.reminderNotificationData.notificationId != -1) {
            notificationProcessor.cancelNotification(reminderNotification.reminderNotificationData.notificationId)
        }

        val alarmEvents = reminderNotification.reminderNotificationParts.filter { it.effectiveShowAsAlarm() }.map { it.reminderEvent.reminderEventId }
        val ringing = alarmEvents.isNotEmpty() && alarmPlayback.ring(alarmEvents)
        showNotification(reminderNotification, ringing)

        // Schedule remaining repeats for all reminders
        val remainingRepeats = reminderNotification.reminderNotificationParts[0].reminderEvent.remainingRepeats
        if (remainingRepeats != 0 && preferencesDataSource.preferences.value.repeatReminders) {
            repeatProcessor.processRepeat(
                reminderNotification.reminderNotificationData,
                preferencesDataSource.preferences.value.repeatDelay
            )
        }
    }

    private suspend fun showNotification(reminderNotification: ReminderNotification, ringing: Boolean) {
        if (canShowNotifications()) {
            val notificationId =
                notifications.showNotification(
                    reminderNotification, alarmIsRinging = ringing
                )

            for (notificationReminderEvent in reminderNotification.reminderNotificationParts) {
                reminderEventRepository.update(notificationReminderEvent.reminderEvent.copy(notificationId = notificationId))
            }
        }
    }

    private fun canShowNotifications(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}
