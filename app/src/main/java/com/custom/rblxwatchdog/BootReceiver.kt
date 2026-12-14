package com.custom.rblxwatchdog

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        val autoBoot = prefs.getBoolean("auto_boot", false)
        val wasRunning = prefs.getBoolean("was_running", false)

        if (autoBoot && wasRunning) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, WatchdogService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }
}
