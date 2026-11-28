package com.recmute.app

import android.app.NotificationManager
import android.content.Context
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

/** Nine languages: picker list, text direction, persistence, full string sets, and a simulated render per language (not a phone). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class LanguagesTest {
    private val codes = listOf("ar", "en", "es", "it", "pt", "de", "fa", "zh", "ja")
    private val res = File("src/main/res")

    private fun strings(dir: String): Map<String, String> {
        val x = File(res, "$dir/strings.xml").readText()
        return Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(x).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun pickerListsNineLanguagesInOwnScript() {
        assertEquals(codes, Lang.ALL.map { it.code })
        assertEquals(listOf("العربية", "English", "Español", "Italiano", "Português", "Deutsch", "فارسی", "中文", "日本語"), Lang.ALL.map { it.nativeName })
        assertEquals(listOf("ar", "fa"), Lang.ALL.filter { it.rtl }.map { it.code })
    }

    @Test fun everyLanguageHasEveryStringWithSamePlaceholders() {
        val base = strings("values")
        val ph = Regex("""%\d\$[sd]""")
        for (c in codes.filter { it != "ar" }) {
            val t = strings("values-$c")
            assertEquals("keys of $c", base.keys, t.keys)
            for ((k, v) in base) {
                assertEquals("placeholders $c/$k", ph.findAll(v).map { it.value }.sorted().toList(), ph.findAll(t.getValue(k)).map { it.value }.sorted().toList())
                assertTrue("blank $c/$k", t.getValue(k).isNotBlank())
            }
        }
    }

    @Test fun eachLanguageSavesLoadsAndSetsDirectionAndRenders() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        val dir = File("/tmp/shots/lang"); dir.mkdirs()
        for (c in codes) {
            ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).putInt(MuteService.KEY_MODE, 1).commit()
            ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear().putBoolean(MainActivity.K_ONB, true).commit()
            Lang.save(ctx, c)
            assertEquals(c, Lang.saved(ctx))
            val a = Robolectric.buildActivity(MainActivity::class.java).setup()
            val act = a.get()
            val rtl = c == "ar" || c == "fa"
            assertEquals("direction $c", if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, act.resources.configuration.layoutDirection)
            assertEquals(c, act.resources.configuration.locales[0].language)
            val expected = strings(if (c == "ar") "values" else "values-$c").getValue("start")
            assertEquals(expected, act.findViewById<android.widget.Button>(R.id.btnStart).text.toString())
            val v = act.findViewById<View>(R.id.root)
            v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, 1080, 2340)
            val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
            File(dir, "home_$c.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun render(a: org.robolectric.android.controller.ActivityController<MainActivity>, name: String) {
        val v = a.get().findViewById<View>(R.id.root)
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 2340)
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        File("/tmp/shots/lang").apply { mkdirs() }.let { File(it, name).outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }
    }

    /** Longest-string screens per language: first-run permissions, Advanced, Appearance (simulated render). */
    @Test fun longStringScreensRender() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        for (c in codes) {
            ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().clear().putString(Lang.K_LANG, c).putInt(MainActivity.K_OBSTEP, 3).commit()
            var a = Robolectric.buildActivity(MainActivity::class.java).setup()
            render(a, "ob3_$c.png")
            ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(MainActivity.K_ONB, true).commit()
            a = Robolectric.buildActivity(MainActivity::class.java).setup()
            a.get().findViewById<View>(R.id.rowAdvanced).performClick(); render(a, "adv_$c.png")
            a.get().onBackPressed()
            a.get().findViewById<View>(R.id.rowAppearance).performClick(); render(a, "app_$c.png")
        }
    }
}
