package com.futsch1.medtimer.feature.reminders.alarm

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.futsch1.medtimer.feature.reminders.R
import com.futsch1.medtimer.feature.reminders.api.notificationData.ReminderNotificationData
import com.futsch1.medtimer.feature.reminders.api.notificationData.writeTo
import dagger.hilt.android.AndroidEntryPoint


@AndroidEntryPoint
class ReminderAlarmActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setShowWhenLocked(true)
        setTurnScreenOn(true)

        val windowInsetsController =
            WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.hide(WindowInsetsCompat.Type.statusBars())

        setContentView(R.layout.activity_alarm)

        if (savedInstanceState == null) showReminder(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showReminder(intent)
    }

    private fun showReminder(intent: Intent) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.alarmFragmentContainer, AlarmFragment::class.java, intent.extras).commit()
    }

    companion object {
        fun getIntent(
            context: Context,
            reminderNotificationData: ReminderNotificationData
        ): Intent {
            val intent = Intent(context, ReminderAlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }

            reminderNotificationData.writeTo(intent)
            return intent
        }
    }
}
