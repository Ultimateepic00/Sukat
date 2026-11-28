package com.recmute.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the real mute/restore decision logic the service runs
 * (MuteController). Fakes inject the failure and race paths that cannot be
 * exercised without a device: linked streams (AOSP aliasing), write/read
 * failures, revoked policy access, user changes mid-mute, and process-death
 * snapshots adopted on restart.
 */
class MuteControllerTest {

    // ---------- Fakes ----------

    private class FakeAudio(
        // When true, emulate AOSP phone aliasing: notification/system writes
        // move the ring group too, and ring-group writes move the ringer mode.
        val linked: Boolean = false,
        val zenOnSilentInitial: Boolean = false,
        val policy: FakePolicy? = null
    ) : MuteController.AudioPort {
        var zenOnSilent = zenOnSilentInitial
        val vol = if (linked) hashMapOf(
            // Aliased builds expose ONE value for the ring group.
            MuteController.STREAM_NOTIFICATION to 6,
            MuteController.STREAM_RING to 6,
            MuteController.STREAM_SYSTEM to 6,
            MuteController.STREAM_MUSIC to 11,
            MuteController.STREAM_ALARM to 7
        ) else hashMapOf(
            MuteController.STREAM_NOTIFICATION to 5,
            MuteController.STREAM_RING to 6,
            MuteController.STREAM_SYSTEM to 4,
            MuteController.STREAM_MUSIC to 11,
            MuteController.STREAM_ALARM to 7
        )
        var ringer: Int = MuteController.RINGER_MODE_NORMAL
        var failOnWriteStream: Int? = null
        var failOnReadStream: Int? = null
        val writes = mutableListOf<Pair<Int, Int>>()

        override fun getStreamVolume(stream: Int): Int {
            if (failOnReadStream == stream) throw RuntimeException("read failed for $stream")
            return vol[stream] ?: 0
        }

        override fun setStreamVolume(stream: Int, index: Int) {
            if (failOnWriteStream == stream) throw RuntimeException("write failed for $stream")
            writes.add(stream to index)
            vol[stream] = index
            if (linked) {
                // AOSP STREAM_VOLUME_ALIAS_VOICE: notification/system alias to
                // ring; the write propagates to all aliased streams.
                if (stream == MuteController.STREAM_NOTIFICATION || stream == MuteController.STREAM_SYSTEM) {
                    vol[MuteController.STREAM_RING] = index
                    vol[MuteController.STREAM_NOTIFICATION] = index
                    vol[MuteController.STREAM_SYSTEM] = index
                    applyRinger(index)
                }
                if (stream == MuteController.STREAM_RING) {
                    vol[MuteController.STREAM_NOTIFICATION] = index
                    vol[MuteController.STREAM_SYSTEM] = index
                    applyRinger(index)
                }
            } else if (stream == MuteController.STREAM_RING) {
                // Separated streams (One UI style): zeroing ring still moves
                // the ringer mode by platform design.
                applyRinger(index)
            }
        }

        private fun applyRinger(index: Int) {
            val newMode = if (index == 0) MuteController.RINGER_MODE_VIBRATE else MuteController.RINGER_MODE_NORMAL
            if (zenOnSilent && newMode != ringer) {
                // Vendor coupling: ringer transitions move the zen filter.
                policy?.filter = if (newMode == MuteController.RINGER_MODE_VIBRATE) 4 else 1
            }
            ringer = newMode
        }

        override fun getRingerMode(): Int = ringer
        override fun setRingerMode(mode: Int) { ringer = mode }
    }

    private class FakePolicy : MuteController.PolicyPort {
        var granted: Boolean = true
        var filter: Int = MuteController.INTERRUPTION_FILTER_ALL
        var failOnSet: Boolean = false
        override fun isAccessGranted(): Boolean = granted
        override fun getInterruptionFilter(): Int = filter
        override fun setInterruptionFilter(filter: Int) {
            if (failOnSet) throw RuntimeException("setInterruptionFilter failed")
            this.filter = filter
        }
    }

