package com.futsch1.medtimer.processortests

import android.app.AlarmManager
import android.app.PendingIntent
import com.futsch1.medtimer.core.domain.model.UserPreferences
import com.futsch1.medtimer.feature.reminders.AlarmProcessor
import com.futsch1.medtimer.core.common.time.TimeAccess
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.Mockito.verifyNoInteractions
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [36])
class AlarmProcessorTest {
    private val timeAccess = object : TimeAccess {
        override fun systemZone(): ZoneId = ZoneId.of("UTC")
        override fun localDate(): LocalDate = LocalDate.ofEpochDay(0)
        override fun now(): Instant = Instant.ofEpochSecond(0)
    }

    @Test
    fun exactAlarms() {
        val reminderContext = TestReminderContext()
        reminderContext.userPreferences = UserPreferences.default().copy(exactReminders = true)
        val processedNotificationData = fillWithTwoReminders(reminderContext)
        processedNotificationData.remindInstant = processedNotificationData.remindInstant.plusSeconds(10)

        runBlocking {
            AlarmProcessor(
                reminderContext.contextMock,
                reminderContext.alarmManagerMock,
                timeAccess,
                reminderContext.preferencesDataSourceMock,
                reminderContext.repositoryFakes.reminderRepositoryMock,
                reminderContext.repositoryFakes.medicineRepositoryMock
            ).setSecondaryAlarm(
                processedNotificationData
            )
        }

        verify(reminderContext.alarmManagerMock, times(1)).setExactAndAllowWhileIdle(
            anyInt(),
            anyLong(),
            any()
        )
    }

    @Test
    fun ordinaryRemindersCanStillOptOutOfExactTiming() = runBlocking {
        val fixture = TestReminderContext()
        fixture.userPreferences = UserPreferences.default().copy(exactReminders = false)
        val data = fillWithOneReminder(fixture).apply { remindInstant = Instant.ofEpochSecond(30) }
        alarmProcessor(fixture).setNextReminderAlarm(data, mock(), alarmClock = false)
        verify(fixture.alarmManagerMock).setAndAllowWhileIdle(anyInt(), org.mockito.ArgumentMatchers.eq(30_000L), any())
    }

    @Test
    fun snoozedAlarmUsesSystemClockWithOrdinaryExactRemindersDisabled() = runBlocking {
        val fixture = TestReminderContext()
        fixture.userPreferences = UserPreferences.default().copy(exactReminders = false)
        val data = fillWithTwoReminders(fixture)
        fixture.repositoryFakes.medicines.first().showNotificationAsAlarm = true
        data.remindInstant = Instant.ofEpochSecond(600)
        val processor = alarmProcessor(fixture)
        processor.setSecondaryAlarm(data)
        val info = argumentCaptor<AlarmManager.AlarmClockInfo>()
        val operation = argumentCaptor<PendingIntent>()
        verify(fixture.alarmManagerMock).setAlarmClock(info.capture(), operation.capture())
        assertEquals(600_000L, info.firstValue.triggerTime)
        assertTrue(operation.firstValue.isForegroundService)
    }

    @Test
    fun overdueClockIsDeliveredByAndroidEvenWhenAnOrdinaryBroadcastIsCatchingUp() = runBlocking {
        val fixture = TestReminderContext()
        val data = fillWithOneReminder(fixture)
        val display = mock<com.futsch1.medtimer.feature.reminders.ReminderNotificationProcessor>()
        val processor = alarmProcessor(fixture)
        assertTrue(processor.setNextReminderAlarm(data, display, alarmClock = true))
        val operation = argumentCaptor<PendingIntent>()
        verify(fixture.alarmManagerMock).setAlarmClock(any(), operation.capture())
        assertTrue(operation.firstValue.isForegroundService)
        verifyNoInteractions(display)
    }

    @Test
    fun reschedulingAnUnchangedImminentClockKeepsTheOriginalAndroidDeadline() = runBlocking {
        val fixture = TestReminderContext()
        val processor = alarmProcessor(fixture)
        val data = fillWithOneReminder(fixture).apply { remindInstant = Instant.ofEpochSecond(2) }
        val display = mock<com.futsch1.medtimer.feature.reminders.ReminderNotificationProcessor>()
        processor.setNextReminderAlarm(data, display, alarmClock = true)
        val info = argumentCaptor<AlarmManager.AlarmClockInfo>()
        verify(fixture.alarmManagerMock).setAlarmClock(info.capture(), any())
        whenever(fixture.alarmManagerMock.nextAlarmClock).thenReturn(info.firstValue)

        processor.setNextReminderAlarm(data, display, alarmClock = true)

        verify(fixture.alarmManagerMock, times(1)).setAlarmClock(any(), any())
    }

    private fun alarmProcessor(fixture: TestReminderContext) = AlarmProcessor(
        fixture.contextMock, fixture.alarmManagerMock, timeAccess, fixture.preferencesDataSourceMock,
        fixture.repositoryFakes.reminderRepositoryMock, fixture.repositoryFakes.medicineRepositoryMock
    )

    @Test
    fun recordsRequestedSecondaryAlarmBeforeTestDelay() = runBlocking {
        val reminderContext = TestReminderContext()
        val processedNotificationData = fillWithTwoReminders(reminderContext)
        val requested = Instant.ofEpochSecond(600)
        processedNotificationData.remindInstant = requested

        AlarmProcessor.delay = 1_000
        AlarmProcessor.repeats = 0
        try {
            AlarmProcessor(
                reminderContext.contextMock,
                reminderContext.alarmManagerMock,
                timeAccess,
                reminderContext.preferencesDataSourceMock,
                reminderContext.repositoryFakes.reminderRepositoryMock,
                reminderContext.repositoryFakes.medicineRepositoryMock
            ).setSecondaryAlarm(processedNotificationData)
        } finally {
            AlarmProcessor.delay = -1
            AlarmProcessor.repeats = -1
        }

        assertEquals(requested, AlarmProcessor.lastSecondaryAlarmForTests)
        assertEquals(Instant.ofEpochSecond(1), processedNotificationData.remindInstant)
    }
}
