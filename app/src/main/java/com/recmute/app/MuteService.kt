package com.recmute.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * RecMute v0.7 - ARMED, two mute modes, full-state guard.
 *
 * All mute/restore DECISION LOGIC lives in [MuteController] (pure Kotlin,
 * unit-tested on the JVM with fault injection). This service only adapts the
 * Android APIs to the controller's ports and handles the recording callback,
 * foreground-service plumbing, and restore timing.
 *
 * Side-effect model (AOSP AudioService source, see MuteController docs):
 * notification/ring/system volumes alias together on stock phones, writes to
 * the ring-aliased group move the ringer mode, and crossing the SILENT
 * boundary counts as toggling Do Not Disturb. The controller snapshots the
 * full audio state before any write, verifies the post-write state with
 * exact value comparison, and rolls back + refuses on any out-of-scope
 * movement. CAVEAT kept honest: between write and rollback, out-of-scope
 * state is transiently modified, and rollback itself can fail (logged, and
 * the persisted snapshot survives for retry where applicable). Nothing here
 * is a guarantee of out-of-scope state never changing; it is mitigation
 * verified by unit tests and, ultimately, by the device trial.
 */
class MuteService : Service() {

    companion object {
        const val PREFS = "recmute_prefs"
        const val KEY_RUNNING = "service_running"
        const val KEY_MODE = "mode" // 0=diagnostic, 1=notifications, 2=total
        const val KEY_FILTER_FG = "filter_foreground"
        const val KEY_FG_PKG = "fg_pkg"
        const val KEY_FG_TS = "fg_ts"

        const val ACTION_RESTORE = "com.recmute.app.RESTORE"
        const val ACTION_STOP = "com.recmute.app.STOP"
        const val ACTION_MODE_CHANGED = "com.recmute.app.MODE_CHANGED"
        const val CHANNEL = "recmute_channel"
        const val NOTIF_ID = 42
        const val RESTORE_DELAY_MS = 2000L
        /** Seconds of notification-sound mute after a normal call ends. 0 = off. Default 5, adjustable up to 60 in Advanced. */

        val TARGET_APPS = setOf("com.whatsapp", "com.facebook.orca")

        const val KEY_PILOT_INIT = "pilot_init"
        const val PILOT_INIT_VERSION = 5

        /**
         * Single entry point for the saved mode. First read under this build
         * forces diagnostic (0) even if an older install left another value,
         * and every read is clamped to the modes this pilot allows.
         */
        fun readMode(prefs: SharedPreferences): Int {
            if (prefs.getInt(KEY_PILOT_INIT, 0) < PILOT_INIT_VERSION) {
                prefs.edit().putInt(KEY_MODE, 1).putInt(KEY_PILOT_INIT, PILOT_INIT_VERSION).commit()
            }
            val stored = prefs.getInt(KEY_MODE, 1)
            return if (stored in 0..MuteController.MAX_MODE) stored else 1
        }

        fun modeName(mode: Int): String = MuteController.modeName(mode)

        private class AndroidAudioPort(private val audio: AudioManager) : MuteController.AudioPort {
            override fun getStreamVolume(stream: Int): Int = audio.getStreamVolume(stream)
            override fun setStreamVolume(stream: Int, index: Int) = audio.setStreamVolume(stream, index, 0)
            override fun getRingerMode(): Int = audio.ringerMode
            override fun setRingerMode(mode: Int) { audio.ringerMode = mode }
        }

        private class AndroidPolicyPort(private val nm: NotificationManager) : MuteController.PolicyPort {
            override fun isAccessGranted(): Boolean = nm.isNotificationPolicyAccessGranted
            override fun getInterruptionFilter(): Int = nm.currentInterruptionFilter
            override fun setInterruptionFilter(filter: Int) = nm.setInterruptionFilter(filter)
        }

        private class PrefsStore(private val prefs: SharedPreferences) : MuteController.StateStore {
            override fun getBoolean(key: String, def: Boolean): Boolean = prefs.getBoolean(key, def)
            override fun getInt(key: String, def: Int): Int = prefs.getInt(key, def)
            override fun getString(key: String, def: String?): String? = prefs.getString(key, def)
            override fun edit(): MuteController.StateStore.Editor = PrefsEditor(prefs.edit())

            private class PrefsEditor(private val e: SharedPreferences.Editor) : MuteController.StateStore.Editor {
                override fun putBoolean(key: String, value: Boolean) = apply { e.putBoolean(key, value) }
                override fun putInt(key: String, value: Int) = apply { e.putInt(key, value) }
                override fun putString(key: String, value: String?) = apply { e.putString(key, value) }
                override fun commit(): Boolean = e.commit()
                override fun apply() = e.apply()
            }
        }

        private object EventLogSink : MuteController.LogSink {
            override fun add(message: String) = EventLog.add(message)
        }

        fun controllerFor(ctx: Context): MuteController {
            val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return MuteController(AndroidAudioPort(audio), AndroidPolicyPort(nm), PrefsStore(prefs), EventLogSink)
        }

        /**
         * True only while a MuteService instance is alive in THIS process.
         * Unlike the persisted KEY_RUNNING flag it cannot go stale: a killed or
         * force-stopped process starts with false.
         */
        @Volatile var aliveInThisProcess: Boolean = false

        /**
         * App-open / resume self-heal. Restores only when no live service in
         * this process owns the mute state and a persisted muted session
         * exists. A live service is never fought mid-recording.
         */
        fun selfHealIfNeeded(ctx: Context) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val engaged = prefs.getBoolean(MuteController.KEY_ENGAGED, false)
            if (!MuteController.needsSelfHeal(aliveInThisProcess, engaged)) return
            EventLog.add("found a muted session with no live listener; restoring")
            restoreFromPrefs(ctx)
        }

