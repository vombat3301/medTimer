package com.futsch1.medtimer.processortests

import android.content.Context
import com.futsch1.medtimer.feature.reminders.alarm.AlarmPlayback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmPlaybackTest {
    private val context = mock<Context> {
        on { packageName } doReturn "com.futsch1.medtimer.alarmclock"
    }
    private val playback = AlarmPlayback(context)

    @Test
    fun resolvingOneDoseAndExpiringAnotherKeepANewerAlarmRinging() {
        playback.ring(listOf(1, 2))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(4))
        playback.ring(listOf(3))
        playback.resolve(listOf(1))
        assertEquals(setOf(2, 3), playback.ringing.value.keys)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        playback.expire()
        assertEquals(setOf(3), playback.ringing.value.keys)
        playback.silence()
        assertEquals(emptySet<Int>(), playback.ringing.value.keys)
    }

    @Test
    fun restrictedForegroundStartFallsBackToNotification() {
        whenever(context.startForegroundService(any())).thenThrow(IllegalStateException())
        assertFalse(playback.ring(listOf(1)))
        assertEquals(emptySet<Int>(), playback.ringing.value.keys)
    }
}
