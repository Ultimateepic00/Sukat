package com.recmute.app

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real (native) bitmap decoding, so a non-image file really fails to decode. Simulated, not a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PickerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    @Test fun pickedPhoto_isDownscaledIntoPrivateStorage_andBadFileChangesNothing() {
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).commit()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        val big = android.graphics.Bitmap.createBitmap(4000, 2000, android.graphics.Bitmap.Config.ARGB_8888).also { it.eraseColor(android.graphics.Color.rgb(40, 90, 160)) }
        val f = java.io.File(ctx.cacheDir, "fake_pick.jpg")
        f.outputStream().use { big.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        a.get().onActivityResult(42, android.app.Activity.RESULT_OK, android.content.Intent().setData(android.net.Uri.fromFile(f)))
        val saved = java.io.File(ctx.filesDir, MainActivity.USER_BG)
        assertTrue(saved.exists())
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(saved.path, o)
        assertTrue("w=" + o.outWidth + " h=" + o.outHeight, maxOf(o.outWidth, o.outHeight) <= 2000 && maxOf(o.outWidth, o.outHeight) >= 1000)
        val ui = ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE)
        assertEquals(3, ui.getInt(MainActivity.K_BG, -1))
        assertTrue(ui.getBoolean(MainActivity.K_GLASS, false))
        // not an image: nothing changes
        ui.edit().putInt(MainActivity.K_BG, 1).commit()
        val bad = java.io.File(ctx.cacheDir, "bad.jpg").also { it.writeText("not an image") }
        a.get().onActivityResult(42, android.app.Activity.RESULT_OK, android.content.Intent().setData(android.net.Uri.fromFile(bad)))
        assertEquals(1, ui.getInt(MainActivity.K_BG, -1))
    }

    @Test fun savedChoice_ownPhotoIsIndex3_catAndNileDoNotShowOwnPhoto() {
        shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
        ctx.getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE).edit().clear().putInt(MuteService.KEY_PILOT_INIT, MuteService.PILOT_INIT_VERSION).commit()
        val ui = ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE)
        java.io.File(ctx.filesDir, MainActivity.USER_BG).outputStream().use {
            android.graphics.Bitmap.createBitmap(10, 10, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        fun shownWidth(idx: Int): Int {
            ui.edit().clear().putBoolean(MainActivity.K_ONB, true).putBoolean(MainActivity.K_GLASS, true).putInt(MainActivity.K_BG, idx).commit()
            val a = Robolectric.buildActivity(MainActivity::class.java).setup()
            return a.get().findViewById<android.widget.ImageView>(R.id.bgImage).drawable.intrinsicWidth
        }
        assertEquals(10, shownWidth(3))
        assertEquals(900, shownWidth(4))
        assertEquals(900, shownWidth(5))
    }
}
