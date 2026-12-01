package com.futsch1.medtimer.feature.reminders

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import com.futsch1.medtimer.core.ui.R
import android.util.Log
import com.futsch1.medtimer.core.common.LogTags
import com.futsch1.medtimer.core.datastore.PersistentDataDataSource
import com.futsch1.medtimer.core.datastore.PreferencesDataSource
import com.futsch1.medtimer.feature.reminders.notificationData.ReminderNotification
import com.futsch1.medtimer.feature.reminders.notificationFactory.BigReminderNotificationFactory
import com.futsch1.medtimer.feature.reminders.notificationFactory.ExpirationDateNotificationFactory
import com.futsch1.medtimer.feature.reminders.notificationFactory.OutOfStockNotificationFactory
import com.futsch1.medtimer.feature.reminders.notificationFactory.SimpleReminderNotificationFactory
import javax.inject.Inject

@SuppressLint("DefaultLocale")
class Notifications @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val notificationSoundManager: NotificationSoundManager,
    private val notificationManager: NotificationManager,
    private val simpleReminderNotificationFactory: SimpleReminderNotificationFactory.Factory,
    private val bigReminderNotificationFactory: BigReminderNotificationFactory.Factory,
    private val outOfStockNotificationFactory: OutOfStockNotificationFactory.Factory,
    private val expirationDateNotificationFactory: ExpirationDateNotificationFactory.Factory,
    private val preferencesDataSource: PreferencesDataSource,
    private val persistentDataDataSource: PersistentDataDataSource
) {
    fun showNotification(reminderNotification: ReminderNotification, notificationId: Int = -1, alarmIsRinging: Boolean = false): Int {
        var notificationId = notificationId
        if (notificationId == -1) {
            notificationId = this.nextNotificationId
        }
        reminderNotification.reminderNotificationData.notificationId = notificationId

        val factory = when {
            reminderNotification.isOutOfStockNotification() -> outOfStockNotificationFactory.create(reminderNotification)
            reminderNotification.isExpirationDateNotification() -> expirationDateNotificationFactory.create(reminderNotification)
            preferencesDataSource.preferences.value.bigNotifications -> bigReminderNotificationFactory.create(reminderNotification)
            else -> simpleReminderNotificationFactory.create(reminderNotification)
        }

        // The foreground service owns the alarm sound. Keep the high-priority dose controls
        // and full-screen intent without playing the ordinary notification chime first.
        if (alarmIsRinging) {
            val channel = NotificationChannel("dose_alarm_controls", context.getString(R.string.high_and_alarm), NotificationManager.IMPORTANCE_HIGH)
            channel.setSound(null, null)
            channel.enableVibration(false)
            notificationManager.createNotificationChannel(channel)
            factory.builder.setChannelId(channel.id).setSilent(false)
        }
        notify(notificationId, factory.create())
        Log.d(LogTags.REMINDER, String.format("Show notification nID %d: %s", notificationId, reminderNotification))

        return notificationId
    }

    private val nextNotificationId: Int
        get() = persistentDataDataSource.getAndIncreaseNotificationId()

    private fun notify(notificationId: Int, notification: android.app.Notification) {
        notificationManager.notify(notificationId, notification)

        notificationSoundManager.restore()
    }
}
