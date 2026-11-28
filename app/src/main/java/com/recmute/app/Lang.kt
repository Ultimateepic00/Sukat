package com.recmute.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * In-app language choice. Every listed language has its full string set in res/values-<code>/ (Arabic is the default set). Each is shown in its own script.
 * To add a language: add res/values-<code>/strings.xml with every string, then one line in [ALL].
 */
object Lang {
    class Entry(val code: String, val nativeName: String, val rtl: Boolean)

    /** Order shown to the user: Arabic, English, then others. */
    val ALL = listOf(
        Entry("ar", "العربية", true),
        Entry("en", "English", false),
        Entry("es", "Español", false),
        Entry("it", "Italiano", false),
        Entry("pt", "Português", false),
        Entry("de", "Deutsch", false),
        Entry("fa", "فارسی", true),
        Entry("zh", "中文", false),
        Entry("ja", "日本語", false)
    )

    const val K_LANG = "lang"

    fun saved(ctx: Context): String? =
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).getString(K_LANG, null)
            ?.takeIf { c -> ALL.any { it.code == c } }

    fun current(ctx: Context): String = saved(ctx) ?: "ar"

    fun save(ctx: Context, code: String) {
        ctx.getSharedPreferences(MainActivity.UI_PREFS, Context.MODE_PRIVATE).edit().putString(K_LANG, code).apply()
    }

    /** Configuration with the chosen language and its text direction, for the activity only. */
    fun config(base: Context): Configuration {
        val loc = Locale(current(base))
        Locale.setDefault(loc)
        val cfg = Configuration()
        cfg.setLocale(loc)
        cfg.setLayoutDirection(loc)
        return cfg
    }
}
