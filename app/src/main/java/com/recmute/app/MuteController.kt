package com.recmute.app

/**
 * Pure-Kotlin core of the RecMute mute/restore protocol (v0.7 semantics).
 *
 * Contains NO Android imports so the exact decision logic the service runs is
 * unit-testable on the JVM with fault injection (linked streams, write
 * failures, revoked access, user changes, process-death snapshots). The
 * service only adapts Android APIs to these ports and delegates.
 *
 * Protocol (source-grounded in AOSP AudioService):
 *  - Snapshot FULL audio state (filter, ringer mode, all five stream volumes)
 *    and persist it with commit() BEFORE any write; abort on commit failure.
 *  - Write only in-scope streams (mode 1: notification; mode 2:
 *    notification + ring + music; alarm never written).
 *  - Verify post-write state with EXACT value comparison. Any out-of-scope
 *    movement (protected stream value changed, DND filter changed, ringer
 *    changed in mode 1 or to anything but VIBRATE/SILENT in mode 2) is a
 *    VIOLATION: roll everything back to the exact snapshot, disengage, and
 *    report the failed check. NOTE: between write and rollback the
 *    out-of-scope state IS transiently modified; rollback itself can fail
 *    (each failure is logged and leaves the persisted snapshot for retry
 *    where applicable). This is mitigation, not a guarantee.
 *  - Restore returns only values still holding what WE set (user changes
 *    win), repairs ringer/filter only when recorded as ours and untouched
 *    since, clears the snapshot only on full success, and keeps it for retry
 *    on every later start/boot/app-open otherwise.
 */
