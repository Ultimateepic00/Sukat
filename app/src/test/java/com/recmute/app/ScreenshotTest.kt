package com.recmute.app

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.core.view.captureToBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

/** Simulated UI render (Robolectric native graphics), NOT a real phone screenshot. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class ScreenshotTest {
    private fun save(b: Bitmap, name: String) {
        val d = File("/tmp/shots"); d.mkdirs()
        File(d, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shot(v: android.view.View, w: Int = 1080, h: Int = 2340): Bitmap {
        v.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.AT_MOST)
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        v.draw(android.graphics.Canvas(bmp))
        return bmp
    }

    @Test fun reviewStatusAndDialog() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        val prefs = ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION)
            .putString(MuteController.KEY_NEEDS_REVIEW, "ringer is vibrate, it was normal before").commit()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        save(shot(a.get().window.decorView), "status_review.png")
        a.get().findViewById<android.widget.Button>(R.id.btnRestore).performClick()
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        save(shot(d.window!!.decorView, 940), "dialog_review.png")
    }

    @Test fun mainScreenDiagnostic() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        val prefs = ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).commit()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        save(shot(a.get().window.decorView), "main_version.png")
    }

    private fun grantAll(ctx: Context) {
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).setIgnoringBatteryOptimizations(ctx.packageName, true)
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        org.robolectric.Shadows.shadowOf(ops).setMode(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName, android.app.AppOpsManager.MODE_ALLOWED)
    }

    @Test fun grantedHomes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        grantAll(ctx)
        full(setup(false, false), "gr_light.png")
        full(setup(false, true, 0), "gr_glass.png")
        full(setup(true, true, 1), "gr_glass_dark.png")
        full(setup(true, false), "gr_dark.png")
    }

    private fun setup(dark: Boolean, glass: Boolean, bg: Int = 0): org.robolectric.android.controller.ActivityController<MainActivity> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear()
            .putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 1).commit()
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear()
            .putBoolean(MainActivity.K_ONB, true).putBoolean(MainActivity.K_DARK, dark).putBoolean(MainActivity.K_GLASS, glass).putInt(MainActivity.K_BG, bg).commit()
        return Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    private fun full(a: org.robolectric.android.controller.ActivityController<MainActivity>, name: String) {
        val v = a.get().findViewById<android.view.View>(R.id.root)
        v.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        save(bmp, name)
    }

    /** First-run flow, simulated render (not a phone): language, look, intro, permissions; both languages. */
    private fun onboard(lang: String?, step: Int, glass: Boolean = false, perms: Boolean = false): org.robolectric.android.controller.ActivityController<MainActivity> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(perms)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val e = ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear()
        if (lang != null) e.putString(Lang.K_LANG, lang).putInt(MainActivity.K_OBSTEP, step)
        e.putBoolean(MainActivity.K_GLASS, glass)
        e.commit()
        return Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    @Test fun onboardingFlowRenders() {
        full(onboard(null, 0), "ob0_language.png")
        for ((lang, tag) in listOf("ar" to "ar", "en" to "en")) {
            var a = onboard(lang, 1); full(a, "ob1_theme_$tag.png")
            a = onboard(lang, 1, glass = true); full(a, "ob1_theme_glass_$tag.png")
            a = onboard(lang, 2); full(a, "ob2_intro_$tag.png")
            a = onboard(lang, 3); full(a, "ob3_perms_$tag.png")
        }
        val a = onboard("ar", 3)
        val nm = a.get().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(android.view.View.VISIBLE, a.get().findViewById<android.view.View>(R.id.pageOnboard).visibility)
        assertEquals(android.view.View.GONE, a.get().findViewById<android.view.View>(R.id.pageHome).visibility)
        a.get().findViewById<android.view.View>(R.id.obNext).performClick()
        assertEquals(android.view.View.VISIBLE, a.get().findViewById<android.view.View>(R.id.pageHome).visibility)
        assertTrue(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).getBoolean(MainActivity.K_ONB, false))
        // default status on a fresh install: notifications-only line, and the missing permission is named
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)
        assertEquals(1, MuteService.readMode(prefs))
        full(a, "home_default_missing_perm_ar.png")
        val b = onboard("en", 3, perms = true); b.get().findViewById<android.view.View>(R.id.obNext).performClick()
        full(b, "home_default_en.png")
        b.get().findViewById<android.view.View>(R.id.rowAdvanced).performClick(); full(b, "advanced_en.png")
    }

    @Test fun runningRenders() {
        MuteService.aliveInThisProcess = true
        try {
            var a = setup(false, false); full(a, "run_light.png")
            a = setup(true, true, 1); full(a, "run_glass_dark.png")
            a.get().findViewById<android.view.View>(R.id.rowAppearance).performClick(); a.get().findViewById<android.widget.Switch>(R.id.swGlass).isChecked = true; full(a, "run_appearance_glass_on.png")
        } finally { MuteService.aliveInThisProcess = false }
    }

    private fun putOwnPhoto(ctx: Context) {
        val bmp = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).drawColor(0xFF8A5A9A.toInt())
        java.io.File(ctx.filesDir, MainActivity.USER_BG).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test fun photoAndDialogRenders() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        putOwnPhoto(ctx)
        var a = setup(true, true, 3)
        a.get().findViewById<android.view.View>(R.id.rowAppearance).performClick(); full(a, "ph_appearance_own.png")
        a.get().findViewById<android.view.View>(R.id.btnRemovePhoto).performClick(); full(a, "ph_appearance_removed.png")
        assertFalse(java.io.File(ctx.filesDir, MainActivity.USER_BG).exists())
        assertEquals(0, ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).getInt(MainActivity.K_BG, -1))
        putOwnPhoto(ctx)
        a = onboard("ar", 1, glass = true); full(a, "ph_onb_glass.png")
        a = setup(true, true, 1)
        a.get().findViewById<android.view.View>(R.id.rowAdvanced).performClick()
        a.get().findViewById<android.view.View>(R.id.rowLimits).performClick()
        save(shot(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, 980), "dlg_limits_dark.png")
        a.get().findViewById<android.view.View>(R.id.rowLicenses).performClick()
        save(shot(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, 980), "dlg_licenses_dark.png")
    }

    @Test fun uiRenders() {
        var a = setup(false, false); full(a, "ui_home_light.png")
        a.get().findViewById<android.view.View>(R.id.rowAdvanced).performClick(); full(a, "ui_advanced_light.png")
        a.get().onBackPressed()
        a.get().findViewById<android.view.View>(R.id.rowAppearance).performClick(); full(a, "ui_appearance_light.png")
        a = setup(true, false); full(a, "ui_home_dark.png")
        a = setup(false, true, 0); full(a, "ui_home_glass.png")
        a = setup(true, true, 1); full(a, "ui_home_glass_dark.png")
        a.get().findViewById<android.view.View>(R.id.rowAdvanced).performClick(); full(a, "ui_advanced_dark.png")
    }

    private fun reachability(scale: Float, tag: String) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val a = setup(false, false)
        val act = a.get()
        val footer = act.findViewById<android.view.View>(R.id.footer)
        listOf(R.id.pageHome to null, R.id.pageAdvanced to R.id.rowAdvanced, R.id.pageAppearance to R.id.rowAppearance).forEach { (page, row) ->
            if (row != null) act.findViewById<android.view.View>(row).performClick()
            val sv = act.findViewById<android.widget.ScrollView>(page)
            val root = act.findViewById<android.view.View>(R.id.root)
            root.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1080, 2340)
            // the scroll viewport must end where the footer starts (no overlap), and scrolling to the end must show the last child
            org.junit.Assert.assertTrue("page " + page + " bottom " + sv.bottom + " footer top " + footer.top, sv.bottom <= footer.top)
            val content = sv.getChildAt(0)
            val maxScroll = maxOf(0, content.height - sv.height)
            sv.scrollTo(0, maxScroll)
            val lastBottom = content.bottom - sv.scrollY
            org.junit.Assert.assertTrue("last child hidden: " + lastBottom + " vs " + sv.height, lastBottom <= sv.height)
            val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bmp))
            save(bmp, "reach_" + tag + "_" + page + ".png")
            if (row != null) act.onBackPressed()
        }
    }

    @Test fun reachability_fontScale1() = reachability(1.0f, "s10")
    @Test fun reachability_fontScale13() = reachability(1.3f, "s13")

    private fun fullHome(scale: Float, tag: String) {
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val act = setup(false, false).get()
        val sv = act.findViewById<android.widget.ScrollView>(R.id.pageHome)
        val c = sv.getChildAt(0)
        c.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, 1080, c.measuredHeight)
        val bmp = Bitmap.createBitmap(1080, c.measuredHeight, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.parseColor("#F7F3EA"))
        c.draw(android.graphics.Canvas(bmp))
        save(bmp, "fullhome_" + tag + ".png")
        // viewport at end of scroll, with footer
        val root = act.findViewById<android.view.View>(R.id.root)
        root.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1080, 2340)
        sv.scrollTo(0, maxOf(0, c.height - sv.height))
        val b2 = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(b2))
        save(b2, "endscroll_" + tag + ".png")
    }
    @Test fun fullHome10() = fullHome(1.0f, "s10")
    @Test fun fullHome13() = fullHome(1.3f, "s13")

    @Test fun fullHomeNoDnd() {
        val a = setup(false, false)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(false)
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val c = act.findViewById<android.widget.ScrollView>(R.id.pageHome).getChildAt(0)
        c.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, 1080, c.measuredHeight)
        val bmp = Bitmap.createBitmap(1080, c.measuredHeight, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.parseColor("#F7F3EA"))
        c.draw(android.graphics.Canvas(bmp))
        save(bmp, "fullhome_nodnd.png")
    }
}
