package com.recmute.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Runs the REAL MainActivity / MuteService / BootReceiver code under
 * Robolectric (simulated Android framework on the JVM, NOT a phone).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryLifecycleTest {
    private lateinit var ctx: Context
    private lateinit var audio: AudioManager
    private lateinit var prefs: android.content.SharedPreferences

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        prefs = ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        MuteService.aliveInThisProcess = false
        audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 5, 0)
    }

    private val services = mutableListOf<org.robolectric.android.controller.ServiceController<MuteService>>()
    private val activities = mutableListOf<org.robolectric.android.controller.ActivityController<MainActivity>>()

    /** Explicit teardown: no service, activity, dialog, listener or queued looper task leaks between tests. */
    @After fun tearDown() {
        org.robolectric.shadows.ShadowDialog.getLatestDialog()?.dismiss()
        activities.forEach { try { it.pause().stop().destroy() } catch (_: Throwable) {} }
        services.forEach { try { it.destroy() } catch (_: Throwable) {} }
        EventLog.listener = null
        MuteService.aliveInThisProcess = false
        org.robolectric.shadows.ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun newService() = Robolectric.buildService(MuteService::class.java).create().also { services.add(it) }
    private fun newActivity() = Robolectric.buildActivity(MainActivity::class.java).setup().also { activities.add(it) }

    private fun notif() = audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)

    /** Simulates the state a killed process leaves: muted, snapshot persisted, flags stale. */
    private fun leaveKilledWhileMuted() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 1).commit()
        val c = MuteService.controllerFor(ctx)
        assertTrue(c.engage(1).engaged)
        assertEquals(0, notif())
        prefs.edit().putBoolean(MuteService.KEY_RUNNING, true).commit() // stale
        MuteService.aliveInThisProcess = false // fresh process
    }

    @Test fun reopenAfterKill_restoresViaActivity() {
        leaveKilledWhileMuted()
        newActivity()
        assertEquals(5, notif())
        assertFalse(prefs.getBoolean(MuteController.KEY_ENGAGED, true))
    }

    @Test fun reopenWithLiveService_doesNotTouchMute() {
        leaveKilledWhileMuted()
        val svc = newService() // adopts
        assertTrue(MuteService.aliveInThisProcess)
        newActivity()
        assertEquals(0, notif()) // activity must not fight a live service
        svc.destroy() // destroy restores
        assertEquals(5, notif())
        assertFalse(MuteService.aliveInThisProcess)
    }

    @Test fun stickyRestartAfterHeal_whileRecordingOngoing_doesNotRemute() {
        leaveKilledWhileMuted()
        newActivity() // heals
        assertEquals(5, notif())
        // recording is still going when the sticky restart arrives
        shadowOf(audio).setActiveRecordingConfigurations(listOf(recordingConfig()), false)
        prefs.edit().putBoolean(MuteService.KEY_FILTER_FG, false).commit()
        newService()
        assertEquals(5, notif())
        assertTrue(EventLog.all().contains("recording already in progress at listener start"))
    }

    @Test fun stickyRestartBeforeHeal_adoptsAndRestoresWhenRecordingEnds() {
        leaveKilledWhileMuted()
        shadowOf(audio).setActiveRecordingConfigurations(listOf(recordingConfig()), false)
        val svc = newService()
        assertEquals(0, notif()) // still muted, adopted
        shadowOf(audio).setActiveRecordingConfigurations(emptyList(), true)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(3000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(5, notif())
        svc.destroy()
    }

    @Test fun repeatedResumeAfterHeal_isNoOp() {
        leaveKilledWhileMuted()
        val a = newActivity()
        assertEquals(5, notif())
        a.pause().resume()
        assertEquals(5, notif())
    }

    private fun recordingConfig(): android.media.AudioRecordingConfiguration =
        shadowOf(audio).createActiveRecordingConfiguration(1234, android.media.MediaRecorder.AudioSource.MIC, "com.whatsapp")

    /** The themed dialog lays out [negative, positive]: pick by position, since the activity may use another locale than the test context. */
    private fun dlgButton(d: android.app.Dialog, res: Int): android.widget.Button {
        val all = ArrayList<android.widget.Button>()
        fun walk(v: android.view.View) { if (v is android.widget.Button) all.add(v); if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(d.window!!.decorView)
        return if (res == R.string.rv_cancel) all.first() else all.last()
    }

    @Test fun restoreButtonInReview_showsConfirmation_cancelKeepsBlock_confirmClears() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putString(MuteController.KEY_NEEDS_REVIEW, "ringer is 1, saved original 2").commit()
        val a = newActivity()
        val btn = a.get().findViewById<android.widget.Button>(R.id.btnRestore)
        btn.performClick()
        var dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        dlgButton(dialog, R.string.rv_cancel).performClick(); org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(prefs.getString(MuteController.KEY_NEEDS_REVIEW, null) != null) // cancel: still blocked
        btn.performClick()
        dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        dlgButton(dialog, R.string.rv_ok).performClick(); org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(null, prefs.getString(MuteController.KEY_NEEDS_REVIEW, null))
    }

    @Test fun upgradeFromOlder_savedMode_isMovedToNotificationsOnlyDefault_andTotalIsUnreachable() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, 2).putInt(MuteService.KEY_MODE, 0).commit() // older install, diagnostic armed
        assertEquals(1, MuteService.readMode(prefs))
        assertEquals(MuteService.PILOT_INIT_VERSION, prefs.getInt(MuteService.KEY_PILOT_INIT, 0))
        prefs.edit().putInt(MuteService.KEY_MODE, 2).commit() // a stored total mode
        assertEquals(1, MuteService.readMode(prefs))
        prefs.edit().putInt(MuteService.KEY_MODE, 0).commit() // user picked diagnostic in Advanced after the upgrade
        assertEquals(0, MuteService.readMode(prefs))
        assertEquals(1, MuteController.nextMode(0))
        assertEquals(0, MuteController.nextMode(1))
        assertTrue(MuteController.PILOT_MODE1_ONLY)
        assertEquals(1, MuteController.MAX_MODE)
        prefs.edit().clear().commit() // fresh install: notifications only, no experimental label at the primary entry
        assertEquals(1, MuteService.readMode(prefs))
    }

    @Test fun upgradeFrom094_savedDiagnosticMode_movesToNotificationsOnlyOnce() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, 4).putInt(MuteService.KEY_MODE, 0).commit()
        assertEquals(1, MuteService.readMode(prefs))
        assertEquals(5, MuteService.PILOT_INIT_VERSION)
    }

    @Test fun statusShowsRuntimeVersion_andFollowsListenerLifecycle() {
        val a = newActivity()
        val status = a.get().findViewById<android.widget.TextView>(R.id.statusView)
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val info = a.get().findViewById<android.widget.TextView>(R.id.versionInfoView).text.toString()
        assertEquals("Sukat " + pi.versionName + " (build " + pi.longVersionCode + ")", info)
        assertTrue(a.get().findViewById<android.widget.TextView>(R.id.versionView).text.toString().startsWith("نسخة "))
        assertEquals("السُكات واقف", status.text.toString())
        // Start tap alone must not claim running before the service exists.
        a.get().findViewById<android.widget.Button>(R.id.btnStart).performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val s = newService() // service lifecycle, as the OS would run it
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("السُكات شغّال", status.text.toString())
        assertEquals("إيقاف السُكات", a.get().findViewById<android.widget.Button>(R.id.btnStart).text.toString())
        s.destroy()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("السُكات واقف", status.text.toString())
    }

    @Test fun upgradeFrom092_keepsSavedModeAndFilter() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, 4).putInt(MuteService.KEY_MODE, 1).putBoolean(MuteService.KEY_FILTER_FG, false).commit()
        assertEquals(1, MuteService.readMode(prefs))
        val a = newActivity()
        assertTrue(a.get().findViewById<android.widget.RadioButton>(R.id.radioNotif).isChecked)
        assertEquals(0, a.get().resources.getIdentifier("radioFilterAny", "id", a.get().packageName))
        assertEquals(1, prefs.getInt(MuteService.KEY_MODE, -1))
    }

    @Test fun advancedRadios_writeSameModeAndFilterPrefs_andTotalStaysUnreachable() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).commit()
        val a = newActivity()
        a.get().findViewById<android.widget.RadioButton>(R.id.radioNotif).performClick()
        assertEquals(1, prefs.getInt(MuteService.KEY_MODE, -1))
        a.get().findViewById<android.widget.RadioButton>(R.id.radioDiag).performClick()
        assertEquals(0, prefs.getInt(MuteService.KEY_MODE, -1))
        assertFalse(prefs.contains(MuteService.KEY_FILTER_FG))
        assertEquals(1, MuteController.MAX_MODE)
    }

    @Test fun layoutIsRtl_footerPresent_andModeLineIsPlainWhenDiagnostic() {
        prefs.edit().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 0).commit()
        val a = newActivity()
        val act = a.get()
        assertEquals(android.view.View.LAYOUT_DIRECTION_RTL, act.findViewById<android.view.View>(R.id.root).layoutDirection)
        assertTrue(act.findViewById<android.widget.TextView>(R.id.statusMode).text.toString().contains("ومش بيغيّر أي صوت"))
        val c = act.findViewById<android.widget.TextView>(R.id.copyrightView).text.toString()
        assertTrue(c, c.startsWith("جميع الحقوق محفوظة لعمر تامر"))
        assertTrue(c, c.contains("©") && c.contains("٢٠٢٦"))
        assertEquals("سُكات | Sukat", act.getString(R.string.app_name))
    }

    @Test fun homeNamesMissingPermission_noLongGuide_andStartWithoutDndDoesNotRun() {
        prefs.edit().clear().commit()
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(MainActivity.K_ONB, true).commit()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(false)
        val a = newActivity()
        assertEquals(android.view.View.GONE, a.get().findViewById<android.view.View>(R.id.permGuide).visibility)
        val detail = a.get().findViewById<android.widget.TextView>(R.id.statusDetail).text.toString()
        assertTrue(detail, detail.contains(a.get().getString(R.string.perm_dnd)))
        assertEquals(1, MuteService.readMode(prefs)) // default: notifications only
        a.get().findViewById<android.widget.Button>(R.id.btnStart).performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertFalse(MuteService.aliveInThisProcess)
        assertEquals("السُكات واقف", a.get().findViewById<android.widget.TextView>(R.id.statusView).text.toString())
        val g = a.get().getString(R.string.guide_footer)
        assertTrue(g, g.contains("مالوش إذن إنترنت"))
    }

    @Test fun appearanceChoicesPersistAcrossRecreate() {
        val a = newActivity()
        a.get().findViewById<android.widget.Button>(R.id.btnDark).performClick()
        a.get().findViewById<android.widget.Switch>(R.id.swGlass).isChecked = true
        a.get().findViewById<android.view.View>(R.id.bgThumb1).performClick()
        val ui = ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE)
        assertTrue(ui.getBoolean(MainActivity.K_DARK, false))
        assertTrue(ui.getBoolean(MainActivity.K_GLASS, false))
        assertEquals(1, ui.getInt(MainActivity.K_BG, -1))
        val b = newActivity()
        assertTrue(b.get().findViewById<android.widget.Switch>(R.id.swGlass).isChecked)
        assertEquals(android.view.View.VISIBLE, b.get().findViewById<android.view.View>(R.id.bgImage).visibility)
    }
}