    private class FakeStore : MuteController.StateStore {
        val map = HashMap<String, Any?>()
        var commitSucceeds: Boolean = true
        // Real SharedPreferences: memory is updated first; commit() only reports the disk write.
        val disk = HashMap<String, Any?>()
        override fun getBoolean(key: String, def: Boolean): Boolean = map[key] as? Boolean ?: def
        override fun getInt(key: String, def: Int): Int = map[key] as? Int ?: def
        override fun getString(key: String, def: String?): String? = map[key] as? String ?: def
        override fun edit(): MuteController.StateStore.Editor = object : MuteController.StateStore.Editor {
            private val pending = HashMap<String, Any?>()
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun commit(): Boolean {
                map.putAll(pending)
                if (!commitSucceeds) return false
                disk.putAll(pending)
                return true
            }
            override fun apply() { map.putAll(pending) }
        }
    }

    private class FakeLog : MuteController.LogSink {
        val lines = mutableListOf<String>()
        override fun add(message: String) { lines.add(message) }
        fun anyContaining(s: String): Boolean = lines.any { it.contains(s) }
    }

    private fun fixtureWithStore(
        linked: Boolean = false,
        zenOnSilent: Boolean = false
    ): Pair<MuteController, Triple<FakeAudio, FakePolicy, FakeStore>> {
        val policy = FakePolicy()
        val audio = FakeAudio(linked = linked, zenOnSilentInitial = zenOnSilent, policy = policy)
        val store = FakeStore()
        return MuteController(audio, policy, store, FakeLog()) to Triple(audio, policy, store)
    }

    // ---------- Tests ----------

