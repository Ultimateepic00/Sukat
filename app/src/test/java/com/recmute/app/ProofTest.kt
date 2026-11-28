package com.recmute.app

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Simulated renders at two widths (411 dp and 385 dp, both 1080 px wide) with approximate system-bar insets. NOT phone screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProofTest {
    private fun home(dark: Boolean, glass: Boolean, name: String, picker: Boolean = false, running: Boolean = false, font: Float = 1f) {
        MuteService.aliveInThisProcess = running
        try { home2(dark, glass, name, picker, font) } finally { MuteService.aliveInThisProcess = false }
    }

    private fun home2(dark: Boolean, glass: Boolean, name: String, picker: Boolean, font: Float) {
        ApplicationProvider.getApplicationContext<Context>().resources.configuration.fontScale = font
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear()
            .putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 1).commit()
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear()
            .putBoolean(MainActivity.K_ONB, true).putBoolean(MainActivity.K_DARK, dark).putBoolean(MainActivity.K_GLASS, glass).putInt(MainActivity.K_BG, 0).commit()
        shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).setIgnoringBatteryOptimizations(ctx.packageName, true)
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        shadowOf(ops).setMode(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName, android.app.AppOpsManager.MODE_ALLOWED)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = a.get()
        val d = ctx.resources.displayMetrics.density
        act.testInsets((38 * d).toInt(), (24 * d).toInt())
        val v = act.findViewById<android.view.View>(R.id.root)
        v.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        act.testInsets((38 * d).toInt(), (24 * d).toInt())
        v.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        File("/tmp/shots/p").mkdirs()
        File("/tmp/shots/p/$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (picker) {
            act.findViewById<android.view.View>(R.id.rowLanguage).performClick()
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val dv = dlg.window!!.decorView
            dv.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080 - (32 * d).toInt(), android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.AT_MOST))
            dv.layout(0, 0, dv.measuredWidth, dv.measuredHeight)
            val b2 = Bitmap.createBitmap(dv.measuredWidth, dv.measuredHeight, Bitmap.Config.ARGB_8888)
            dv.draw(android.graphics.Canvas(b2))
            val comp = bmp.copy(Bitmap.Config.ARGB_8888, true)
            val cv = android.graphics.Canvas(comp)
            cv.drawColor(android.graphics.Color.argb((0.55f * 255).toInt(), 0, 0, 0))
            cv.drawBitmap(b2, ((1080 - b2.width) / 2).toFloat(), ((2340 - b2.height) / 2).toFloat(), null)
            File("/tmp/shots/p/${name}_picker.png").outputStream().use { comp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun glassLight411() = home(false, true, "glassL_411", true)
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun glassDark411() = home(true, true, "glassD_411", true)
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun normalLight411() = home(false, false, "normL_411")
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun normalDark411() = home(true, false, "normD_411")
    @Config(sdk = [34], qualifiers = "w385dp-h835dp-449dpi") @Test fun glassLight385() = home(false, true, "glassL_385")
    @Config(sdk = [34], qualifiers = "w385dp-h835dp-449dpi") @Test fun glassDark385() = home(true, true, "glassD_385")
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun runDark411() = home(true, true, "runGD_411", true, true)
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun runLight411() = home(false, false, "runNL_411", true, true)
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun runNormDark411() = home(true, false, "runND_411", false, true)
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun runGlassLight411() = home(false, true, "runGL_411", false, true)
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi") @Test fun font13() = home(false, true, "glassL_font13", false, true, 1.3f)
    @Config(sdk = [34], qualifiers = "w385dp-h835dp-449dpi") @Test fun normalLight385() = home(false, false, "normL_385")
}
