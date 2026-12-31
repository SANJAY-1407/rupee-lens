package com.sanjay.rupee_lens

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        AlarmPrefs.log(context, "BOOT_RECEIVER action=$action")

        when (action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                // Any "playing" flag left in prefs is stale after a reboot.
                AlarmPrefs.setPlayingState(context, playing = false)
                AlarmScheduler.rescheduleIfEnabled(context)
            }

            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                AlarmScheduler.rescheduleIfEnabled(context)
            }
        }
    }
}
