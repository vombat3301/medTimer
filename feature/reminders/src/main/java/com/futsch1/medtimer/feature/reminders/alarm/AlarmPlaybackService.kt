package com.futsch1.medtimer.feature.reminders.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.futsch1.medtimer.core.datastore.PreferencesDataSource
import com.futsch1.medtimer.core.ui.R
import dagger.hilt.android.AndroidEntryPoint
import com.futsch1.medtimer.feature.reminders.api.command.ReminderCommandBus
import com.futsch1.medtimer.feature.reminders.api.notificationData.toReminderNotificationData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class AlarmPlaybackService : LifecycleService() {
    @Inject lateinit var commandBus: ReminderCommandBus
    @Inject lateinit var playback: AlarmPlayback
    @Inject lateinit var preferencesDataSource: PreferencesDataSource
    @Inject lateinit var audioManager: AudioManager
    @Inject lateinit var vibrator: Vibrator

    private var tone: Ringtone? = null
    private var observing: Job? = null
    private var lastStartId = 0
    private var pendingDeliveries = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        if (intent?.action == SILENCE) playback.silence()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.alarm_settings), NotificationManager.IMPORTANCE_LOW))
        val mute = PendingIntent.getService(this, 0, Intent(this, AlarmPlaybackService::class.java).setAction(SILENCE), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.capsule)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.silence_alarm))
            .setContentIntent(mute)
            .addAction(0, getString(R.string.silence_alarm), mute)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        startForeground(PLAYBACK_NOTIFICATION, notification)
        if (intent?.action == DELIVER) {
            val data = intent.extras?.toReminderNotificationData()
            if (data?.valid == true) {
                pendingDeliveries++
                playback.deliveringClock = true
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.Default) { commandBus.showReminders(data) }
                    } finally {
                        pendingDeliveries--
                        playback.deliveringClock = pendingDeliveries > 0
                        stopIfIdle()
                    }
                }
            }
        }
        observing?.cancel()
        observing = lifecycleScope.launch {
            playback.ringing.collectLatest { deadlines ->
                if (deadlines.isEmpty()) {
                    stopPlayback()
                    stopIfIdle()
                } else {
                    startPlayback()
                    delay((deadlines.values.min() - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                    playback.expire()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopIfIdle() {
        if (pendingDeliveries == 0 && playback.ringing.value.isEmpty()) stopSelfResult(lastStartId)
    }

    private var playing = false

    private fun startPlayback() {
        if (playing) return
        playing = true
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val prefs = preferencesDataSource.preferences.value
        val silent = audioManager.ringerMode == AudioManager.RINGER_MODE_SILENT
        if (!silent || !prefs.noAlarmSoundWhenSilent) {
            val selected = prefs.alarmRingtone ?: Settings.System.DEFAULT_ALARM_ALERT_URI
            tone = RingtoneManager.getRingtone(this, selected) ?: RingtoneManager.getRingtone(this, Settings.System.DEFAULT_ALARM_ALERT_URI)
            tone?.apply {
                audioAttributes = attributes
                isLooping = true
                play()
            }
        }
        if (!silent || !prefs.noVibrationWhenSilent) {
            vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(500, 500), 0), attributes)
        }
    }

    private fun stopPlayback() {
        if (!playing) return
        playing = false
        tone?.stop()
        tone = null
        vibrator.cancel()
    }

    override fun onDestroy() {
        observing?.cancel()
        stopPlayback()
        super.onDestroy()
    }

    companion object {
        fun deliveryIntent(context: Context): Intent = Intent(context, AlarmPlaybackService::class.java).setAction(DELIVER)
        private const val DELIVER = "deliver_dose_alarm"
        private const val SILENCE = "silence_alarm_audio"
        private const val CHANNEL = "ringing_alarm"
        private const val PLAYBACK_NOTIFICATION = -2
    }
}
