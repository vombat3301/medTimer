package com.futsch1.medtimer.feature.reminders.alarm

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.futsch1.medtimer.core.common.LogTags
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AlarmPlayback @Inject constructor(@param:ApplicationContext private val context: Context) {
    // Each event has its own sound timeout. Silencing audio never changes the dose history.
    private val deadlines = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val ringing = deadlines.asStateFlow()

    // Set on the main thread while AlarmManager's foreground-service delivery is in flight.
    @Volatile internal var deliveringClock = false

    fun ring(eventIds: List<Int>): Boolean {
        if (eventIds.isEmpty()) return false
        val deadline = SystemClock.elapsedRealtime() + 5 * 60_000L
        deadlines.update { current -> current + eventIds.associateWith { deadline } }
        if (deliveringClock) return true
        try {
            context.startForegroundService(Intent(context, AlarmPlaybackService::class.java))
        } catch (e: IllegalStateException) {
            // Android can restrict service starts for a late/inexact delivery in the background.
            Log.w(LogTags.ALARM, "Background audio unavailable, using notification sound", e)
            resolve(eventIds)
            return false
        }
        return true
    }

    fun resolve(eventIds: Collection<Int>) {
        deadlines.update { it - eventIds.toSet() }
    }

    fun silence() {
        deadlines.value = emptyMap()
    }

    fun expire() {
        val now = SystemClock.elapsedRealtime()
        deadlines.update { entries -> entries.filterValues { it > now } }
    }
}
