package com.recmute.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // Failsafe first: never wake up from a reboot still muted by us.
        MuteService.restoreFromPrefs(context)
        val prefs = context.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(MuteService.KEY_RUNNING, false)) {
            try {
                context.startForegroundService(Intent(context, MuteService::class.java))
            } catch (t: Throwable) {
                EventLog.add("boot restart blocked: ${t.message}")
            }
        }
    }
}
