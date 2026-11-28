package com.recmute.app

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.0.0: opt-in dynamic colours, app icon choice. Simulated render, NOT a real phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class Release100Test {
    private fun save(b: Bitmap, name: String) {
        val d = File("/tmp/shots2"); d.mkdirs()
        File(d, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun setup(dark: Boolean, glass: Boolean, dyn: Boolean = false, bg: Int = 0): org.robolectric.android.controller.ActivityController<MainActivity> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).setIgnoringBatteryOptimizations(ctx.packageName, true)
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        shadowOf(ops).setMode(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName, android.app.AppOpsManager.MODE_ALLOWED)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear()
            .putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 1).commit()
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear()
            .putBoolean(MainActivity.K_ONB, true).putBoolean(MainActivity.K_DARK, dark).putBoolean(MainActivity.K_GLASS, glass)
            .putBoolean(MainActivity.K_DYN, dyn).putInt(MainActivity.K_BG, bg).commit()
        return Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    private fun full(a: org.robolectric.android.controller.ActivityController<MainActivity>, name: String) {
        val v = a.get().findViewById<View>(R.id.root)
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        save(bmp, name)
    }

    private fun home(dark: Boolean, glass: Boolean, name: String) {
        val a = setup(dark, glass)
        full(a, name)
        val act = a.get()
        val sv = act.findViewById<android.widget.ScrollView>(R.id.pageHome)
        assertTrue("home scrolls: content " + sv.getChildAt(0).height + " vs " + sv.height, sv.getChildAt(0).height <= sv.height)
    }

    private fun scrolledTo(a: org.robolectric.android.controller.ActivityController<MainActivity>, id: Int, name: String) {
        val act = a.get()
        val v = act.findViewById<View>(R.id.root)
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        var p = act.findViewById<View>(id).parent
        while (p != null && p !is android.widget.ScrollView) p = p.parent
        (p as android.widget.ScrollView).scrollTo(0, act.findViewById<View>(id).top - 150)
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        save(bmp, name)
    }

    @Test fun glassStylePresets() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (dark in listOf(false, true)) {
            for (i in MainActivity.GS_PRESETS.indices) {
                val a = setup(dark, true)
                val act = a.get()
                act.findViewById<View>(R.id.rowAppearance).performClick()
                val row = act.findViewById<android.view.ViewGroup>(R.id.gsRow)
                assertEquals(5, row.childCount)
                row.getChildAt(i).performClick()
                assertEquals(i, ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).getInt(MainActivity.K_GS_PRESET, 0))
                scrolledTo(a, R.id.gsBox, "gs_" + (if (dark) "dark" else "light") + "_" + i + ".png")
                if (i == 1 || i == 4) {
                    val b = Robolectric.buildActivity(MainActivity::class.java).setup()
                    full(b, "gshome_" + (if (dark) "dark" else "light") + "_" + i + ".png")
                }
            }
        }
    }

    @Test fun glassStyleIsOnlyInGlassModeAndDefaultsToOriginal() {
        val flat = setup(false, false).get()
        assertEquals(View.GONE, flat.findViewById<View>(R.id.gsBox).visibility)
        val g = setup(false, true).get()
        assertEquals(View.VISIBLE, g.findViewById<View>(R.id.gsBox).visibility)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(0, ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).getInt(MainActivity.K_GS_PRESET, 0))
        g.findViewById<android.view.ViewGroup>(R.id.gsRow).getChildAt(3).performClick()
        val again = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals(3, ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).getInt(MainActivity.K_GS_PRESET, 0))
        assertEquals(View.VISIBLE, again.findViewById<View>(R.id.gsBox).visibility)
    }

    @Test fun firstFrameBackgroundMatchesSavedMode() {
        for ((dark, expected) in listOf(false to 0xFFF7F3EA.toInt(), true to 0xFF101622.toInt())) {
            val act = setup(dark, false).get()
            val bg = act.window.decorView.background as android.graphics.drawable.ColorDrawable
            assertEquals(expected, bg.color)
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(R.style.Theme_Sukat, ctx.packageManager.getApplicationInfo(ctx.packageName, 0).theme)
    }

    @Test fun chipHomes() {
        home(false, false, "home_flat_light.png")
        home(true, false, "home_flat_dark.png")
        home(false, true, "home_glass_light.png")
        home(true, true, "home_glass_dark.png")
    }

    @Test fun appearancePages() {
        for ((dark, glass) in listOf(false to false, true to false, false to true, true to true)) {
            val tag = (if (dark) "dark" else "light") + (if (glass) "_glass" else "_flat")
            var a = setup(dark, glass)
            a.get().findViewById<View>(R.id.rowAppearance).performClick(); full(a, "appearance_$tag.png")
            a = setup(dark, glass, dyn = true)
            a.get().findViewById<View>(R.id.rowAppearance).performClick(); full(a, "appearance_dyn_$tag.png")
            full(setup(dark, glass, dyn = true), "home_dyn_$tag.png")
        }
    }

    @Test fun glassLightSubPageTitlesAreWhite() {
        val a = setup(false, true)
        val act = a.get()
        listOf(R.id.appTitle, R.id.advTitle, R.id.backAppearance, R.id.backAdvanced).forEach { assertEquals(android.graphics.Color.WHITE, act.findViewById<android.widget.TextView>(it).currentTextColor) }
        val flat = setup(false, false).get()
        assertEquals(0xFF1A1A1A.toInt(), flat.findViewById<android.widget.TextView>(R.id.appTitle).currentTextColor)
    }

    @Test fun dynamicToggleIsOptIn() {
        val a = setup(false, false)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean(MainActivity.K_DYN, false))
        val sw = a.get().findViewById<android.widget.Switch>(R.id.swDyn)
        assertFalse(sw.isChecked)
        sw.isChecked = true
        assertTrue(prefs.getBoolean(MainActivity.K_DYN, false))
        sw.isChecked = false
        assertFalse(prefs.getBoolean(MainActivity.K_DYN, false))
    }

    @Test fun iconChoiceSwitchesAliases() {
        val a = setup(false, false)
        val act = a.get()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val pm = ctx.packageManager
        fun enabled(i: Int) = pm.getComponentEnabledSetting(android.content.ComponentName(ctx.packageName, "com.recmute.app." + MainActivity.ICON_ALIASES[i])).let {
            it == PackageManager.COMPONENT_ENABLED_STATE_ENABLED || (it == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && i == 0)
        }
        assertEquals(0, act.currentIcon())
        assertTrue(enabled(0))
        for (i in 1 until MainActivity.ICON_ALIASES.size) {
            act.chooseIcon(i)
            assertEquals(i, act.currentIcon())
            MainActivity.ICON_ALIASES.indices.forEach { assertEquals("alias $it with choice $i", it == i, enabled(it)) }
        }
        act.chooseIcon(0)
        assertEquals(0, act.currentIcon())
        MainActivity.ICON_ALIASES.indices.forEach { assertEquals(it == 0, enabled(it)) }
        // tapping the tile does the same
        val row = act.findViewById<android.view.ViewGroup>(R.id.iconRow)
        assertEquals(6, row.childCount)
        row.getChildAt(2).performClick()
        assertEquals(2, act.currentIcon())
        a.get().findViewById<View>(R.id.rowAppearance).performClick(); full(a, "icon_selected_2.png")
    }
}