class MuteController(
    private val audio: AudioPort,
    private val policy: PolicyPort,
    private val store: StateStore,
    private val log: LogSink
) {
    interface AudioPort {
        fun getStreamVolume(stream: Int): Int
        fun setStreamVolume(stream: Int, index: Int)
        fun getRingerMode(): Int
        fun setRingerMode(mode: Int)
    }

    interface PolicyPort {
        fun isAccessGranted(): Boolean
        fun getInterruptionFilter(): Int
        fun setInterruptionFilter(filter: Int)
    }

    interface StateStore {
        fun getBoolean(key: String, def: Boolean): Boolean
        fun getInt(key: String, def: Int): Int
        fun getString(key: String, def: String?): String?
        fun edit(): Editor

        interface Editor {
            fun putBoolean(key: String, value: Boolean): Editor
            fun putInt(key: String, value: Int): Editor
            fun putString(key: String, value: String?): Editor
            fun commit(): Boolean
            fun apply()
        }
    }

    interface LogSink {
        fun add(message: String)
    }

    sealed class EngageResult(val engaged: Boolean) {
        class Engaged(val summary: String) : EngageResult(true)
        class Refused(val reason: String) : EngageResult(false)
        class Aborted(val reason: String) : EngageResult(false)
        class NotPossible(val reason: String) : EngageResult(false)
    }

    companion object {
        // Stream constants (mirror android.media.AudioManager values so this
        // file stays Android-free and JVM-testable).
        const val STREAM_SYSTEM = 1
        const val STREAM_RING = 2
        const val STREAM_MUSIC = 3
        const val STREAM_ALARM = 4
        const val STREAM_NOTIFICATION = 5

        const val RINGER_MODE_SILENT = 0
        const val RINGER_MODE_VIBRATE = 1
        const val RINGER_MODE_NORMAL = 2

        const val INTERRUPTION_FILTER_ALL = 1

        const val KEY_ENGAGED = "engaged"
        const val KEY_MUTED_STREAMS = "muted_streams"
        const val KEY_PREV_FILTER = "prev_filter"
        const val KEY_PREV_RINGER = "prev_ringer"
        const val KEY_POST_FILTER = "post_filter"
        const val KEY_POST_RINGER = "post_ringer"
        // Set when a restore put the volumes back but could not verify ringer/DND.
        // While set, nothing is muted and the saved mode is forced to diagnostic.
        const val KEY_NEEDS_REVIEW = "recovery_needs_review"
        const val KEY_MODE_LITERAL = "mode"
        // A review whose cause cannot be re-checked from audio state: only the user clears it.
        const val PERSIST_PREFIX = "PERSIST: "

        val ALL_STREAMS = listOf(
            STREAM_NOTIFICATION, STREAM_RING, STREAM_SYSTEM, STREAM_MUSIC, STREAM_ALARM
        )
        val NOTIF_STREAMS = listOf(STREAM_NOTIFICATION)
        val TOTAL_STREAMS = listOf(STREAM_NOTIFICATION, STREAM_RING, STREAM_MUSIC)

        /**
         * PILOT BUILD: total mode (2) does not exist here. It is rejected by
         * the controller (engage), clamped on every mode read, and absent from
         * the mode cycle, so no tap, stale preference or intent can reach it.
         */
        const val PILOT_MODE1_ONLY = true
        const val MAX_MODE = 1

        /**
         * Self-heal decision for app open/resume: a persisted muted session
         * with no live service in this process must be rolled back. The
         * persisted "running" flag is deliberately NOT an input: it goes stale
         * when the process is killed.
         */
        fun needsSelfHeal(serviceAliveInThisProcess: Boolean, engagedPersisted: Boolean): Boolean =
            !serviceAliveInThisProcess && engagedPersisted

        /**
         * Startup rule for a fresh listener: a recording that is already in
         * progress when the service starts was not seen starting, so it must
         * not be muted (the user would re-enter mute without a fresh start of
         * a recording). Exception: an adopted persisted muted session stays
         * as is and is restored when that recording ends.
         */
        fun shouldSuppressAtStartup(recordingActive: Boolean, adoptedEngaged: Boolean): Boolean =
            recordingActive && !adoptedEngaged

        fun sanitizeMode(mode: Int): Int = if (mode in 0..MAX_MODE) mode else 0

        fun nextMode(current: Int): Int {
            val c = sanitizeMode(current)
            return if (c >= MAX_MODE) 0 else c + 1
        }

        fun streamsForMode(mode: Int): List<Int> = when (mode) {
            2 -> TOTAL_STREAMS
            1 -> NOTIF_STREAMS
            else -> emptyList()
        }

        fun modeName(mode: Int): String = when (mode) {
            2 -> "TOTAL (ring + notifications + media, alarms untouched)"
            1 -> "NOTIFICATIONS only"
            else -> "DIAGNOSTIC (log only)"
        }

        fun streamName(stream: Int): String = when (stream) {
            STREAM_NOTIFICATION -> "notification"
            STREAM_RING -> "ring"
            STREAM_SYSTEM -> "system"
            STREAM_MUSIC -> "music"
            STREAM_ALARM -> "alarm"
            else -> "stream#$stream"
        }

        fun ringerLabel(m: Int): String = when (m) { 0 -> "silent"; 1 -> "vibrate"; 2 -> "normal"; else -> "mode $m" }
        fun filterLabel(f: Int): String = when (f) { 1 -> "off"; 2 -> "priority only"; 3 -> "total silence"; 4 -> "alarms only"; else -> "state $f" }

        private fun prevVolKey(stream: Int) = "prev_vol_$stream"
    }

    /**
     * Attempt a mute for [mode]. Never throws: every failure path returns a
     * result and leaves the store consistent (engaged=true only with a fully
     * persisted snapshot and a verified in-scope end state).
     */
    fun engage(mode: Int): EngageResult {
        if (mode != sanitizeMode(mode)) {
            log.add("mode $mode is not available in this pilot build; not muting")
            return EngageResult.NotPossible("mode not available in this pilot build")
        }
        val streams = streamsForMode(mode)
        if (streams.isEmpty()) return EngageResult.NotPossible("diagnostic mode does not mute")
        if (!policy.isAccessGranted()) {
            log.add("CANNOT MUTE: notification control access not granted")
            return EngageResult.NotPossible("notification control access not granted")
        }

        // STEP 0 - a saved session that was never cleared still holds the
        // user's ORIGINAL values. Never overwrite it with the current (possibly
        // already muted) state: keep it, mute nothing new, and let the normal
        // restore path retry. Caller treats this as engaged.
        if (store.getBoolean(KEY_ENGAGED, false)) {
            log.add("kept the existing saved session (not re-snapshotting, not muting again until it is restored)")
            return EngageResult.Engaged("existing saved session kept; no new mute")
        }

        // Unresolved recovery uncertainty: do not arm again until it is resolved.
        refreshReview()
        val review = store.getString(KEY_NEEDS_REVIEW, null)
        if (review != null) {
            log.add("NOT MUTING: previous recovery needs review ($review). Check ringer/DND yourself, then tap RESTORE SOUND NOW to acknowledge.")
            return EngageResult.NotPossible("recovery needs review")
        }

        // STEP 1 - snapshot the FULL audio state, persist BEFORE any write.
        val prevFilter = policy.getInterruptionFilter()
        val prevRinger = audio.getRingerMode()
        val editor = store.edit()
            .putBoolean(KEY_ENGAGED, true)
            .putInt(KEY_PREV_FILTER, prevFilter)
            .putInt(KEY_PREV_RINGER, prevRinger)
            .putString(KEY_MUTED_STREAMS, streams.joinToString(","))
            // Clear any post-mute values left by an earlier session so a
            // process death before STEP 4 cannot restore against stale data.
            .putInt(KEY_POST_FILTER, -1)
            .putInt(KEY_POST_RINGER, -1)
        val prevVols = HashMap<Int, Int>()
        for (s in ALL_STREAMS) {
            val v = try { audio.getStreamVolume(s) } catch (t: Throwable) {
                return EngageResult.Aborted("cannot read ${streamName(s)} volume: ${t.message}")
            }
            prevVols[s] = v
            editor.putInt(prevVolKey(s), v)
        }
        if (!editor.commit()) {
            // SharedPreferences changes its in-memory copy BEFORE the disk write,
            // so a false commit can still leave engaged=true in memory. Undo it.
            store.edit().putBoolean(KEY_ENGAGED, false).commit()
            log.add("mute aborted: could not persist the restore snapshot")
            return EngageResult.Aborted("could not persist the restore snapshot")
        }

        // STEP 2 - write only the in-scope streams.
        try {
            for (s in streams) audio.setStreamVolume(s, 0)
        } catch (t: Throwable) {
            rollbackToSnapshot()
            store.edit().putBoolean(KEY_ENGAGED, false).commit()
            log.add("mute failed and was rolled back: ${t.message}")
            return EngageResult.Aborted("write failed, rolled back: ${t.message}")
        }

        // STEP 3 - verify with EXACT value comparison; any out-of-scope
        // movement is a violation: roll EVERYTHING back and refuse.
        val violation = findViolation(mode, streams)
        if (violation != null) {
            rollbackToSnapshot()
            store.edit().putBoolean(KEY_ENGAGED, false).commit()
            log.add("MODE ${modeName(mode)} REFUSED here: $violation. Rolled back (see caveats: transient change happened, rollback can itself fail).")
            return EngageResult.Refused(violation)
        }

        // STEP 4 - record the post-mute state: restore distinguishes "the
        // user touched it since" from "still holding what we left".
        val postFilter = policy.getInterruptionFilter()
        val postRinger = audio.getRingerMode()
        val ringerChanged = postRinger != prevRinger
        store.edit()
            .putInt(KEY_POST_FILTER, postFilter)
            .putInt(KEY_POST_RINGER, postRinger)
            .commit()
        val summary = "mode=${modeName(mode)} (streams=${streams.joinToString(",") { streamName(it) }}" +
            (if (ringerChanged) ", ringer now $postRinger (recorded, will restore)" else "") + ")"
        log.add("MUTED $summary")
        return EngageResult.Engaged(summary)
    }

    private fun findViolation(mode: Int, muted: List<Int>): String? {
        for (s in ALL_STREAMS) {
            val now = try { audio.getStreamVolume(s) } catch (t: Throwable) {
                return "cannot read ${streamName(s)} volume"
            }
            val prev = store.getInt(prevVolKey(s), now)
            if (s in muted) {
                if (now != 0) return "muted ${streamName(s)} did not reach 0 (now $now)"
            } else if (now != prev) {
                return "${streamName(s)} volume moved out of scope ($prev -> $now); this build links or couples streams"
            }
        }
        val postFilter = policy.getInterruptionFilter()
        val prevFilter = store.getInt(KEY_PREV_FILTER, postFilter)
        if (postFilter != prevFilter) {
            return "DND state changed as a side effect ($prevFilter -> $postFilter)"
        }
        val postRinger = audio.getRingerMode()
        val prevRinger = store.getInt(KEY_PREV_RINGER, postRinger)
        if (postRinger != prevRinger) {
            if (mode == 1) {
                return "ringer mode changed in notifications-only mode ($prevRinger -> $postRinger); notification volume is coupled to the ringer on this build"
            }
            if (postRinger != RINGER_MODE_VIBRATE && postRinger != RINGER_MODE_SILENT) {
                return "ringer mode changed unexpectedly ($prevRinger -> $postRinger)"
            }
        }
        return null
    }

    fun reviewNote(): String? = store.getString(KEY_NEEDS_REVIEW, null)

    /** The user checked the phone and acknowledged: allow arming again. */
    fun acknowledgeReview() {
        if (reviewNote() != null) {
            store.edit().putString(KEY_NEEDS_REVIEW, null).commit()
            log.add("recovery review acknowledged by the user")
        }
    }

    /** Clears the review automatically only if ringer and DND again equal the saved originals. */
    fun refreshReview() {
        val note = reviewNote() ?: return
        if (note.startsWith(PERSIST_PREFIX)) return
        val prevRinger = store.getInt(KEY_PREV_RINGER, -1)
        val prevFilter = store.getInt(KEY_PREV_FILTER, -1)
        val okNow = try {
            prevRinger >= 0 && prevFilter >= 0 &&
                audio.getRingerMode() == prevRinger && policy.getInterruptionFilter() == prevFilter
        } catch (t: Throwable) { false }
        if (okNow) {
            store.edit().putString(KEY_NEEDS_REVIEW, null).commit()
            log.add("ringer and DND match the saved originals again; review cleared")
        }
    }

    /** Roll every watched part of the audio state back to the exact snapshot. */
    private fun rollbackToSnapshot() {
        for (s in ALL_STREAMS) {
            try {
                val prev = store.getInt(prevVolKey(s), -1)
                if (prev >= 0 && audio.getStreamVolume(s) != prev) {
                    audio.setStreamVolume(s, prev)
                }
            } catch (t: Throwable) { log.add("rollback ${streamName(s)} volume failed: ${t.message}") }
        }
        try {
            val prevRinger = store.getInt(KEY_PREV_RINGER, -1)
            if (prevRinger >= 0 && audio.getRingerMode() != prevRinger) {
                audio.setRingerMode(prevRinger)
            }
        } catch (t: Throwable) { log.add("rollback ringer mode failed: ${t.message}") }
        try {
            val prevFilter = store.getInt(KEY_PREV_FILTER, -1)
            if (prevFilter >= 0 && policy.isAccessGranted() &&
                policy.getInterruptionFilter() != prevFilter
            ) {
                policy.setInterruptionFilter(prevFilter)
            }
        } catch (t: Throwable) { log.add("rollback DND state failed: ${t.message}") }
    }

    /**
     * Restore everything recorded as ours. Stream volumes come back only when
     * still holding the 0 WE set (user changes win). Ringer mode and DND
     * filter are repaired AFTER the volume writes, because those writes can
     * themselves move the ringer (AOSP: ring volume >0 sets ringer NORMAL,
     * which vendor builds may couple to zen). Target selection: if the value
     * captured BEFORE our writes still equals what we left at engage, the
     * user never touched it and we return it to the pre-mute original; if it
     * differs, the user changed it mid-mute and we re-assert THEIR choice
     * after our writes disturbed it. Returns true only when nothing is left
     * pending; otherwise the snapshot is kept for a later retry.
     */
    fun restoreRecordedState(tag: String): Boolean {
        if (!store.getBoolean(KEY_ENGAGED, false)) return true
        var ok = true
        val postRinger = store.getInt(KEY_POST_RINGER, -1)
        val prevRinger = store.getInt(KEY_PREV_RINGER, RINGER_MODE_NORMAL)
        val postFilter = store.getInt(KEY_POST_FILTER, -1)
        val prevFilter = store.getInt(KEY_PREV_FILTER, INTERRUPTION_FILTER_ALL)
        // Capture BEFORE our volume writes: those writes can move ringer/zen.
        val ringerBefore = try { audio.getRingerMode() } catch (t: Throwable) { -1 }
        val filterBefore = try { policy.getInterruptionFilter() } catch (t: Throwable) { -1 }

        val streams = (store.getString(KEY_MUTED_STREAMS, "5") ?: "5")
            .split(',').mapNotNull { it.toIntOrNull() }
        for (s in streams) {
            try {
                if (audio.getStreamVolume(s) == 0) {
                    audio.setStreamVolume(s, store.getInt(prevVolKey(s), 5))
                } else {
                    log.add("${streamName(s)} volume was changed while muted; leaving the user's setting")
                }
            } catch (t: Throwable) {
                ok = false
                log.add("restore ${streamName(s)} volume failed: ${t.message}")
            }
        }

        // postRinger/postFilter < 0 means the post-mute state was never
        // recorded (process died mid-engage). Then we cannot tell our write
        // from a user change, so ringer/DND are LEFT AS THEY ARE and the
        // difference is only logged. Only volumes are restored.
        var policyUnknown: String? = null
        if (postRinger < 0 && ringerBefore >= 0 && ringerBefore != prevRinger) {
            policyUnknown = "ringer is ${ringerLabel(ringerBefore)}, it was ${ringerLabel(prevRinger)} before"
            log.add("ringer mode is $ringerBefore, saved original was $prevRinger; cannot tell who changed it, leaving it as is")
        }
        if (postFilter < 0 && filterBefore >= 0 && filterBefore != prevFilter) {
            policyUnknown = (if (policyUnknown != null) "$policyUnknown; " else "") + "Do Not Disturb is ${filterLabel(filterBefore)}, it was ${filterLabel(prevFilter)} before"
            log.add("DND state is $filterBefore, saved original was $prevFilter; cannot tell who changed it, leaving it as is")
        }
        if (postRinger >= 0 && ringerBefore >= 0) {
            val userTouched = ringerBefore != postRinger
            val target = if (userTouched) ringerBefore else prevRinger
            try {
                if (audio.getRingerMode() != target) {
                    audio.setRingerMode(target)
                    log.add(
                        if (userTouched) "ringer mode re-set to the user's mid-mute choice ($target)"
                        else "ringer mode returned to previous value ($target)"
                    )
                }
            } catch (t: Throwable) {
                ok = false
                log.add("restore ringer mode failed: ${t.message}")
            }
        }

        if (postFilter >= 0 && filterBefore >= 0) {
            val userTouched = filterBefore != postFilter
            val target = if (userTouched) filterBefore else prevFilter
            try {
                if (policy.getInterruptionFilter() != target) {
                    if (!policy.isAccessGranted()) {
                        ok = false
                        log.add("RESTORE PENDING: notification control access was revoked; cannot repair the DND state it changed. Re-grant access and reopen the app.")
                    } else {
                        policy.setInterruptionFilter(target)
                        log.add(
                            if (userTouched) "DND state re-set to the user's mid-mute choice ($target)"
                            else "DND state returned to previous value ($target)"
                        )
                    }
                }
            } catch (t: Throwable) {
                ok = false
                log.add("restore DND state failed: ${t.message}")
            }
        }

        if (ok) {
            // SharedPreferences updates memory first, then disk: even if commit()
            // returns false, the in-memory flag is already cleared and the audio
            // IS restored. Retry the disk write once; if it still fails, say so:
            // after a process death the old flag may come back from disk and a
            // later open would re-check (it only raises streams still at 0).
            // The review marker and diagnostic mode go in the SAME commit that
            // clears the session. A repeated identical commit() is not a
            // guaranteed disk retry on every Android build, so a false result
            // is reported as persistence UNCONFIRMED, not as fixed.
            val editor = store.edit().putBoolean(KEY_ENGAGED, false)
            if (policyUnknown != null) editor.putString(KEY_NEEDS_REVIEW, policyUnknown).putInt(KEY_MODE_LITERAL, 0)
            val cleared = editor.commit() || editor.commit()
            if (!cleared) {
                // Do not stay armed with a possibly stale saved snapshot: block
                // and force diagnostic until the user acknowledges. Memory is
                // updated even if this write also fails, so this process stays blocked.
                if (policyUnknown == null) {
                    store.edit().putString(KEY_NEEDS_REVIEW, PERSIST_PREFIX + "saved-session flag may not be on disk").putInt(KEY_MODE_LITERAL, 0).commit()
                }
                log.add("PERSISTENCE UNCONFIRMED: audio restored, but the saved-session flag may not be on disk and could reappear after a restart. NOT harmless: arming blocked, mode set to DIAGNOSTIC until you acknowledge.")
            }
            if (policyUnknown != null) {
                log.add("RESTORED AUDIO ONLY ($tag): ringer/DND NOT verified ($policyUnknown); left as is. Mode set to DIAGNOSTIC until reviewed.")
                return true
            }
            log.add("RESTORED ($tag)")
        }
        return ok
    }
}
