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
class WordmarkTest {
    private fun save(b: Bitmap, name: String) {
        val d = File("/tmp/shots3"); d.mkdirs()
        File(d, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun lum(c: Int) = (0.299 * android.graphics.Color.red(c) + 0.587 * android.graphics.Color.green(c) + 0.114 * android.graphics.Color.blue(c)) / 255.0

    private fun shot(dark: Boolean, glass: Boolean, dyn: Boolean, bg: Int, onboard: Boolean, name: String) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear()
            .putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 1).commit()
        val e = ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear()
            .putBoolean(MainActivity.K_DARK, dark).putBoolean(MainActivity.K_GLASS, glass).putBoolean(MainActivity.K_DYN, dyn).putInt(MainActivity.K_BG, bg)
        if (onboard) e.putString(Lang.K_LANG, "ar").putInt(MainActivity.K_OBSTEP, 1) else e.putBoolean(MainActivity.K_ONB, true)
        e.commit()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = a.get()
        val v = act.findViewById<View>(R.id.root)
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        save(bmp, name)
        val w = act.findViewById<android.widget.TextView>(if (onboard) R.id.obWordmark else R.id.wordmark)
        val c = w.currentTextColor
        if (dark) assertTrue(name + " light word in dark mode, lum=" + lum(c), lum(c) > 0.7) else assertTrue(name + " dark word in light mode, lum=" + lum(c), lum(c) < 0.3)
    }

    @Test fun wordmarkFollowsMode() {
        for (dark in listOf(false, true)) for (glass in listOf(false, true)) {
            val m = (if (dark) "dark" else "light") + "_" + (if (glass) "glass" else "flat")
            shot(dark, glass, false, 0, false, "home_" + m + ".png")
            shot(dark, glass, true, 0, false, "homedyn_" + m + ".png")
            shot(dark, glass, false, 0, true, "onb_" + m + ".png")
        }
    }
}
