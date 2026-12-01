package com.futsch1.medtimer.feature.ui

import android.Manifest.permission
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.futsch1.medtimer.core.common.helpers.safeStartActivity
import com.futsch1.medtimer.core.ui.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

fun showAlarmAccessDialogIfNeeded(context: Context, notificationManager: NotificationManager) {
    val (message, action) = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() ->
            R.string.enable_alarm_dialog to Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !notificationManager.canUseFullScreenIntent() ->
            R.string.enable_notification_alarm_dialog to Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT
        else -> return
    }
    MaterialAlertDialogBuilder(context)
        .setMessage(message)
        .setPositiveButton(R.string.ok) { _, _ ->
            val intent = Intent(action, "package:${context.packageName}".toUri())
            safeStartActivity(context, intent)
        }
        .setNegativeButton(R.string.cancel) { _, _ -> }
        .create()
        .show()
}

class RequestPostNotificationPermission(private val activity: AppCompatActivity, private val abortCallback: () -> Unit) {
    private val requestPermissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { result: Boolean ->
        if (java.lang.Boolean.FALSE == result) {
            abortCallback()
        }
    }

    fun requestPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ContextCompat.checkSelfPermission(
                activity, permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(permission.POST_NOTIFICATIONS)
        }
    }
}