    @Test
    fun mode1_separatedStreams_mutesOnlyNotification_andRestoresExactly() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, _, store) = f
        val r = c.engage(1)
        assertTrue(r is MuteController.EngageResult.Engaged)
        assertEquals(0, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertEquals(6, audio.vol[MuteController.STREAM_RING])
        assertEquals(4, audio.vol[MuteController.STREAM_SYSTEM])
        assertEquals(11, audio.vol[MuteController.STREAM_MUSIC])
        assertEquals(7, audio.vol[MuteController.STREAM_ALARM])
        assertEquals(MuteController.RINGER_MODE_NORMAL, audio.ringer)
        assertTrue(store.getBoolean(MuteController.KEY_ENGAGED, false))

        assertTrue(c.restoreRecordedState("test"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun mode1_linkedStreams_refused_fullRollback_noResidualChange() {
        // Stock-AOSP-phone behavior: notification write propagates to
        // ring+system and moves the ringer mode.
        val (c, f) = fixtureWithStore(linked = true)
        val (audio, policy, store) = f
        val before = HashMap(audio.vol)
        val r = c.engage(1)
        assertTrue(r is MuteController.EngageResult.Refused)
        assertEquals(before, audio.vol) // every stream back to the exact snapshot
        assertEquals(MuteController.RINGER_MODE_NORMAL, audio.ringer)
        assertEquals(MuteController.INTERRUPTION_FILTER_ALL, policy.filter)
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun mode1_zenSideEffect_refused_andFilterRolledBack() {
        // Notification write also moves the ringer on this fake; zen coupling on.
        val (c, f) = fixtureWithStore(linked = true, zenOnSilent = true)
        val (audio, policy, store) = f
        val r = c.engage(1)
        assertTrue(r is MuteController.EngageResult.Refused)
        assertEquals(MuteController.INTERRUPTION_FILTER_ALL, policy.filter)
        assertEquals(6, audio.vol[MuteController.STREAM_RING])
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun partialWriteFailure_rollsBackEarlierWrites_andDisengages() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, _, store) = f
        audio.failOnWriteStream = MuteController.STREAM_NOTIFICATION // the write fails
        val r = c.engage(1)
        assertTrue(r is MuteController.EngageResult.Aborted)
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION]) // unchanged
        assertEquals(6, audio.vol[MuteController.STREAM_RING])         // rolled back
        assertEquals(MuteController.RINGER_MODE_NORMAL, audio.ringer)
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun snapshotCommitFailure_noWritesAtAll() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, _, store) = f
        store.commitSucceeds = false
        val r = c.engage(1)
        assertTrue(r is MuteController.EngageResult.Aborted)
        assertTrue(audio.writes.isEmpty())
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun userChangeWhileMuted_wins_overRestore() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, _, store) = f
        c.engage(1)
        audio.vol[MuteController.STREAM_NOTIFICATION] = 3 // user raised it while muted
        assertTrue(c.restoreRecordedState("test"))
        assertEquals(3, audio.vol[MuteController.STREAM_NOTIFICATION]) // untouched
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun filterRepair_keptPending_whenAccessRevoked_thenSucceedsOnRetry() {
        // Simulate an adopted session where OUR write had moved the filter
        // (recorded as ours) and access was then revoked.
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        store.map[MuteController.KEY_ENGAGED] = true
        store.map[MuteController.KEY_MUTED_STREAMS] = "5"
        store.map["prev_vol_5"] = 5
        store.map[MuteController.KEY_PREV_FILTER] = MuteController.INTERRUPTION_FILTER_ALL
        store.map[MuteController.KEY_POST_FILTER] = 4
        store.map[MuteController.KEY_PREV_RINGER] = MuteController.RINGER_MODE_NORMAL
        store.map[MuteController.KEY_POST_RINGER] = MuteController.RINGER_MODE_NORMAL
        audio.vol[MuteController.STREAM_NOTIFICATION] = 0
        policy.filter = 4 // still the state we left
        policy.granted = false // revoked after the fact

        assertFalse(c.restoreRecordedState("retry-1")) // incomplete, kept pending
        assertTrue(store.getBoolean(MuteController.KEY_ENGAGED, false))
        assertEquals(4, policy.filter)

        policy.granted = true // user re-grants; a later app/service start retries
        assertTrue(c.restoreRecordedState("retry-2"))
        assertEquals(MuteController.INTERRUPTION_FILTER_ALL, policy.filter)
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun adoptedPersistedSession_restoresOriginalValues() {
        // Process died while muted; a NEW controller over the same persisted
        // store must roll back the ORIGINAL user values, never a re-snapshot.
        val policy = FakePolicy()
        val audio = FakeAudio(linked = false, policy = policy)
        val store = FakeStore()
        val log = FakeLog()
        val first = MuteController(audio, policy, store, log)
        first.engage(1)
        assertEquals(0, audio.vol[MuteController.STREAM_NOTIFICATION])
        // "Process death": new controller instance, same store and device state.
        val second = MuteController(audio, policy, store, log)
        assertTrue(second.restoreRecordedState("adopted after restart"))
        assertEquals(6, audio.vol[MuteController.STREAM_RING])
        assertEquals(11, audio.vol[MuteController.STREAM_MUSIC])
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
    }

    @Test
    fun restoreFailure_keepsSnapshot_andRetrySucceeds() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, _, store) = f
        c.engage(1)
        audio.failOnWriteStream = MuteController.STREAM_NOTIFICATION // restore write fails
        assertFalse(c.restoreRecordedState("attempt-1"))
        assertTrue(store.getBoolean(MuteController.KEY_ENGAGED, false)) // kept
        audio.failOnWriteStream = null
        assertTrue(c.restoreRecordedState("attempt-2"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
    }

    @Test
    fun midMuteUserFilterChange_reassertedAfterRestoreWritesClobberIt() {
        // Vendor zen coupling enabled only AFTER a clean engage: the user's
        // mid-mute DND change must survive OUR restore writes.
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, _) = f
        c.engage(1)
        audio.zenOnSilent = true
        policy.filter = 4 // user's own mid-mute DND choice
        assertTrue(c.restoreRecordedState("test"))
        assertEquals(4, policy.filter) // user's choice re-asserted, not clobbered
    }

    @Test
    fun restoreWithoutEngagement_isNoOp() {
        val (c, _) = fixtureWithStore(linked = false)
        assertTrue(c.restoreRecordedState("nothing to do"))
    }

    @Test
    fun engageWithoutPolicyAccess_makesNoWrites() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        policy.granted = false
        val r = c.engage(1)
        assertTrue(r is MuteController.EngageResult.NotPossible)
        assertTrue(audio.writes.isEmpty())
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    // ---------- Pilot build: total mode must be unreachable ----------

    @Test
    fun pilot_totalMode_cannotEngage_noWrites_noSnapshot() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        val r = c.engage(2)
        assertTrue(r is MuteController.EngageResult.NotPossible)
        assertTrue(audio.writes.isEmpty())
        assertEquals(6, audio.vol[MuteController.STREAM_RING])
        assertEquals(11, audio.vol[MuteController.STREAM_MUSIC])
        assertEquals(MuteController.INTERRUPTION_FILTER_ALL, policy.filter)
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
    }

    @Test
    fun pilot_unknownModes_cannotEngage() {
        for (m in listOf(-1, 3, 99)) {
            val (c, f) = fixtureWithStore(linked = false)
            assertTrue(c.engage(m) is MuteController.EngageResult.NotPossible)
            assertTrue(f.first.writes.isEmpty())
        }
    }

    @Test
    fun pilot_modeCycle_isOnlyDiagnosticAndNotifications() {
        assertTrue(MuteController.PILOT_MODE1_ONLY)
        assertEquals(1, MuteController.nextMode(0))
        assertEquals(0, MuteController.nextMode(1))
        // Stale/foreign values (e.g. total=2 left by another build) clamp to
        // diagnostic and never advance into total.
        assertEquals(0, MuteController.sanitizeMode(2))
        assertEquals(1, MuteController.nextMode(2))
        assertEquals(0, MuteController.nextMode(1))
        var m = 0
        val seen = HashSet<Int>()
        repeat(10) { m = MuteController.nextMode(m); seen.add(m) }
        assertEquals(setOf(0, 1), seen)
    }

    @Test
    fun pilot_mode1_stillEngagesAndRestores() {
        val (c, f) = fixtureWithStore(linked = false)
        assertTrue(c.engage(1) is MuteController.EngageResult.Engaged)
        assertEquals(0, f.first.vol[MuteController.STREAM_NOTIFICATION])
        assertEquals(6, f.first.vol[MuteController.STREAM_RING])
        assertTrue(c.restoreRecordedState("t"))
    }

    // ---------- Recovery after process death (stale "running" flag) ----------

    @Test
    fun selfHealDecision_ignoresStaleRunningFlag_usesLivenessAndPersistedSession() {
        assertTrue(MuteController.needsSelfHeal(serviceAliveInThisProcess = false, engagedPersisted = true))
        assertFalse(MuteController.needsSelfHeal(serviceAliveInThisProcess = true, engagedPersisted = true))
        assertFalse(MuteController.needsSelfHeal(serviceAliveInThisProcess = false, engagedPersisted = false))
        assertFalse(MuteController.needsSelfHeal(serviceAliveInThisProcess = true, engagedPersisted = false))
    }

    @Test
    fun killedWhileMuted_staleRunningFlag_openAppRestores() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        c.engage(1)
        store.edit().putBoolean("service_running", true).commit() // stale: never cleared by a kill
        assertEquals(0, audio.vol[MuteController.STREAM_NOTIFICATION])
        // New process: no live service, persisted session present.
        assertTrue(MuteController.needsSelfHeal(false, store.getBoolean(MuteController.KEY_ENGAGED, false)))
        val reopened = MuteController(audio, policy, store, FakeLog())
        assertTrue(reopened.restoreRecordedState("app open"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, false))
        // After a successful heal nothing more is needed.
        assertFalse(MuteController.needsSelfHeal(false, store.getBoolean(MuteController.KEY_ENGAGED, false)))
    }

    @Test
    fun reopenRestoreFailure_keepsSnapshot_andLaterReopenRetries() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        c.engage(1)
        audio.failOnWriteStream = MuteController.STREAM_NOTIFICATION
        assertFalse(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("open-1"))
        assertTrue(MuteController.needsSelfHeal(false, store.getBoolean(MuteController.KEY_ENGAGED, false)))
        audio.failOnWriteStream = null
        assertTrue(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("open-2"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
    }

    @Test
    fun killedWhileMuted_userRaisedBellByHand_restoreKeepsUsersValue() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        c.engage(1)
        audio.vol[MuteController.STREAM_NOTIFICATION] = 3 // user fixed it manually
        assertTrue(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("app open"))
        assertEquals(3, audio.vol[MuteController.STREAM_NOTIFICATION])
    }

    @Test
    fun restoreWhenNothingEngaged_makesNoWrites() {
        val (_, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        val before = audio.writes.size
        assertTrue(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("open"))
        assertEquals(before, audio.writes.size)
    }

    @Test
    fun processDiedBeforePostStateRecorded_restoreRaisesVolumeButLeavesUnknownRingerAndDnd() {
        val policy = FakePolicy(); val audio = FakeAudio(policy = policy); val store = FakeStore(); val log = FakeLog()
        val c = MuteController(audio, policy, store, log)
        c.engage(1)
        // simulate death before STEP 4; ringer and DND now differ from the original: who did it is unknown
        store.edit().putInt(MuteController.KEY_POST_RINGER, -1).putInt(MuteController.KEY_POST_FILTER, -1).commit()
        audio.ringer = MuteController.RINGER_MODE_VIBRATE
        policy.filter = 4
        assertTrue(MuteController(audio, policy, store, log).restoreRecordedState("open"))
        assertEquals(MuteController.RINGER_MODE_VIBRATE, audio.ringer) // untouched
        assertEquals(4, policy.filter) // untouched
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertTrue(log.anyContaining("cannot tell who changed it"))
    }

    @Test
    fun engageClearsStalePostValuesInTheSnapshotCommit() {
        val (c, f) = fixtureWithStore(linked = false)
        val (_, _, store) = f
        store.edit().putInt(MuteController.KEY_POST_RINGER, 1).commit()
        store.commitSucceeds = true
        c.engage(1)
        // after a full engage the post value is the REAL post-mute ringer (2), not the stale 1
        assertEquals(MuteController.RINGER_MODE_NORMAL, store.getInt(MuteController.KEY_POST_RINGER, -9))
    }

    @Test
    fun restoreDiskWriteFails_audioIsRestored_memoryCleared_diskMayStillSayEngaged_logsIt() {
        val (_, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        val log = FakeLog()
        MuteController(audio, policy, store, log).engage(1)
        store.commitSucceeds = false
        assertTrue(MuteController(audio, policy, store, log).restoreRecordedState("open"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, true)) // memory: cleared (real SharedPreferences contract)
        assertEquals(true, store.disk[MuteController.KEY_ENGAGED]) // disk: stale
        assertTrue(log.anyContaining("PERSISTENCE UNCONFIRMED"))
    }

    @Test
    fun snapshotDiskWriteFails_abortsAndClearsInMemoryEngaged() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, _, store) = f
        store.commitSucceeds = false
        assertTrue(c.engage(1) is MuteController.EngageResult.Aborted)
        assertTrue(audio.writes.isEmpty())
        assertFalse(store.getBoolean(MuteController.KEY_ENGAGED, true))
    }

    @Test
    fun engageWithUnclearedSavedSession_keepsOriginalSnapshot_noNewWrites() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        c.engage(1)
        audio.failOnWriteStream = MuteController.STREAM_NOTIFICATION
        assertFalse(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("fails"))
        audio.failOnWriteStream = null
        val writesBefore = audio.writes.size
        // next recording: service thinks it is not engaged and calls engage again
        val r = MuteController(audio, policy, store, FakeLog()).engage(1)
        assertTrue(r.engaged)
        assertEquals(writesBefore, audio.writes.size)
        assertEquals(5, store.getInt("prev_vol_5", -1)) // original baseline NOT overwritten with the muted 0
        assertTrue(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("retry"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
    }

    @Test
    fun limitation_userSetBellToZeroAfterKill_isIndistinguishableFromOurMute_restoreRaisesIt() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        c.engage(1)
        // The user deliberately keeps the bell at 0: same value as our mute.
        assertTrue(MuteController(audio, policy, store, FakeLog()).restoreRecordedState("open"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
    }

    @Test
    fun startupSuppressionRule() {
        assertTrue(MuteController.shouldSuppressAtStartup(true, false))
        assertFalse(MuteController.shouldSuppressAtStartup(true, true))
        assertFalse(MuteController.shouldSuppressAtStartup(false, false))
        assertFalse(MuteController.shouldSuppressAtStartup(false, true))
    }

    private fun diedMidEngageWithMovedPolicy(): Triple<FakeAudio, FakePolicy, FakeStore> {
        val policy = FakePolicy(); val audio = FakeAudio(policy = policy); val store = FakeStore()
        MuteController(audio, policy, store, FakeLog()).engage(1)
        store.edit().putInt(MuteController.KEY_POST_RINGER, -1).putInt(MuteController.KEY_POST_FILTER, -1)
            .putInt("mode", 1).commit()
        audio.ringer = MuteController.RINGER_MODE_VIBRATE
        return Triple(audio, policy, store)
    }

    @Test
    fun unknownPolicyAfterRestore_isNotLabelledPlainRestored_flagsReview_forcesDiagnostic_refusesToArm() {
        val (audio, policy, store) = diedMidEngageWithMovedPolicy()
        val log = FakeLog()
        assertTrue(MuteController(audio, policy, store, log).restoreRecordedState("open"))
        assertEquals(MuteController.RINGER_MODE_VIBRATE, audio.ringer) // user settings not overwritten
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertFalse(log.anyContaining("RESTORED (open)"))
        assertTrue(log.anyContaining("RESTORED AUDIO ONLY"))
        assertTrue(store.getString(MuteController.KEY_NEEDS_REVIEW, null) != null)
        assertEquals(0, store.getInt("mode", -1))
        val writes = audio.writes.size
        val r = MuteController(audio, policy, store, log).engage(1)
        assertFalse(r.engaged)
        assertEquals(writes, audio.writes.size)
        assertTrue(log.anyContaining("NOT MUTING"))
    }

    @Test
    fun review_clearsAutomaticallyOnlyWhenPolicyMatchesOriginals() {
        val (audio, policy, store) = diedMidEngageWithMovedPolicy()
        val c = MuteController(audio, policy, store, FakeLog())
        c.restoreRecordedState("open")
        c.refreshReview()
        assertTrue(c.reviewNote() != null) // still differs: stays flagged
        audio.ringer = MuteController.RINGER_MODE_NORMAL // user put it back
        c.refreshReview()
        assertEquals(null, c.reviewNote())
        assertTrue(c.engage(1).engaged) // can arm again
    }

    @Test
    fun review_clearsOnExplicitUserAcknowledgement() {
        val (audio, policy, store) = diedMidEngageWithMovedPolicy()
        val c = MuteController(audio, policy, store, FakeLog())
        c.restoreRecordedState("open")
        c.acknowledgeReview()
        assertEquals(null, c.reviewNote())
    }

    @Test
    fun cleanRestore_setsNoReviewAndKeepsMode() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        store.edit().putInt("mode", 1).commit()
        c.engage(1)
        val log = FakeLog()
        assertTrue(MuteController(audio, policy, store, log).restoreRecordedState("open"))
        assertEquals(null, store.getString(MuteController.KEY_NEEDS_REVIEW, null))
        assertEquals(1, store.getInt("mode", -1))
        assertTrue(log.anyContaining("RESTORED (open)"))
    }

    @Test
    fun persistenceUnconfirmed_blocksArming_forcesDiagnostic_andIsNotAutoCleared() {
        val (c, f) = fixtureWithStore(linked = false)
        val (audio, policy, store) = f
        store.edit().putInt("mode", 1).commit()
        c.engage(1)
        store.commitSucceeds = false
        val log = FakeLog()
        val c2 = MuteController(audio, policy, store, log)
        assertTrue(c2.restoreRecordedState("open"))
        assertTrue(log.anyContaining("PERSISTENCE UNCONFIRMED"))
        assertTrue(log.anyContaining("NOT harmless"))
        assertEquals(5, audio.vol[MuteController.STREAM_NOTIFICATION])
        assertTrue(c2.reviewNote() != null)
        assertEquals(0, store.getInt("mode", -1))
        c2.refreshReview() // policy matches originals, but this cause must not auto-clear
        assertTrue(c2.reviewNote() != null)
        assertFalse(c2.engage(1).engaged)
        c2.acknowledgeReview()
        assertEquals(null, c2.reviewNote())
    }
}
