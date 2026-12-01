package com.futsch1.medtimer.feature.reminders

import android.util.Log
import com.futsch1.medtimer.core.common.LogTags
import com.futsch1.medtimer.core.common.time.TimeAccess
import com.futsch1.medtimer.core.datastore.PreferencesDataSource
import com.futsch1.medtimer.core.domain.repository.MedicineRepository
import com.futsch1.medtimer.core.domain.repository.ReminderEventRepository
import com.futsch1.medtimer.feature.reminders.api.notificationData.ReminderNotificationData
import com.futsch1.medtimer.feature.reminders.api.scheduling.ReminderScheduler
import com.futsch1.medtimer.feature.reminders.notificationData.ringsAsAlarm
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScheduleNextReminderNotificationProcessor @Inject constructor(
    private val alarmProcessor: AlarmProcessor,
    private val reminderNotificationProcessor: ReminderNotificationProcessor,
    private val medicineRepository: MedicineRepository,
    private val reminderEventRepository: ReminderEventRepository,
    private val timeAccess: TimeAccess,
    private val preferencesDataSource: PreferencesDataSource,
    private val simulatedRemindersRepository: SimulatedRemindersRepository
) {
    private val mutex = Mutex()

    suspend fun scheduleNextReminder() {
        simulatedRemindersRepository.triggerCalculation()
        mutex.withLock {
            var futureReminderScheduled = false
            val medicines = medicineRepository.getAll()

            while (!futureReminderScheduled) {
                val reminderEvents = reminderEventRepository.getForScheduling(medicines)
                Log.d(
                    LogTags.REMINDER,
                    "Schedule next reminders, considering events ${reminderEvents.map { it.reminderEventId }}"
                )

                val scheduledReminders =
                    ReminderScheduler(timeAccess, preferencesDataSource).schedule(
                        medicines,
                        reminderEvents
                    )
                val batches = if (preferencesDataSource.preferences.value.combineNotifications) {
                    scheduledReminders.groupBy { it.timestamp.epochSecond / 60 }.values
                } else {
                    scheduledReminders.map { listOf(it) }
                }
                val (clocks, ordinary) = batches.partition { batch -> batch.any { it.reminder.ringsAsAlarm(it.medicine) } }
                // Wake once for all clocks at the same instant. Re-arming a second
                // due clock from the first one's callback adds Android's minimum lead time.
                val clock = clocks.firstOrNull()?.let { first ->
                    clocks.takeWhile { it.first().timestamp == first.first().timestamp }.flatten()
                }
                if (clock == null) alarmProcessor.cancelNextReminder(alarmClock = true)
                else alarmProcessor.setNextReminderAlarm(ReminderNotificationData.fromScheduledReminders(clock), reminderNotificationProcessor, alarmClock = true)

                val next = ordinary.firstOrNull()
                if (next == null) {
                    alarmProcessor.cancelNextReminder(alarmClock = false)
                    return
                }
                futureReminderScheduled = alarmProcessor.setNextReminderAlarm(
                    ReminderNotificationData.fromScheduledReminders(next), reminderNotificationProcessor, alarmClock = false
                )
            }
        }
    }
}