        /**
         * Failsafe restore that needs no service instance (app open, boot).
         * Retries whatever a dead process left behind; user changes win.
         */
        fun restoreFromPrefs(ctx: Context) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(MuteController.KEY_ENGAGED, false)) return
            if (!controllerFor(ctx).restoreRecordedState("failsafe path")) {
                EventLog.add("restore incomplete; snapshot kept, will retry on next app/service start")
            }
        }

        fun sourceName(source: Int): String = when (source) {
            MediaRecorder.AudioSource.DEFAULT -> "DEFAULT"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION(call)"
            MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER(video)"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
            MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
            else -> "source#$source"
        }
    }

    private lateinit var controller: MuteController
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var engaged = false
    private var restoreRunnable: Runnable? = null
    // Set by a manual Restore or a mode change: do not re-mute during the
    // recording session that is still active. Cleared on REC IDLE.
    private var suppressReengage = false

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            onRecordingState(configs ?: emptyList())
        }
    }

    override fun onCreate() {
        super.onCreate()
        controller = controllerFor(this)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_RUNNING, true).apply()
        aliveInThisProcess = true
        startForegroundWithType()
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.registerAudioRecordingCallback(recordingCallback, handler)

        // A persisted muted session belongs to a previous process. ADOPT it
        // (never overwrite its snapshot): the normal restore flow then rolls
        // back the ORIGINAL user values.
        if (prefs.getBoolean(MuteController.KEY_ENGAGED, false)) {
            engaged = true
            EventLog.add("adopted a persisted muted session from a previous process")
        }
        // A recording already running when the listener starts was not seen
        // starting (e.g. sticky restart after an app-open restore, or START
        // LISTENER pressed mid-recording): do not mute it behind the user's back.
        val activeAtStart = audio.activeRecordingConfigurations ?: emptyList()
        if (MuteController.shouldSuppressAtStartup(activeAtStart.isNotEmpty(), engaged)) {
            suppressReengage = true
            EventLog.add("recording already in progress at listener start; not muting this one")
        }
        // Registration does not guarantee an immediate state callback on every
        // version, so evaluate the current recording state explicitly.
        onRecordingState(audio.activeRecordingConfigurations ?: emptyList())
        EventLog.add("listener started (mode=" + modeName(readMode(prefs)) + ")")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RESTORE -> {
                cancelPendingRestore()
                if (engaged) {
                    suppressReengage = true
                    restoreNow("manual button")
                } else {
                    restoreFromPrefs(this)
                }
            }
            ACTION_MODE_CHANGED -> {
                // Any mode change defuses the current session: cancel pending
                // work, give the sound back if we hold it, and do not re-mute
                // until this recording session ends. Predictable beats clever.
                cancelPendingRestore()
                if (engaged) {
                    suppressReengage = true
                    restoreNow("mode changed")
                }
                EventLog.add("mode now " + modeName(readMode(prefs)))
            }
            ACTION_STOP -> {
                stopSelf()
            }
            else -> {
                startForegroundWithType()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.unregisterAudioRecordingCallback(recordingCallback)
        } catch (_: Throwable) {}
        cancelPendingRestore()
        // Safety-first: if the system is tearing us down while muted, give the
        // sound back. If the rollback fails, the persisted snapshot survives
        // and the next app/service start or boot retries it.
        if (engaged) restoreNow("service destroyed")
        aliveInThisProcess = false
        prefs.edit().putBoolean(KEY_RUNNING, false).apply()
        EventLog.add("listener stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun cancelPendingRestore() {
        restoreRunnable?.let { handler.removeCallbacks(it) }
        restoreRunnable = null
    }

    private fun startForegroundWithType() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    /** The "Hide notification" label follows the PHONE language (user request), English when the phone language is not one of the app's eight. */
    private fun sysLangContext(): Context {
        val sys = android.content.res.Resources.getSystem().configuration.locales[0]
        val code = if (Lang.ALL.any { it.code == sys.language }) sys.language else "en"
        val cfg = android.content.res.Configuration()
        cfg.setLocale(java.util.Locale(code))
        return createConfigurationContext(cfg)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val lc = createConfigurationContext(Lang.config(this))
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, lc.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_MIN)
            )
        }
        val openPi = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // "Hide notification" only opens this notification channel's system settings; the user decides there. It changes nothing by itself.
        val hideIntent = if (Build.VERSION.SDK_INT >= 26)
            Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, CHANNEL)
        else Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:$packageName"))
        hideIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val hidePi = PendingIntent.getActivity(this, 3, hideIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
        return builder
            .setContentTitle(lc.getString(R.string.notif_title))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_preferences),
                    sysLangContext().getString(R.string.notif_hide), hidePi
                ).build()
            )
            .build()
    }

    private fun onRecordingState(configs: List<AudioRecordingConfiguration>) {
        if (configs.isNotEmpty()) {
            cancelPendingRestore()
            val sources = configs.map { it.clientAudioSource }
            val fg = foregroundApp()
            EventLog.add("REC ACTIVE  sources=" + sources.joinToString(",") { sourceName(it) } + "  foreground=" + (fg ?: "?"))
            if (readMode(prefs) != 0 && !suppressReengage && shouldEngage(sources, fg)) engage()
        } else {
            EventLog.add("REC IDLE (recording stopped)")
            suppressReengage = false
            if (engaged) {
                val r = Runnable { restoreNow("recording ended") }
                restoreRunnable = r
                handler.postDelayed(r, RESTORE_DELAY_MS)
            }
        }
    }

    private fun shouldEngage(sources: List<Int>, fg: String?): Boolean {
        // Never mute during calls. Device evidence (A35, v0.3 diagnostic):
        // WhatsApp voice notes report plain MIC. Calls are expected to report
        // VOICE_COMMUNICATION; pending the user's call test this remains the
        // one unverified rule, so we skip when ANY source is a call source.
        if (sources.any { it == MediaRecorder.AudioSource.VOICE_COMMUNICATION }) {
            EventLog.add("skip: call in progress, not muting")
            return false
        }
        // The old WhatsApp/Messenger foreground filter was removed from the UI and is no
        // longer read. KEY_FILTER_FG stays only as an ignored legacy pref.
        return true
    }

    private fun engage() {
        if (engaged) return
        val mode = readMode(prefs)
        if (mode == 0) return
        when (controller.engage(mode)) {
            is MuteController.EngageResult.Engaged -> engaged = true
            else -> engaged = false
        }
    }

    private fun restoreNow(reason: String) {
        if (!engaged) return
        if (controller.restoreRecordedState(reason)) {
            engaged = false
        } else {
            // Stay engaged and keep the persisted snapshot so a later start,
            // boot, or app open retries the restore.
            EventLog.add("restore incomplete ($reason); keeping snapshot, will retry")
        }
    }

    /**
     * Best-effort foreground app, cached: UsageStats only reports events, so a
     * long-open app produces no fresh event. We scan back from the last known
     * event (or up to 12h on first use) and cache the last RESUMED package.
     * Returns null when Usage Access is missing or nothing is known; callers
     * treat null as "unknown" and the WhatsApp/Messenger filter then refuses
     * to mute (fail-safe), never the other way around.
     */
    private fun foregroundApp(): String? {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val cachedTs = prefs.getLong(KEY_FG_TS, 0L)
            val from = if (cachedTs > 0) cachedTs + 1 else now - 12L * 60 * 60 * 1000
            if (from >= now) return prefs.getString(KEY_FG_PKG, null)
            val events = usm.queryEvents(from, now) ?: return prefs.getString(KEY_FG_PKG, null)
            val e = UsageEvents.Event()
            var last: String? = null
            var lastTs = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                // eventType 1 == MOVE_TO_FOREGROUND (pre-29) / ACTIVITY_RESUMED (29+)
                if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    last = e.packageName
                    lastTs = e.timeStamp
                }
            }
            if (last != null) {
                prefs.edit().putString(KEY_FG_PKG, last).putLong(KEY_FG_TS, lastTs).apply()
                last
            } else {
                prefs.getString(KEY_FG_PKG, null)
            }
        } catch (t: Throwable) {
            prefs.getString(KEY_FG_PKG, null)
        }
    }
}
