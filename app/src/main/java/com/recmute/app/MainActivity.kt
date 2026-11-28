package com.recmute.app

import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.MediaStore
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Look and feel only. All mute/restore behavior lives in MuteService / MuteController, unchanged. */
class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var ui: android.content.SharedPreferences
    private lateinit var kufiRegular: Typeface
    private lateinit var sansArabicRegular: Typeface
    private lateinit var kufiBold: Typeface
    private lateinit var kufiBlack: Typeface
    private var page = PAGE_HOME
    private var pal = Palette.LIGHT

    class Palette(
        val bg: Int, val card: Int, val ink: Int, val grey: Int, val primary: Int, val onPrimary: Int,
        val green: Int, val warn: Int, val outline: Int, val divider: Int, val dark: Boolean, val dyn: Boolean = false
    ) {
        companion object {
            val LIGHT = Palette(0xFFF7F3EA.toInt(), 0xFFFFFFFC.toInt(), 0xFF1A1A1A.toInt(), 0xFF5E574D.toInt(), 0xFF1E3A5F.toInt(),
                0xFFF7F3EA.toInt(), 0xFF11883F.toInt(), 0xFF8F4A0F.toInt(), 0xFFA8A194.toInt(), 0xFFE8E2D6.toInt(), false)
            /** Text colors for glass: stronger than flat themes because the image behind is busy. */
            fun glass(b: Palette) = if (b.dark)
                Palette(b.bg, b.card, b.ink, 0xFFD2D8E2.toInt(), b.primary, b.onPrimary, 0xFF39FF88.toInt(), 0xFFF0B070.toInt(), b.outline, b.divider, true, b.dyn)
            else
                Palette(b.bg, b.card, b.ink, 0xFF3E382F.toInt(), b.primary, b.onPrimary, 0xFF1E6A38.toInt(), 0xFF7A3E08.toInt(), b.outline, b.divider, false, b.dyn)
            val DARK = Palette(0xFF101622.toInt(), 0xFF1C2434.toInt(), 0xFFF0EEE8.toInt(), 0xFFAEB6C2.toInt(), 0xFF4A70A8.toInt(),
                0xFFF0EEE8.toInt(), 0xFF39FF88.toInt(), 0xFFE0A060.toInt(), 0xFF505868.toInt(), 0xFF2A3446.toInt(), true)
        }
    }

    /** Opt-in: colours from the phone's own system palette (Android 12 and later). Same roles as the fixed palettes. */
    private fun dynamicPalette(dark: Boolean): Palette {
        fun c(id: Int) = resources.getColor(id, theme)
        return if (!dark) Palette(c(android.R.color.system_neutral1_10), c(android.R.color.system_neutral1_0), c(android.R.color.system_neutral1_900),
            c(android.R.color.system_neutral2_700), c(android.R.color.system_accent1_600), c(android.R.color.system_accent1_0),
            Palette.LIGHT.green, Palette.LIGHT.warn, c(android.R.color.system_neutral2_500), c(android.R.color.system_neutral2_100), false, true)
        else Palette(c(android.R.color.system_neutral1_900), c(android.R.color.system_neutral1_800), c(android.R.color.system_neutral1_100),
            c(android.R.color.system_neutral2_300), c(android.R.color.system_accent1_200), c(android.R.color.system_accent1_800),
            Palette.DARK.green, Palette.DARK.warn, c(android.R.color.system_neutral2_600), c(android.R.color.system_neutral1_700), true, true)
    }

    private fun dynamicAvailable() = Build.VERSION.SDK_INT >= 31

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(Lang.config(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // First frame: use the saved light/dark background so there is no white flash before the UI is drawn.
        getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).let { p ->
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (p.getBoolean(K_DARK, false)) Palette.DARK.bg else Palette.LIGHT.bg))
        }
        setContentView(R.layout.activity_main)
        setupEdgeToEdge()
        findViewById<ScrollView>(R.id.pageHome).isVerticalScrollBarEnabled = false
        ui = getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        kufiRegular = resources.getFont(R.font.noto_kufi_regular)
        sansArabicRegular = resources.getFont(R.font.noto_sans_arabic_regular)
        kufiBold = resources.getFont(R.font.noto_kufi_bold)
        kufiBlack = resources.getFont(R.font.noto_kufi_black)
        statusView = findViewById(R.id.statusView)
        logView = findViewById(R.id.logView)

        val prefs = getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)

        // Self-heal when no live listener in this process owns the mute state.
        // Uses an in-process liveness flag, not the persisted KEY_RUNNING flag,
        // which stays true after a kill or force-stop.
        MuteService.selfHealIfNeeded(this)

        findViewById<Button>(R.id.btnDnd).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        findViewById<Button>(R.id.btnUsage).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            } catch (t: Throwable) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        // One primary button: stop when the listener is live in this process, otherwise start.
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            val nm0 = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!MuteService.aliveInThisProcess && MuteService.readMode(prefs) == 1 && !nm0.isNotificationPolicyAccessGranted) {
                // Never show "running" when the one required permission is missing: send him to grant it.
                Toast.makeText(this, R.string.need_dnd, Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                return@setOnClickListener
            }
            if (MuteService.aliveInThisProcess) {
                startService(Intent(this, MuteService::class.java).setAction(MuteService.ACTION_STOP))
            } else {
                startForegroundService(Intent(this, MuteService::class.java))
            }
        }
        findViewById<Button>(R.id.btnRestore).setOnClickListener {
            val reviewNote = MuteService.controllerFor(this).reviewNote()
            if (reviewNote != null) {
                // Safety copy: this tap must never silently clear a recovery review.
                themedDialog(getString(R.string.rv_title), getString(R.string.rv_body, reviewNote.removePrefix(MuteController.PERSIST_PREFIX)),
                    null, getString(R.string.rv_ok), { MuteService.controllerFor(this).acknowledgeReview(); refreshStatus() }, getString(R.string.rv_cancel))
                return@setOnClickListener
            }
            if (MuteService.aliveInThisProcess) {
                // Route through the service so its in-memory state stays consistent.
                startService(Intent(this, MuteService::class.java).setAction(MuteService.ACTION_RESTORE))
            } else {
                MuteService.restoreFromPrefs(this)
            }
            refreshStatus()
        }

        // Advanced: mode (pilot: 0 diagnostic, 1 notifications only; total is unreachable) (the app filter was removed).
        findViewById<RadioButton>(R.id.radioDiag).setOnClickListener { setMode(prefs, 0) }
        findViewById<RadioButton>(R.id.radioNotif).setOnClickListener { setMode(prefs, 1) }
        findViewById<View>(R.id.rowLimits).setOnClickListener {
            themedDialog(getString(R.string.limits_title), getString(R.string.limits_body), null, getString(R.string.close))
        }
        findViewById<View>(R.id.rowLicenses).setOnClickListener {
            val text = try { assets.open("licenses.txt").bufferedReader().use { it.readText() } } catch (_: Throwable) { "" }
            val tv = TextView(this).apply { this.text = text; textSize = 11f; setTextColor(pal.ink); setLineSpacing(0f, 1.2f); setPadding(0, dp(4f).toInt(), 0, dp(4f).toInt()); layoutDirection = View.LAYOUT_DIRECTION_LTR; textDirection = View.TEXT_DIRECTION_LTR }
            themedDialog(getString(R.string.licenses_row), null, ScrollView(this).apply { addView(tv) }, getString(R.string.close))
        }

        // Navigation
        findViewById<View>(R.id.rowAppearance).setOnClickListener { showPage(PAGE_APPEARANCE) }
        findViewById<View>(R.id.rowAdvanced).setOnClickListener { showPage(PAGE_ADVANCED) }
        findViewById<View>(R.id.rowLanguage).setOnClickListener { showLanguagePicker(first = false) }
        findViewById<View>(R.id.backAdvanced).setOnClickListener { showPage(PAGE_HOME) }
        findViewById<View>(R.id.backAppearance).setOnClickListener { showPage(PAGE_HOME) }

        // Appearance
        findViewById<Button>(R.id.btnLight).setOnClickListener { ui.edit().putBoolean(K_DARK, false).apply(); applyAppearance() }
        findViewById<Button>(R.id.btnDark).setOnClickListener { ui.edit().putBoolean(K_DARK, true).apply(); applyAppearance() }
        findViewById<Switch>(R.id.swGlass).setOnCheckedChangeListener { b, on ->
            if (!applying) { ui.edit().putBoolean(K_GLASS, on).apply(); applyAppearance() }
        }
        findViewById<Switch>(R.id.swDyn).setOnCheckedChangeListener { _, on ->
            if (!applying) { ui.edit().putBoolean(K_DYN, on).apply(); applyAppearance() }
        }
        findViewById<View>(R.id.dynBox).visibility = if (dynamicAvailable()) View.VISIBLE else View.GONE
        val thumbs = listOf(R.id.bgThumb0, R.id.bgThumb1, R.id.bgThumb2, R.id.bgThumb4, R.id.bgThumb5)
        thumbs.forEachIndexed { n, id -> val i = if (n == 3) 4 else if (n == 4) 5 else n; findViewById<View>(id).setOnClickListener { ui.edit().putInt(K_BG, i).apply(); applyAppearance() } }
        findViewById<View>(R.id.bgThumb3).setOnClickListener {
            if (File(filesDir, USER_BG).exists() && ui.getInt(K_BG, 0) != 3) {
                ui.edit().putInt(K_BG, 3).apply(); applyAppearance()
            } else pickImage()
        }
        findViewById<View>(R.id.bgThumb3).setOnLongClickListener { pickImage(); true }
        findViewById<View>(R.id.btnPickPhoto).setOnClickListener { pickImage() }
        findViewById<View>(R.id.btnRemovePhoto).setOnClickListener { removeOwnPhoto() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val clip = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(20f)) }
        }
        findViewById<ImageView>(R.id.painting).apply {
            outlineProvider = clip; clipToOutline = true
            // Also round the pixels themselves so the corners never depend on outline clipping.
            addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                val w = r - l; val h = b - t
                if (w > 0 && h > 0 && getTag(R.id.press_tag + 0) == null) {
                    val src = BitmapFactory.decodeResource(resources, R.drawable.painting)
                    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(out)
                    val sc = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
                    c.clipPath(android.graphics.Path().apply { addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), dp(20f), dp(20f), android.graphics.Path.Direction.CW) })
                    c.translate((w - src.width * sc) / 2f, -(src.height * sc - h) * 0.30f); c.scale(sc, sc)
                    c.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                    src.recycle()
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageBitmap(out)
                    setTag(R.id.press_tag + 0, true)
                }
            }
        }
        listOf(R.id.bgThumb0, R.id.bgThumb1, R.id.bgThumb2, R.id.bgThumb3, R.id.bgThumb4, R.id.bgThumb5).forEach {
            findViewById<View>(it).apply { outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(12f)) } }; clipToOutline = true }
        }
        listOf(R.id.bgThumb0, R.id.bgThumb1, R.id.bgThumb2, R.id.bgThumb4, R.id.bgThumb5).forEachIndexed { i, id -> findViewById<View>(id).contentDescription = getString(R.string.bg_desc, i + 1) }
        applyAppearance()
        if (!ui.getBoolean(K_ONB, false)) {
            obStep = if (Lang.saved(this) == null) 0 else maxOf(1, ui.getInt(K_OBSTEP, 1))
            setupOnboarding()
            showPage(PAGE_ONBOARD)
        }
    }

    /** Each language is listed in its own script. The first-open picker cannot be dismissed without a choice. */
    private fun showLanguagePicker(first: Boolean) {
        val cur = if (first) -1 else Lang.ALL.indexOfFirst { it.code == Lang.current(this) }
        var dlg: android.app.Dialog? = null
        val list = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        Lang.ALL.forEachIndexed { idx, e ->
            val sel = idx == cur
            list.addView(Button(this).apply {
                text = e.nativeName; textSize = 18f; typeface = kufiBold; isAllCaps = false; stateListAnimator = null
                minHeight = 0; minimumHeight = 0
                setPadding(dp(16f).toInt(), dp(12f).toInt(), dp(16f).toInt(), dp(12f).toInt())
                background = rounded(if (sel) pal.primary else Color.TRANSPARENT, dp(14f), if (sel) pal.primary else pal.outline)
                setTextColor(if (sel) pal.onPrimary else pal.ink)
                // Each name is shown in its own script and direction, whatever the current UI language.
                layoutDirection = if (e.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                isSelected = sel
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = RadioButton::class.java.name; info.isCheckable = true; info.isChecked = sel
                    }
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52f).toInt())
                    .apply { topMargin = if (idx == 0) 0 else dp(8f).toInt() }
                setOnClickListener {
                    val code = e.code
                    val changed = code != Lang.current(this@MainActivity) || Lang.saved(this@MainActivity) == null
                    Lang.save(this@MainActivity, code)
                    dlg?.dismiss()
                    if (changed) recreate()
                }
            })
        }
        val all = Lang.ALL.size * dp(52f) + (Lang.ALL.size - 1) * dp(8f)
        val h = minOf(all, resources.displayMetrics.heightPixels * 0.62f).toInt()
        dlg = themedDialog(getString(R.string.lang_title), null, ScrollView(this).apply { addView(list) },
            if (first) "" else getString(R.string.close), null, null, contentHeight = h, buttons = !first)
        if (first) dlg.setCancelable(false)
    }

    // ---- First-run flow: language, then look, then permissions --------------------------

    private var obStep = 0

    private fun setupOnboarding() {
        val langBox = findViewById<ViewGroup>(R.id.obLang)
        langBox.removeAllViews()
        Lang.ALL.forEach { e ->
            langBox.addView(Button(this).apply {
                text = e.nativeName; textSize = 20f; tag = "btnO fb"
                setPadding(0, dp(16f).toInt(), 0, dp(16f).toInt())
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8f).toInt() }
                // The name is always shown in its own script and direction, whatever the current UI language.
                layoutDirection = if (e.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                setOnClickListener {
                    val changed = e.code != Lang.current(this@MainActivity) || Lang.saved(this@MainActivity) == null
                    Lang.save(this@MainActivity, e.code)
                    ui.edit().putInt(K_OBSTEP, 1).apply()
                    if (changed) recreate() else { obStep = 1; renderOnboarding() }
                }
            })
        }
        findViewById<Button>(R.id.obLight).setOnClickListener { ui.edit().putBoolean(K_DARK, false).apply(); applyAppearance(); renderOnboarding() }
        findViewById<Button>(R.id.obDark).setOnClickListener { ui.edit().putBoolean(K_DARK, true).apply(); applyAppearance(); renderOnboarding() }
        findViewById<Button>(R.id.obGlass).setOnClickListener {
            ui.edit().putBoolean(K_GLASS, !ui.getBoolean(K_GLASS, false)).apply(); applyAppearance(); renderOnboarding()
        }
        findViewById<Button>(R.id.obNext).setOnClickListener {
            if (obStep < 3) { obStep++; ui.edit().putInt(K_OBSTEP, obStep).apply(); renderOnboarding() }
            else { ui.edit().putBoolean(K_ONB, true).apply(); showPage(PAGE_HOME) }
        }
        renderOnboarding()
    }

    private fun renderOnboarding() {
        findViewById<TextView>(R.id.obStep).text = getString(R.string.onb_step, obStep + 1, 4)
        findViewById<TextView>(R.id.obTitle).setText(when (obStep) { 0 -> R.string.onb_lang_title; 1 -> R.string.onb_theme_title; 2 -> R.string.intro_title; else -> R.string.onb_perm_title })
        val sub = findViewById<TextView>(R.id.obSub)
        sub.visibility = if (obStep == 3) View.VISIBLE else View.GONE
        sub.setText(R.string.onb_perm_sub)
        findViewById<View>(R.id.obLang).visibility = if (obStep == 0) View.VISIBLE else View.GONE
        findViewById<View>(R.id.obTheme).visibility = if (obStep == 1) View.VISIBLE else View.GONE
        findViewById<View>(R.id.obPerm).visibility = if (obStep == 3) View.VISIBLE else View.GONE
        findViewById<View>(R.id.obIntro).visibility = if (obStep == 2) View.VISIBLE else View.GONE
        findViewById<View>(R.id.obGlassBox).visibility = if (obStep == 1) View.VISIBLE else View.GONE
        if (obStep == 1) renderGlassChoices()
        if (obStep == 2) renderIntro()
        val next = findViewById<Button>(R.id.obNext)
        next.visibility = if (obStep == 0) View.GONE else View.VISIBLE
        next.setText(if (obStep == 3) R.string.onb_done else R.string.onb_next)
        if (obStep == 3) renderPermRows()
        val dark = ui.getBoolean(K_DARK, false)
        styleSegment(findViewById(R.id.obLight), !dark)
        styleSegment(findViewById(R.id.obDark), dark)
        styleTree(findViewById(R.id.pageOnboard))
        styleSegment(findViewById(R.id.obLight), !dark)
        styleSegment(findViewById(R.id.obDark), dark)
    }

    private val GOLD = 0xFFC9A227.toInt()

    /** Short purpose page. Every line is backed by the manifest (no INTERNET, no RECORD_AUDIO) or the limits text. */
    private fun renderIntro() {
        val box = findViewById<ViewGroup>(R.id.obIntro)
        box.removeAllViews()
        listOf(R.string.intro_0, R.string.intro_1, R.string.intro_2, R.string.intro_3, R.string.intro_4).forEach { r ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; tag = "card"
                setPadding(dp(14f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(12f).toInt())
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8f).toInt() }
            }
            row.addView(TextView(this).apply { text = "✓"; textSize = 20f; tag = "gold fb"; setTextColor(GOLD)
                setPaddingRelative(0, 0, dp(12f).toInt(), 0); includeFontPadding = true })
            row.addView(TextView(this).apply { setText(r); textSize = 15f; tag = "ink fr"; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                includeFontPadding = true; setPadding(0, 0, 0, dp(4f).toInt())
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            box.addView(row)
        }
    }

    /** Glass choice inside the theme step: the bundled pictures plus the user's own photo. */
    private fun renderGlassChoices() {
        val glass = ui.getBoolean(K_GLASS, false)
        styleSegment(findViewById(R.id.obGlass), glass)
        findViewById<View>(R.id.obBgHint).visibility = if (glass) View.VISIBLE else View.GONE
        val box = findViewById<ViewGroup>(R.id.obBgs)
        box.visibility = if (glass) View.VISIBLE else View.GONE
        box.removeAllViews()
        if (!glass) return
        val sel = ui.getInt(K_BG, 0)
        val userFile = File(filesDir, USER_BG)
        val res = listOf(R.drawable.painting, R.drawable.bg_sea_moon, R.drawable.bg_window_night, 0, R.drawable.bg_cat, R.drawable.bg_nile)
        val gap = dp(4f).toInt()
        (box as android.widget.LinearLayout).orientation = android.widget.LinearLayout.VERTICAL
        var rowView: android.widget.LinearLayout? = null
        fun cell(i: Int, bind: (ImageView) -> Unit, onTap: () -> Unit) {
            if (rowView == null || rowView!!.childCount == 3) {
                rowView = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(84f).toInt()) }
                box.addView(rowView)
            }
            rowView!!.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; bind(this)
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(gap, gap, gap, gap) }
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(12f)) } }
                clipToOutline = true
                foreground = if (i == sel) GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(dp(3f).toInt(), GOLD); cornerRadius = dp(12f) } else null
                isClickable = true
                setOnClickListener { onTap() }
            })
        }
        res.forEachIndexed { i, r -> if (i != 3) cell(i, { it.setImageResource(r) }) { ui.edit().putInt(K_BG, i).apply(); applyAppearance(); renderOnboarding() } }
        cell(3, { v ->
            if (userFile.exists()) v.setImageBitmap(decodeThumb(userFile)) else v.setImageBitmap(plusTile())
        }) { if (userFile.exists() && ui.getInt(K_BG, 0) != 3) { ui.edit().putInt(K_BG, 3).apply(); applyAppearance(); renderOnboarding() } else pickImage() }
        val btnRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL
            layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48f).toInt()).apply { topMargin = dp(6f).toInt() } }
        btnRow.addView(Button(this).apply {
            setText(if (userFile.exists()) R.string.ap_replace else R.string.ap_pick); tag = "btnO fb"; textSize = 14f
            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(gap, 0, gap, 0) }
            setOnClickListener { pickImage() }
        })
        if (userFile.exists()) btnRow.addView(Button(this).apply {
            setText(R.string.ap_remove); tag = "btnO fb"; textSize = 14f
            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(gap, 0, gap, 0) }
            setOnClickListener { removeOwnPhoto() }
        })
        box.addView(btnRow)
    }

    /** A neutral tile with a plus sign, for "pick your own photo". */
    private fun plusTile(): Bitmap {
        val n = dp(72f).toInt()
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        c.drawColor(pal.divider)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = pal.ink; strokeWidth = dp(3f); strokeCap = android.graphics.Paint.Cap.ROUND }
        c.drawLine(n * 0.3f, n * 0.5f, n * 0.7f, n * 0.5f, p); c.drawLine(n * 0.5f, n * 0.3f, n * 0.5f, n * 0.7f, p)
        return b
    }

    /** Three compact rows: name, one short reason, and either an Allow button or a done mark. */
    private fun renderPermRows() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val rows = listOf(
            Triple(R.string.onb_dnd, R.string.onb_dnd_why, nm.isNotificationPolicyAccessGranted),
            Triple(R.string.onb_usage, R.string.onb_usage_why, hasUsageAccess()),
            Triple(R.string.onb_battery, R.string.onb_battery_why, pm.isIgnoringBatteryOptimizations(packageName))
        )
        val acts = listOf<() -> Unit>(
            { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
            { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
            {
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))) }
                catch (t: Throwable) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        )
        val box = findViewById<ViewGroup>(R.id.obPerm)
        box.removeAllViews()
        rows.forEachIndexed { i, (title, why, ok) ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                tag = "card"; setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(10f).toInt(), dp(10f).toInt())
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8f).toInt() }
            }
            val col = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply { setText(title); textSize = 15f; tag = "ink fb"; textAlignment = View.TEXT_ALIGNMENT_VIEW_START })
            col.addView(TextView(this).apply { setText(why); textSize = 13f; tag = "grey fr"; textAlignment = View.TEXT_ALIGNMENT_VIEW_START })
            row.addView(col)
            row.addView(Button(this).apply {
                tag = "btnO fb"; textSize = 14f
                minWidth = dp(84f).toInt()
                setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
                if (ok) { setText(R.string.onb_granted); isEnabled = false } else { setText(R.string.onb_allow); setOnClickListener { acts[i]() } }
                layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f).toInt())
            })
            box.addView(row)
        }
    }

    private fun setMode(prefs: android.content.SharedPreferences, mode: Int) {
        prefs.edit().putInt(MuteService.KEY_MODE, MuteController.sanitizeMode(mode)).apply()
        if (MuteService.aliveInThisProcess) {
            // Let the service cancel pending work and disengage if needed.
            startService(Intent(this, MuteService::class.java).setAction(MuteService.ACTION_MODE_CHANGED))
        }
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        MuteService.selfHealIfNeeded(this)
        MuteService.controllerFor(this).refreshReview()
        showLog()
        // Redraw the status after every logged event: the service logs "listener
        // started"/"stopped" only after it has set its liveness flag, so the status
        // line follows the real service lifecycle, not the button tap.
        EventLog.listener = { line -> runOnUiThread { showLog(); refreshStatus() } }
        refreshStatus()
        if (page == PAGE_ONBOARD && obStep == 3) renderPermRows().also { styleTree(findViewById(R.id.pageOnboard)) }
    }

    override fun onPause() {
        EventLog.listener = null
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page == PAGE_ONBOARD) {
            if (obStep > 0) { obStep--; renderOnboarding() }
        } else if (page != PAGE_HOME) showPage(PAGE_HOME) else super.onBackPressed()
    }

    private fun showLog() {
        val all = EventLog.all()
        logView.text = if (all.isEmpty()) getString(R.string.log_empty) else all
    }

    private fun showPage(p: Int) {
        page = p
        findViewById<View>(R.id.pageHome).visibility = if (p == PAGE_HOME) View.VISIBLE else View.GONE
        findViewById<View>(R.id.pageAdvanced).visibility = if (p == PAGE_ADVANCED) View.VISIBLE else View.GONE
        findViewById<View>(R.id.pageAppearance).visibility = if (p == PAGE_APPEARANCE) View.VISIBLE else View.GONE
        findViewById<View>(R.id.pageOnboard).visibility = if (p == PAGE_ONBOARD) View.VISIBLE else View.GONE
        refreshStatus()
    }

    // ---- Appearance -------------------------------------------------------------------

    /** App-styled dialog: theme surface, app font, navy buttons. Replaces the plain system AlertDialog. */
    private fun themedDialog(title: CharSequence, body: CharSequence?, content: View? = null, positive: CharSequence,
                             onPositive: (() -> Unit)? = null, negative: CharSequence? = null,
                             contentHeight: Int = -1, buttons: Boolean = true): android.app.Dialog {
        val d = android.app.Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20f).toInt(), dp(20f).toInt(), dp(20f).toInt(), dp(14f).toInt())
            background = rounded(if (pal.dark) 0xFF182232.toInt() else 0xFFFFFDF9.toInt(), dp(22f), pal.outline)
            layoutDirection = View.LAYOUT_DIRECTION_LOCALE
        }
        col.addView(TextView(this).apply { text = title; textSize = 17f; typeface = kufiBold; setTextColor(pal.ink); textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(10f).toInt()) })
        if (body != null) col.addView(TextView(this).apply { text = body; textSize = 13.5f; typeface = kufiRegular; setTextColor(pal.ink); textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setLineSpacing(0f, 1.3f) })
        if (content != null) col.addView(content, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (contentHeight > 0) contentHeight else (resources.displayMetrics.heightPixels * 0.6f).toInt()))
        val btns = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.END
            setPadding(0, dp(14f).toInt(), 0, 0) }
        fun b(label: CharSequence, primary: Boolean, act: (() -> Unit)?) = Button(this).apply {
            text = label; textSize = 14f; typeface = kufiBold; isAllCaps = false; minHeight = 0; minimumHeight = 0
            setPadding(dp(22f).toInt(), dp(10f).toInt(), dp(22f).toInt(), dp(10f).toInt())
            background = if (primary) rounded(pal.primary, dp(14f)) else rounded(Color.TRANSPARENT, dp(14f), pal.outline)
            setTextColor(if (primary) pal.onPrimary else pal.ink)
            stateListAnimator = null
            setOnClickListener { d.dismiss(); act?.invoke() }
            layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44f).toInt()).apply { marginStart = dp(8f).toInt() }
        }
        if (negative != null) btns.addView(b(negative, false, null))
        btns.addView(b(positive, true, onPositive))
        if (buttons) col.addView(btns)
        d.setContentView(col)
        d.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            val w = (resources.displayMetrics.widthPixels - dp(32f)).toInt()
            setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (Build.VERSION.SDK_INT >= 28) attributes = attributes.apply { layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            setDimAmount(0.55f)
        }
        d.show()
        d.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_LOCALE
        return d
    }

    private fun removeOwnPhoto() {
        File(filesDir, USER_BG).delete()
        if (ui.getInt(K_BG, 0) == 3) ui.edit().putInt(K_BG, 0).apply()
        applyAppearance()
        if (page == PAGE_ONBOARD) renderOnboarding()
    }

    private fun pickImage() {
        try {
            val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES)
            else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_PICK)
        } catch (_: Throwable) {
            Toast.makeText(this, R.string.ap_pick_none, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    public override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val bmp = decodeScaled(uri, 1600) ?: throw IllegalStateException("decode")
            File(filesDir, USER_BG).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            ui.edit().putInt(K_BG, 3).putBoolean(K_GLASS, true).apply()
            applyAppearance()
            if (page == PAGE_ONBOARD) renderOnboarding()
        } catch (_: Throwable) {
            Toast.makeText(this, R.string.ap_pick_fail, Toast.LENGTH_LONG).show()
        }
    }

    /** Decode with sub-sampling so a large photo never loads at full size. */
    private fun decodeScaled(uri: Uri, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    }

    private fun applyAppearance() {
        val dark = ui.getBoolean(K_DARK, false)
        val glass = ui.getBoolean(K_GLASS, false)
        var bgIndex = ui.getInt(K_BG, 0)
        val userFile = File(filesDir, USER_BG)
        if (bgIndex == 3 && !userFile.exists()) bgIndex = 0
        val dynOn = dynamicAvailable() && ui.getBoolean(K_DYN, false)
        pal = (if (dynOn) dynamicPalette(dark) else if (dark) Palette.DARK else Palette.LIGHT).let { if (glass) Palette.glass(it) else it }
        val root = findViewById<View>(R.id.root)
        val bgImage = findViewById<ImageView>(R.id.bgImage)
        val scrim = findViewById<View>(R.id.bgScrim)
        if (glass) {
            when (bgIndex) {
                1 -> bgImage.setImageResource(R.drawable.bg_sea_moon)
                2 -> bgImage.setImageResource(R.drawable.bg_window_night)
                4 -> bgImage.setImageResource(R.drawable.bg_cat)
                5 -> bgImage.setImageResource(R.drawable.bg_nile)
                3 -> bgImage.setImageBitmap(BitmapFactory.decodeFile(userFile.path))
                else -> bgImage.setImageBitmap(paintingForScreen())
            }
            glassBlur = makeBlur(bgImage.drawable)
            bgImage.visibility = View.VISIBLE
            scrim.visibility = View.VISIBLE
            scrim.setBackgroundColor(if (dark) 0x80000000.toInt() else 0x240A101C)
            root.setBackgroundColor(pal.bg)
        } else {
            glassBlur = null
            bgImage.visibility = View.GONE
            scrim.visibility = View.GONE
            root.setBackgroundColor(pal.bg)
        }
        // Solid bars in every theme, and the window itself takes the theme colour, so no light band
        // can show above or below the content in dark or glass mode (the 0.9.4 bug).
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(pal.bg))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) { window.isNavigationBarContrastEnforced = false; window.isStatusBarContrastEnforced = false }
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                if (dark || glass) 0 else (android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS),
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
        // Glass: translucent surfaces over the chosen image. Ink stays readable by using a stronger fill.
        glassMode = glass
        glassViews.clear()
        styleTree(root)
        listOf(R.id.versionView, R.id.copyrightView).forEach { id ->
            findViewById<TextView>(id).apply {
                if (glass) { setTextColor(Color.WHITE); setShadowLayer(dp(4f), 0f, dp(1f), 0xCC000000.toInt()) } else setShadowLayer(0f, 0f, 0f, 0)
            }
        }
        findViewById<View>(R.id.painting).visibility = if (glass) View.GONE else View.VISIBLE
        // Glass mockup keeps the hero's space empty, so the status card starts lower than the plain layout.
        scaleHome(glass)
        listOf(R.id.wordmark, R.id.obWordmark).forEach { id ->
            findViewById<TextView>(id).apply {
                if (glass && dark) { setTextColor(Color.WHITE); setShadowLayer(dp(5f), 0f, dp(1f), 0x99000000.toInt()) }
                else if (glass) { setTextColor(0xFF111111.toInt()); setShadowLayer(dp(10f), 0f, 0f, 0xE6FFFFFF.toInt()) }
                else setShadowLayer(0f, 0f, 0f, 0)
            }
        }
        // Sub-page titles and back arrows sit straight on the picture in glass mode: white with a shadow in light glass too (dark ink was unreadable on the dark painting).
        listOf(R.id.appTitle, R.id.advTitle, R.id.backAppearance, R.id.backAdvanced).forEach { id ->
            findViewById<TextView>(id).apply {
                if (glass && !dark) { setTextColor(Color.WHITE); setShadowLayer(dp(5f), 0f, dp(1f), 0x66000000) } else setShadowLayer(0f, 0f, 0f, 0)
            }
        }
        findViewById<View>(R.id.pageHome).viewTreeObserver.let { if (glassScrollHooked) Unit else { glassScrollHooked = true; it.addOnScrollChangedListener { glassViews.forEach { g -> g.invalidate() } } } }
        // Appearance controls
        val sw = findViewById<Switch>(R.id.swGlass)
        applying = true; if (sw.isChecked != glass) sw.isChecked = glass
        val swd = findViewById<Switch>(R.id.swDyn); if (swd.isChecked != dynOn) swd.isChecked = dynOn
        applying = false
        syncGlassSettings()
        renderIconChoices()
        val btnLight = findViewById<Button>(R.id.btnLight)
        val btnDark = findViewById<Button>(R.id.btnDark)
        styleSegment(btnLight, !dark)
        styleSegment(btnDark, dark)
        listOf(R.id.bgThumb0 to 0, R.id.bgThumb1 to 1, R.id.bgThumb2 to 2, R.id.bgThumb3 to 3, R.id.bgThumb4 to 4, R.id.bgThumb5 to 5).forEach { (id, i) ->
            findViewById<View>(id).foreground = if (i == bgIndex) GradientDrawable().apply {
                setColor(Color.TRANSPARENT); setStroke(dp(3f).toInt(), pal.primary); cornerRadius = dp(12f)
            } else null
        }
        val t3 = findViewById<ImageView>(R.id.bgThumb3Img)
        val l3 = findViewById<TextView>(R.id.bgThumb3Label)
        if (userFile.exists()) {
            t3.setImageBitmap(decodeThumb(userFile)); t3.visibility = View.VISIBLE; l3.visibility = View.GONE
        } else { t3.visibility = View.GONE; l3.visibility = View.VISIBLE }
        findViewById<Button>(R.id.btnPickPhoto).setText(if (userFile.exists()) R.string.ap_replace else R.string.ap_pick)
        findViewById<View>(R.id.btnRemovePhoto).visibility = if (userFile.exists()) View.VISIBLE else View.GONE
        refreshStatus()
    }

    // ---- App icon choice -----------------------------------------------------------------------
    private fun iconComponent(i: Int) = android.content.ComponentName(packageName, "com.recmute.app." + ICON_ALIASES[i])

    /** The enabled alias, read from the package manager so it stays true after a reinstall or a launcher change. */
    internal fun currentIcon(): Int = try {
        (1 until ICON_ALIASES.size).firstOrNull { packageManager.getComponentEnabledSetting(iconComponent(it)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED } ?: 0
    } catch (_: Throwable) { 0 }

    internal fun chooseIcon(i: Int) {
        if (i == currentIcon()) return
        val pm = packageManager
        // Turn the new one on first so the launcher never has zero entries; DONT_KILL_APP keeps this screen open.
        pm.setComponentEnabledSetting(iconComponent(i), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        ICON_ALIASES.indices.filter { it != i }.forEach {
            pm.setComponentEnabledSetting(iconComponent(it), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
        ui.edit().putInt(K_ICON, i).apply()
        renderIconChoices()
    }

    private fun renderIconChoices() {
        val row = findViewById<ViewGroup>(R.id.iconRow)
        row.removeAllViews()
        val sel = currentIcon()
        val mips = listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_painting, R.mipmap.ic_launcher_vangogh, R.mipmap.ic_launcher_islamic, R.mipmap.ic_launcher_preraph, R.mipmap.ic_launcher_pixel)
        val names = listOf(R.string.ic_main, R.string.ic_painting, R.string.ic_vangogh, R.string.ic_islamic, R.string.ic_preraph, R.string.ic_pixel)
        mips.forEachIndexed { i, m ->
            val cell = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true; isFocusable = true
                contentDescription = getString(names[i])
                setOnClickListener { chooseIcon(i) }
                addPressFeedback(this)
            }
            val frame = android.widget.FrameLayout(this).apply {
                val pad = dp(3f).toInt(); setPadding(pad, pad, pad, pad)
                background = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = dp(18f); if (i == sel) setStroke(dp(2.5f).toInt(), pal.primary) }
            }
            frame.addView(ImageView(this).apply { setImageDrawable(resources.getDrawable(m, theme)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(15f)) } }; clipToOutline = true },
                android.widget.FrameLayout.LayoutParams(dp(44f).toInt(), dp(44f).toInt(), android.view.Gravity.CENTER))
            cell.addView(frame)
            cell.addView(TextView(this).apply {
                setText(names[i]); textSize = 10f; typeface = if (i == sel) kufiBold else kufiRegular; setTextColor(pal.ink)
                gravity = android.view.Gravity.CENTER; maxLines = 2; setPadding(0, dp(4f).toInt(), 0, 0)
            })
            row.addView(cell)
        }
    }

    private fun decodeThumb(f: File): Bitmap? = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 4 })


    private var glassBlur: Bitmap? = null
    private val glassViews = ArrayList<View>()

    /** Frosted backdrop: the chosen picture, centre-cropped to the screen, then heavily blurred. */
    private fun makeBlur(d: android.graphics.drawable.Drawable?): Bitmap? {
        if (d == null) return null
        val dm = resources.displayMetrics
        val rv = findViewById<View>(R.id.root)
        val w = if (rv.width > 0) rv.width else dm.widthPixels; val h = if (rv.height > 0) rv.height else dm.heightPixels
        val dw = d.intrinsicWidth.coerceAtLeast(1); val dh = d.intrinsicHeight.coerceAtLeast(1)
        val sc = maxOf(w.toFloat() / dw, h.toFloat() / dh)
        // Real blur: draw at 1/6 size, then three box-blur passes (close to a Gaussian). The old 1/36-size bilinear upscale left visible blocks.
        val small = Bitmap.createBitmap(maxOf(8, w / 6), maxOf(8, h / 6), Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(small)
        c.scale(small.width.toFloat() / w, small.height.toFloat() / h)
        c.translate((w - dw * sc) / 2f, (h - dh * sc) / 2f); c.scale(sc, sc)
        d.setBounds(0, 0, dw, dh); d.draw(c)
        // The dim layer over the picture is part of what the glass sees through, so it is baked in here.
        c.setMatrix(null)
        val scrimColor = if (pal.dark) 0x80000000.toInt() else 0x240A101C
        c.drawColor(scrimColor)
        val rad = (small.width / 28f * gsPreset().blur / 50f).toInt()
        if (rad >= 1) boxBlur(small, rad, 3)
        return small
    }

    private fun boxBlur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width; val h = bmp.height
        var px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
        var out = IntArray(w * h)
        fun pass(src: IntArray, dst: IntArray, horizontal: Boolean) {
            val len = if (horizontal) w else h; val lines = if (horizontal) h else w
            val div = 2 * radius + 1
            for (l in 0 until lines) {
                fun idx(i: Int) = if (horizontal) l * w + i.coerceIn(0, len - 1) else i.coerceIn(0, len - 1) * w + l
                var sa = 0; var sr = 0; var sg = 0; var sb = 0
                for (i in -radius..radius) { val v = src[idx(i)]; sa += v ushr 24; sr += (v shr 16) and 255; sg += (v shr 8) and 255; sb += v and 255 }
                for (i in 0 until len) {
                    val o = if (horizontal) l * w + i else i * w + l
                    dst[o] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                    val add = src[idx(i + radius + 1)]; val rem = src[idx(i - radius)]
                    sa += (add ushr 24) - (rem ushr 24); sr += ((add shr 16) and 255) - ((rem shr 16) and 255)
                    sg += ((add shr 8) and 255) - ((rem shr 8) and 255); sb += (add and 255) - (rem and 255)
                }
            }
        }
        repeat(passes) { pass(px, out, true); pass(out, px, false) }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    private inner class GlassDrawable(val view: View, val baseRadius: Float) : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // The backdrop uses its own paint: sharing one with the tint and stroke left the blur at the stroke's alpha on every redraw after the first.
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(1.3f) }) }
        override fun draw(canvas: android.graphics.Canvas) {
            val b = glassBlur ?: return
            val radius = baseRadius * gsRoundMult(); val tint = glassTint(); val stroke = glassStroke()
            val r = android.graphics.RectF(bounds)
            val rootV = findViewById<View>(R.id.root)
            val a = IntArray(2); val o = IntArray(2)
            view.getLocationInWindow(a); rootV.getLocationInWindow(o)
            val dm = resources.displayMetrics
            val path = android.graphics.Path().apply { addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW) }
            canvas.save(); canvas.clipPath(path)
            canvas.translate(-(a[0] - o[0]).toFloat() + bounds.left, -(a[1] - o[1]).toFloat() + bounds.top)
            canvas.drawBitmap(b, null, android.graphics.RectF(0f, 0f, rootV.width.toFloat(), rootV.height.toFloat()), bmpPaint)
            canvas.restore()
            paint.style = Paint.Style.FILL; paint.color = tint; canvas.drawRoundRect(r, radius, radius, paint)
            if (stroke != 0) { paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f); paint.color = stroke; canvas.drawRoundRect(r, radius, radius, paint) }
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Suppress("DEPRECATION") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun glassFill(v: View, radius: Float) {
        glassViews.add(v)
        v.background = RippleDrawable(ColorStateList.valueOf(0x14000000), GlassDrawable(v, radius), null)
    }

    // ---- Glass styles (fixed presets, only active in glass mode) ---------------------------------
    private fun gsPreset(): GlassPreset = GS_PRESETS[ui.getInt(K_GS_PRESET, 0).coerceIn(0, GS_PRESETS.size - 1)]
    private fun gsRoundMult(): Float = gsPreset().round / 50f
    private fun presetTint(p: GlassPreset): Int {
        val c = if (pal.dark) p.colorDark else p.color
        val base = if (c < 0) (if (pal.dark) 0x101622 else 0xF4F6FA) else c
        return ((p.alpha * 255 / 100) shl 24) or base
    }
    private fun presetStroke(p: GlassPreset): Int {
        val a0 = if (pal.dark) 0x33 else 0x99
        return ((a0 * p.border / 50).coerceIn(0, 255) shl 24) or 0xFFFFFF
    }
    private fun glassTint(): Int = presetTint(gsPreset())
    private fun glassStroke(): Int = presetStroke(gsPreset())
    private fun refreshGlass(rebuildBlur: Boolean) {
        if (!glassMode) return
        if (rebuildBlur) glassBlur = makeBlur(findViewById<ImageView>(R.id.bgImage).drawable)
        glassViews.forEach { it.invalidate() }
    }

    /** Small live preview of a preset: the current picture with a glass pill drawn over it using that preset's own blur, tint, corner and border. */
    private fun presetPreview(p: GlassPreset): Bitmap {
        val n = 96
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val d = findViewById<ImageView>(R.id.bgImage).drawable
        val dw = d?.intrinsicWidth?.coerceAtLeast(1) ?: n; val dh = d?.intrinsicHeight?.coerceAtLeast(1) ?: n
        val sc = maxOf(n.toFloat() / dw, n.toFloat() / dh)
        c.save(); c.translate((n - dw * sc) / 2f, (n - dh * sc) / 2f); c.scale(sc, sc)
        if (d != null) { d.setBounds(0, 0, dw, dh); d.draw(c) } else c.drawColor(pal.bg)
        c.restore()
        val blurred = out.copy(Bitmap.Config.ARGB_8888, true)
        val rad = (n / 12f * p.blur / 50f).toInt()
        if (rad >= 1) boxBlur(blurred, rad, 3)
        val r = android.graphics.RectF(n * 0.10f, n * 0.30f, n * 0.90f, n * 0.70f)
        val cr = n * 0.2f * (p.round / 50f)
        val path = android.graphics.Path().apply { addRoundRect(r, cr, cr, android.graphics.Path.Direction.CW) }
        c.save(); c.clipPath(path); c.drawBitmap(blurred, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)); c.restore()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL; paint.color = presetTint(p); c.drawRoundRect(r, cr, cr, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.5f; paint.color = presetStroke(p); c.drawRoundRect(r, cr, cr, paint)
        return out
    }

    private fun syncGlassSettings() {
        findViewById<View>(R.id.gsBox).visibility = if (glassMode) View.VISIBLE else View.GONE
        if (!glassMode) return
        val row = findViewById<ViewGroup>(R.id.gsRow); row.removeAllViews()
        val sel = ui.getInt(K_GS_PRESET, 0).coerceIn(0, GS_PRESETS.size - 1)
        val names = listOf(R.string.gs_default, R.string.gs_clear, R.string.gs_frosted, R.string.gs_tinted, R.string.gs_smoky)
        GS_PRESETS.forEachIndexed { i, p ->
            val cell = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true; isFocusable = true; contentDescription = getString(names[i])
                setOnClickListener { ui.edit().putInt(K_GS_PRESET, i).apply(); refreshGlass(true); syncGlassSettings() }
                addPressFeedback(this)
            }
            val frame = android.widget.FrameLayout(this).apply {
                val pad = dp(3f).toInt(); setPadding(pad, pad, pad, pad)
                background = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = dp(16f); if (i == sel) setStroke(dp(2.5f).toInt(), pal.primary) }
            }
            frame.addView(ImageView(this).apply { setImageBitmap(presetPreview(p)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(13f)) } }; clipToOutline = true },
                android.widget.FrameLayout.LayoutParams(dp(52f).toInt(), dp(52f).toInt(), android.view.Gravity.CENTER))
            cell.addView(frame)
            cell.addView(TextView(this).apply {
                setText(names[i]); textSize = 11f; typeface = if (i == sel) kufiBold else kufiRegular; setTextColor(pal.ink)
                gravity = android.view.Gravity.CENTER; maxLines = 2; setPadding(0, dp(4f).toInt(), 0, 0)
            })
            row.addView(cell)
        }
    }
    private var glassScrollHooked = false
    private var glassMode = false
    private var applying = false

    // ---- Layout scale and system bars ---------------------------------------------------------
    /** Home geometry follows the screen width: the mockups are 1080 px wide, which is 411 dp on the design phone. */
    private var homeK = 1f
    private var insetTop = 0
    private var insetBottom = 0

    private fun setupEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        else @Suppress("DEPRECATION") { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION }
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        val root = findViewById<View>(R.id.root)
        root.setOnApplyWindowInsetsListener { _, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                insetTop = b.top; insetBottom = b.bottom
            } else @Suppress("DEPRECATION") { insetTop = ins.systemWindowInsetTop; insetBottom = ins.systemWindowInsetBottom }
            applyInsets(); ins
        }
        root.requestApplyInsets()
    }

    /** Pages other than home start below the status bar; the footer clears the navigation bar. Home is placed from the screen top like the mockups. */
    internal fun testInsets(top: Int, bottom: Int) { insetTop = top; insetBottom = bottom; applyInsets() }

    private fun applyInsets() {
        listOf(R.id.pageOnboard, R.id.pageAdvanced, R.id.pageAppearance).forEach { id ->
            findViewById<View>(id)?.let { it.setPadding(it.paddingLeft, insetTop, it.paddingRight, it.paddingBottom) }
        }
        scaleHome(glassMode)
    }

    private fun scaleHome(glass: Boolean) {
        val dm = resources.displayMetrics
        homeK = (dm.widthPixels / dm.density / 411f).coerceIn(0.85f, 1.3f)
        val k = homeK
        fun px(v: Float) = (dp(v) * k).toInt()
        // Reference sizes at the default font setting; the system font-size setting still scales them (sp), and rows wrap and the page scrolls.
        fun ts(v: android.widget.TextView, sp: Float) = v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp * k)
        fun lp(id: Int, top: Float) { findViewById<View>(id).let { v -> (v.layoutParams as ViewGroup.MarginLayoutParams).topMargin = px(top); v.requestLayout() } }
        findViewById<TextView>(R.id.wordmark).let { ts(it, 47f); it.setPadding(0, px(62f), 0, 0) }
        findViewById<ImageView>(R.id.painting).let { (it.layoutParams as ViewGroup.MarginLayoutParams).apply { height = px(213f); topMargin = px(12f) }; it.requestLayout() }
        lp(R.id.statusCard, if (glass) 64f else 29f)
        lp(R.id.btnStart, 22f)
        lp(R.id.rowAppearance, 106f); lp(R.id.rowLanguage, 12f); lp(R.id.rowAdvanced, 12f)
        findViewById<View>(R.id.statusCard).setPadding(px(16f), px(7f), px(16f), px(7f))
        ts(findViewById(R.id.statusView), 13f); ts(findViewById(R.id.statusDetail), 11f)
        findViewById<View>(R.id.statusDot).layoutParams.let { it.width = px(12f); it.height = px(12f) }
        findViewById<Button>(R.id.btnStart).let { ts(it, 13f); it.setPadding(it.paddingLeft, px(10f), it.paddingRight, px(10f)) }
        listOf(R.id.rowAppearance, R.id.rowLanguage, R.id.rowAdvanced).forEach { id ->
            val r = findViewById<ViewGroup>(id)
            r.setPadding(px(16f), px(7f), px(12f), px(7f))
            val inner = r.getChildAt(0) as ViewGroup
            ts(inner.getChildAt(0) as TextView, 12f); ts(inner.getChildAt(1) as TextView, 10f)
            r.getChildAt(1).layoutParams.let { it.width = px(7f); it.height = px(12f) }
        }
        findViewById<TextView>(R.id.versionView).let { ts(it, 9f) }
        findViewById<TextView>(R.id.copyrightView).let { ts(it, 9.4f); (it.layoutParams as ViewGroup.MarginLayoutParams).topMargin = px(19f) }
        findViewById<View>(R.id.footer).setPadding(0, px(6f), 0, maxOf(px(23f), insetBottom + dp(8f).toInt()))
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun styleSegment(b: Button, selected: Boolean) {
        b.background = rounded(if (selected) pal.primary else Color.TRANSPARENT, dp(14f), if (selected) pal.primary else pal.outline)
        b.setTextColor(if (selected) pal.onPrimary else pal.ink)
    }

    private fun rounded(fill: Int, r: Float, stroke: Int? = null): android.graphics.drawable.Drawable {
        val g = GradientDrawable().apply { setColor(fill); cornerRadius = r; if (stroke != null) setStroke(dp(1.5f).toInt(), stroke) }
        return RippleDrawable(ColorStateList.valueOf(0x22000000), g, null)
    }

    private fun cardFill(): Int = if (glassMode) (if (pal.dark) 0xCC101622.toInt() else 0xD9FFFFFF.toInt()) else pal.card

    /** Light press feedback: a quick shrink on touch and a spring back. Skipped when the phone has animations off. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun addPressFeedback(v: View) {
        if (v.getTag(R.id.press_tag) != null) return
        v.setTag(R.id.press_tag, true)
        v.setOnTouchListener { view, ev ->
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                        view.animate().scaleX(1f).scaleY(1f).setDuration(140)
                            .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
                }
            }
            false
        }
    }

    /** Glass-mockup framing of the bell painting: full-height crop at screen aspect, designer crop x=237..815 of the 1254 source, i.e. 35.1% of the slack. Same bitmap, no art change. */
    private fun paintingForScreen(): Bitmap {
        val src = BitmapFactory.decodeResource(resources, R.drawable.painting)
        val dm = resources.displayMetrics
        val aspect = dm.widthPixels.toFloat() / dm.heightPixels
        val cw = minOf(src.width.toFloat(), src.height * aspect); val ch = minOf(src.height.toFloat(), src.width / aspect)
        val x = ((src.width - cw) * 0.351f).toInt(); val y = ((src.height - ch) / 2f).toInt()
        val out = Bitmap.createBitmap(src, x, y, cw.toInt(), ch.toInt())
        return out
    }

    private fun cardR(v: View): Float = if (v.id == R.id.rowAppearance || v.id == R.id.rowLanguage || v.id == R.id.rowAdvanced) dp(14f) * homeK else dp(20f) * homeK

    private fun styleTree(v: View) {
        val tags = (v.tag as? String)?.split(' ') ?: emptyList()
        if (v is Button || v.isClickable) addPressFeedback(v)
        if (v is ViewGroup && "card" in tags) {
            if (glassMode && glassBlur != null) glassFill(v, cardR(v)) else v.background = RippleDrawable(ColorStateList.valueOf(0x14000000),
                GradientDrawable().apply { setColor(cardFill()); cornerRadius = cardR(v) }, null)
        }
        if (v is Button) {
            v.isAllCaps = false
            v.stateListAnimator = null
            v.minHeight = 0; v.minimumHeight = 0
            if ("btnP" in tags) {
                v.background = rounded(if (pal.dyn) pal.primary else 0xFF1E3A5F.toInt(), dp(16f) * homeK, null); v.setTextColor(if (pal.dyn) pal.onPrimary else 0xFFF7F3EA.toInt())
            } else if ("btnO" in tags) {
                if (glassMode && glassBlur != null) glassFill(v, dp(16f)) else v.background = rounded(Color.TRANSPARENT, dp(16f), pal.outline); v.setTextColor(pal.ink)
            }
        }
        if (v is ViewGroup && "chip" in tags) {
            val rad = dp(20f) * homeK
            if (glassMode && glassBlur != null) glassFill(v, rad) else v.background = GradientDrawable().apply { setColor(pal.card); cornerRadius = rad; setStroke(dp(1f).toInt(), pal.divider) }
        }
        if (v is TextView && "chiptext" in tags) v.setTextColor(if (pal.dark) Color.WHITE else Color.BLACK)
        if (v is ImageView && "chev" in tags) {
            v.setColorFilter(pal.grey)
            v.scaleX = if (v.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) 1f else -1f
        }
        if (v is TextView) {
            v.typeface = when {
                "fk" in tags -> kufiBlack
                "fb" in tags -> kufiBold
                else -> kufiRegular
            }
            when {
                "ink" in tags -> v.setTextColor(pal.ink)
                "grey" in tags -> v.setTextColor(pal.grey)
                "warn" in tags -> v.setTextColor(pal.warn)
            }
            if ("logbox" in tags) {
                v.typeface = Typeface.MONOSPACE
                v.setTextColor(pal.ink)
                v.background = GradientDrawable().apply { setColor(if (pal.dark) 0x33FFFFFF else 0x14000000); cornerRadius = dp(12f) }
            }
        }
        if (v is RadioButton) v.buttonTintList = ColorStateList.valueOf(pal.primary)
        if (v is Switch) {
            val on = intArrayOf(android.R.attr.state_checked); val off = intArrayOf(-android.R.attr.state_checked)
            val offThumb = if (pal.dark) 0xFF8A93A3.toInt() else 0xFF8C8578.toInt()
            v.thumbTintList = ColorStateList(arrayOf(on, off), intArrayOf(pal.primary, offThumb))
            v.trackTintList = ColorStateList(arrayOf(on, off), intArrayOf((pal.primary and 0x00FFFFFF) or 0x80000000.toInt(), if (pal.dark) 0xFF2A3040.toInt() else 0xFFD9D3C6.toInt()))
        }
        if ("div" in tags) v.setBackgroundColor(pal.divider)
        if ("footer" in tags) v.setBackgroundColor(if (glassMode) Color.TRANSPARENT else pal.bg)
        if (v is ViewGroup) for (i in 0 until v.childCount) styleTree(v.getChildAt(i))
    }

    companion object {
        const val UI_PREFS = "sakat_ui"
        const val K_DARK = "dark"
        const val K_GLASS = "glass"
        const val K_BG = "bg"
        const val K_DYN = "dynamic_colors"
        const val K_GS_PRESET = "gs_preset"
        /** Fixed glass styles: blur 0..100 (50 = default), tint strength %, tint colour (0 = auto by theme), corner 0..100 (50 = default), border 0..100 (50 = default). Index 0 is the original look. */
        /** color/colorDark: RGB tint in light/dark mode, -1 = the original theme tint. Tints stay readable with each mode's text colour. */
        class GlassPreset(val blur: Int, val alpha: Int, val color: Int, val colorDark: Int, val round: Int, val border: Int)
        val GS_PRESETS = listOf(
            GlassPreset(50, 25, -1, -1, 50, 50),
            GlassPreset(20, 14, -1, -1, 60, 100),
            GlassPreset(85, 45, 0xFFFFFF, 0x2A3345, 50, 60),
            GlassPreset(55, 35, 0x3A6EA5, 0x3A6EA5, 60, 70),
            GlassPreset(65, 50, 0xB8BCC4, 0x000000, 50, 30)
        )
        const val K_ONB = "onboarded"
        const val K_OBSTEP = "ob_step"
        const val USER_BG = "user_bg.jpg"
        private const val REQ_PICK = 42
        const val K_ICON = "app_icon"
        /** Launcher aliases in the manifest, in picker order; the first is the original icon. */
        val ICON_ALIASES = listOf("IconMain", "IconPainting", "IconVanGogh", "IconIslamic", "IconPreRaph", "IconPixel")
        private const val PAGE_HOME = 0
        private const val PAGE_ADVANCED = 1
        private const val PAGE_APPEARANCE = 2
        private const val PAGE_ONBOARD = 3

        /** Installed version read from the package metadata at runtime, never hardcoded. */
        fun versionLabel(ctx: Context): String = try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
            "Sukat " + pi.versionName + " (build " + code + ")"
        } catch (_: Throwable) {
            "Sukat (version unknown)"
        }

        fun arabicDigits(s: String): String = s.map { if (it in '0'..'9') ('٠' + (it - '0')) else it }.joinToString("")

        /** Short Arabic version line, from the installed versionName (digits and dots only). */
        fun versionShort(ctx: Context): String = try {
            val vn = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
            val num = Regex("[0-9.]+").find(vn)?.value ?: vn
            ctx.getString(R.string.version_fmt, if (Lang.current(ctx) == "ar") arabicDigits(num) else num)
        } catch (_: Throwable) { ctx.getString(R.string.version_unknown) }
    }

    /** Draws "©" with the system font: the Noto Arabic fonts have no © glyph. */
    private class SystemFontSpan : MetricAffectingSpan() {
        override fun updateDrawState(tp: TextPaint) { tp.typeface = Typeface.DEFAULT }
        override fun updateMeasureState(tp: TextPaint) { tp.typeface = Typeface.DEFAULT }
    }

    private fun refreshStatus() {
        val prefs = getSharedPreferences(MuteService.PREFS, Context.MODE_PRIVATE)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val dnd = nm.isNotificationPolicyAccessGranted
        val usage = hasUsageAccess()
        val battery = pm.isIgnoringBatteryOptimizations(packageName)
        val running = MuteService.aliveInThisProcess
        val wantedRunning = prefs.getBoolean(MuteService.KEY_RUNNING, false)
        val mode = MuteService.readMode(prefs)
        val review = MuteService.controllerFor(this).reviewNote()

        statusView.text = getString(if (running) R.string.st_running else R.string.st_stopped)
        val missing = buildList {
            if (!dnd) add(getString(R.string.perm_dnd))
            if (!usage) add(getString(R.string.perm_usage))
            if (!battery) add(getString(R.string.perm_battery))
        }
        val detail = findViewById<TextView>(R.id.statusDetail)
        detail.text = when {
            review != null -> getString(R.string.st_review) + "\n(" + review.removePrefix(MuteController.PERSIST_PREFIX) + ")"
            running -> getString(R.string.st_waiting)
            wantedRunning -> getString(R.string.st_was_running)
            missing.isNotEmpty() -> getString(R.string.st_missing, missing.joinToString(getString(R.string.list_sep)))
            else -> getString(R.string.st_ready)
        }
        detail.setTextColor(if (review != null) pal.warn else if (running) pal.green else pal.grey)
        findViewById<TextView>(R.id.statusMode).text =
            getString(if (mode == 1) R.string.mode_line_notif else R.string.mode_line_diag)
        findViewById<View>(R.id.statusDot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (review != null) pal.warn else if (running) (if (pal.dark) pal.green else 0xFF25D366.toInt()) else pal.outline)
        }
        findViewById<Button>(R.id.btnStart).text = getString(if (running) R.string.stop else R.string.start)
        // The long permission paragraphs live in the first-run flow; the home screen only names what is missing.
        findViewById<View>(R.id.permGuide).visibility = View.GONE
        findViewById<View>(R.id.btnDnd).visibility = if (dnd) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnUsage).visibility = if (usage) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnBattery).visibility = if (battery) View.GONE else View.VISIBLE

        findViewById<RadioButton>(R.id.radioDiag).isChecked = mode != 1
        findViewById<RadioButton>(R.id.radioNotif).isChecked = mode == 1

        findViewById<TextView>(R.id.versionInfoView).text = versionLabel(this)
        findViewById<TextView>(R.id.versionView).text = versionShort(this)
        // Mockup: the version line is Noto Sans Arabic Regular (Arabic and Persian only; that font has no Latin).
        findViewById<TextView>(R.id.versionView).typeface = if (Lang.current(this) == "ar" || Lang.current(this) == "fa") sansArabicRegular else kufiRegular
        findViewById<TextView>(R.id.copyrightView).text = SpannableStringBuilder(getString(R.string.copyright)).apply {
            val rtl = Lang.current(this@MainActivity).let { it == "ar" || it == "fa" }
            val year = if (Lang.current(this@MainActivity) == "ar") arabicDigits("2026") else "2026"
            // Mockup (Arabic): rights text, year, then the (c) sign at the far left.
            if (rtl) append(" ").append(year).append(" ")
            else append(" ")
            val s = length
            append("©")
            setSpan(SystemFontSpan(), s, length, 0)
            if (!rtl) append(" ").append(year)
        }
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }
}
