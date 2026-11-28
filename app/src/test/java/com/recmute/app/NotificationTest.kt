package com.recmute.app

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTest {
    private fun build(lang: String): Notification {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().putString(Lang.K_LANG, lang).commit()
        val svc = Robolectric.buildService(MuteService::class.java).get()
        val m = MuteService::class.java.getDeclaredMethod("buildNotification"); m.isAccessible = true
        return m.invoke(svc) as Notification
    }

    @Test fun sukatTitleInAppLanguage_noModeLine_oneHideAction_opensChannelSettingsOnly() {
        val n = build("ja")
        assertEquals("Sukat は動作中です", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(n.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(1, n.actions.size)
        // system language in the test is English: the label follows the phone, not the in-app language
        assertEquals("Hide notification", n.actions[0].title.toString())
        val intent = shadowOf(n.actions[0].actionIntent).savedIntent
        assertEquals(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(MuteService.CHANNEL, intent.getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
        assertEquals("com.recmute.app", intent.getStringExtra(android.provider.Settings.EXTRA_APP_PACKAGE))
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }
}
