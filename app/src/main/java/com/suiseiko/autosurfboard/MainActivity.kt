package com.suiseiko.autosurfboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private data class Palette(
        val isDark: Boolean,
        val bg: Int,
        val card: Int,
        val cardBorder: Int,
        val innerTile: Int,
        val accent: Int,
        val accentSoft: Int,
        val success: Int,
        val successSoft: Int,
        val danger: Int,
        val dangerSoft: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val divider: Int,
        val switchTrackOff: Int,
        val ripple: Int
    )

    private lateinit var palette: Palette
    private lateinit var prefs: SharedPreferences
    private var usingWorldReadable = false
    private var isBindingValues = false
    private val autoSaveHandler = Handler(Looper.getMainLooper())
    private val debouncedSaveRunnable = Runnable {
        if (!isBindingValues) {
            saveValues(normalizeInputs = false)
        }
    }

    private lateinit var moduleBadge: TextView
    private lateinit var vpnDot: View
    private lateinit var vpnValueText: TextView
    private lateinit var rootDot: View
    private lateinit var rootValueText: TextView
    private lateinit var rootHintText: TextView
    private lateinit var lastStopEventText: TextView
    private lateinit var prefsWarningText: TextView

    private lateinit var switchEnabled: Switch
    private lateinit var switchAutoStart: Switch
    private lateinit var switchAutoStop: Switch
    private lateinit var switchOnlyStopIfStartedByUs: Switch
    private lateinit var switchUseRootStop: Switch
    private lateinit var switchWaitVpnReady: Switch
    private lateinit var switchStrictBlock: Switch
    private lateinit var switchKillSwitch: Switch
    private lateinit var killSwitchStatusText: TextView
    private lateinit var killSwitchAppsText: TextView
    private lateinit var batteryStatusText: TextView

    private lateinit var editStopDelaySec: EditText
    private lateinit var editWaitTimeoutMs: EditText
    private lateinit var editStartUri: EditText
    private lateinit var editStopUri: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = resolvePalette()
        prefs = openModulePrefs()
        val rootView = buildUi()
        setContentView(rootView)
        setupEdgeToEdge()
        rootView.requestApplyInsets()
        loadValues()
        bindAutoSaveListeners()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        autoSaveHandler.removeCallbacks(debouncedSaveRunnable)
        if (!isBindingValues) {
            saveValues(normalizeInputs = true)
        }
    }

    private fun resolvePalette(): Palette {
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val isDark = nightMode == Configuration.UI_MODE_NIGHT_YES
        return if (isDark) {
            Palette(
                isDark = true,
                bg = Color.parseColor("#0D1117"),
                card = Color.parseColor("#161B22"),
                cardBorder = Color.parseColor("#262C36"),
                innerTile = Color.parseColor("#1F2630"),
                accent = Color.parseColor("#38BDF8"),
                accentSoft = Color.parseColor("#0C2D48"),
                success = Color.parseColor("#34D399"),
                successSoft = Color.parseColor("#063326"),
                danger = Color.parseColor("#FB7185"),
                dangerSoft = Color.parseColor("#3B181C"),
                textPrimary = Color.parseColor("#F1F5F9"),
                textSecondary = Color.parseColor("#94A3B8"),
                divider = Color.parseColor("#242B35"),
                switchTrackOff = Color.parseColor("#334155"),
                ripple = Color.parseColor("#33FFFFFF")
            )
        } else {
            Palette(
                isDark = false,
                bg = Color.parseColor("#F2F4F7"),
                card = Color.parseColor("#FFFFFF"),
                cardBorder = Color.parseColor("#E6EAF0"),
                innerTile = Color.parseColor("#F6F8FB"),
                accent = Color.parseColor("#0EA5E9"),
                accentSoft = Color.parseColor("#E0F2FE"),
                success = Color.parseColor("#059669"),
                successSoft = Color.parseColor("#D1FAE5"),
                danger = Color.parseColor("#E11D48"),
                dangerSoft = Color.parseColor("#FEE2E2"),
                textPrimary = Color.parseColor("#0F172A"),
                textSecondary = Color.parseColor("#64748B"),
                divider = Color.parseColor("#EDF0F5"),
                switchTrackOff = Color.parseColor("#CBD5E1"),
                ripple = Color.parseColor("#22000000")
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun setupEdgeToEdge() {
        try {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
                window.insetsController?.let { ctrl ->
                    val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    val flags = if (palette.isDark) 0 else mask
                    ctrl.setSystemBarsAppearance(flags, mask)
                }
            } else {
                var sysFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                if (!palette.isDark && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    sysFlags = sysFlags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                }
                if (!palette.isDark && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    sysFlags = sysFlags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
                window.decorView.systemUiVisibility = sysFlags
            }
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION", "WorldReadableFiles")
    private fun openModulePrefs(): SharedPreferences {
        return try {
            val sp = getSharedPreferences(ModuleConfig.PREFS_NAME, Context.MODE_WORLD_READABLE)
            usingWorldReadable = true
            sp
        } catch (_: SecurityException) {
            usingWorldReadable = false
            getSharedPreferences(ModuleConfig.PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    private fun attachPressScale(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(100L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                }
            }
            false
        }
    }

    private fun scheduleDebouncedSave() {
        if (isBindingValues) return
        autoSaveHandler.removeCallbacks(debouncedSaveRunnable)
        autoSaveHandler.postDelayed(debouncedSaveRunnable, 350L)
    }

    private fun bindAutoSaveListeners() {
        val switches = listOf(
            switchEnabled,
            switchAutoStart,
            switchAutoStop,
            switchOnlyStopIfStartedByUs,
            switchUseRootStop,
            switchWaitVpnReady,
            switchStrictBlock
        )
        for (sw in switches) {
            sw.setOnCheckedChangeListener { view, _ ->
                if (!isBindingValues) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    autoSaveHandler.removeCallbacks(debouncedSaveRunnable)
                    saveValues(normalizeInputs = false)
                }
            }
        }

        switchKillSwitch.setOnCheckedChangeListener { view, isChecked ->
            if (!isBindingValues) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                KillSwitchManager.setEnabled(this, isChecked)
                syncKillSwitchAsync(showToast = true, refreshScopeFirst = true)
            }
        }

        val inputs = listOf(
            editStopDelaySec,
            editWaitTimeoutMs,
            editStartUri,
            editStopUri
        )
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                scheduleDebouncedSave()
            }
        }
        for (et in inputs) {
            et.imeOptions = EditorInfo.IME_ACTION_DONE
            et.addTextChangedListener(watcher)
            et.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus && !isBindingValues) {
                    autoSaveHandler.removeCallbacks(debouncedSaveRunnable)
                    saveValues(normalizeInputs = true)
                }
            }
            et.setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    autoSaveHandler.removeCallbacks(debouncedSaveRunnable)
                    saveValues(normalizeInputs = true)
                    v.clearFocus()
                }
                false
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun roundedBg(fill: Int, radiusDp: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeDp > 0) {
                setStroke(dp(strokeDp), strokeColor)
            }
        }
    }

    private fun rippleBg(fill: Int, radiusDp: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Int = 0): RippleDrawable {
        val content = roundedBg(fill, radiusDp, strokeColor, strokeDp)
        val mask = roundedBg(Color.WHITE, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), content, mask)
    }

    private fun buildSwitchThumb(): StateListDrawable {
        val makeThumb = {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setSize(dp(22), dp(22))
            }
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), InsetDrawable(makeThumb(), dp(3)))
            addState(intArrayOf(), InsetDrawable(makeThumb(), dp(3)))
        }
    }

    private fun buildSwitchTrack(): StateListDrawable {
        val onTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(palette.accent)
            setSize(dp(48), dp(28))
        }
        val offTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(palette.switchTrackOff)
            setSize(dp(48), dp(28))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), onTrack)
            addState(intArrayOf(), offTrack)
        }
    }

    private fun createSectionTitle(title: String): TextView {
        return TextView(this).apply {
            text = title
            textSize = 12f
            letterSpacing = 0.04f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textSecondary)
            setPadding(dp(8), dp(18), dp(8), dp(8))
        }
    }

    private fun createCard(padH: Int = 16, padV: Int = 6): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(palette.card, 20, palette.cardBorder, 1)
            setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun addDivider(card: LinearLayout, marginH: Int = 0) {
        val v = View(this).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1).coerceAtLeast(1)
            ).apply {
                leftMargin = dp(marginH)
                rightMargin = dp(marginH)
            }
        }
        card.addView(v)
    }

    private fun addSwitchRow(card: LinearLayout, title: String, subtitle: String? = null, addTopDivider: Boolean = false): Switch {
        if (addTopDivider) {
            addDivider(card)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(13), 0, dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(12)
            }
        }
        val titleTv = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(palette.textPrimary)
            setTypeface(typeface, Typeface.NORMAL)
        }
        textCol.addView(titleTv)
        if (!subtitle.isNullOrBlank()) {
            val subTv = TextView(this).apply {
                text = subtitle
                textSize = 12f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(2), 0, 0)
            }
            textCol.addView(subTv)
        }

        val sw = Switch(this).apply {
            try {
                thumbDrawable = buildSwitchThumb()
                trackDrawable = buildSwitchTrack()
                switchMinWidth = dp(48)
                minimumWidth = dp(48)
                showText = false
                splitTrack = false
            } catch (_: Throwable) {
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        row.setOnClickListener { sw.isChecked = !sw.isChecked }
        row.addView(textCol)
        row.addView(sw)
        card.addView(row)
        return sw
    }

    private fun addInlineNumberRow(
        card: LinearLayout,
        title: String,
        subtitle: String,
        unit: String,
        inputWidthDp: Int
    ): EditText {
        addDivider(card)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(12)
            }
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(palette.textPrimary)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })

        val et = EditText(this).apply {
            textSize = 14f
            isSingleLine = true
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            background = roundedBg(palette.innerTile, 12, palette.cardBorder, 1)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(inputWidthDp), dp(38))
        }

        val unitTv = TextView(this).apply {
            text = unit
            textSize = 13f
            setTextColor(palette.textSecondary)
            setPadding(dp(6), 0, 0, 0)
        }

        row.addView(textCol)
        row.addView(et)
        row.addView(unitTv)
        card.addView(row)
        return et
    }

    private fun addUriInputRow(card: LinearLayout, label: String, addTopDivider: Boolean = false): EditText {
        if (addTopDivider) {
            addDivider(card)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val labelTv = TextView(this).apply {
            text = label
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textSecondary)
            setPadding(dp(2), 0, 0, dp(6))
        }
        val et = EditText(this).apply {
            textSize = 14f
            isSingleLine = true
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            background = roundedBg(palette.innerTile, 12, palette.cardBorder, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        box.addView(labelTv)
        box.addView(et)
        card.addView(box)
        return et
    }

    private fun createMetricTile(
        label: String,
        dotOut: (View) -> Unit,
        valueOut: (TextView) -> Unit,
        hintText: String? = null,
        hintOut: ((TextView) -> Unit)? = null
    ): LinearLayout {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(palette.innerTile, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.textSecondary)
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                rightMargin = dp(6)
            }
        }
        val labelTv = TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(palette.textSecondary)
        }
        topRow.addView(dot)
        topRow.addView(labelTv)
        tile.addView(topRow)

        val valTv = TextView(this).apply {
            text = "检测中..."
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            setPadding(0, dp(6), 0, 0)
        }
        tile.addView(valTv)

        if (!hintText.isNullOrBlank()) {
            val hTv = TextView(this).apply {
                text = hintText
                textSize = 11f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(2), 0, 0)
            }
            tile.addView(hTv)
            hintOut?.invoke(hTv)
        }

        dotOut(dot)
        valueOut(valTv)
        return tile
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(palette.bg)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(28))
        }
        scroll.addView(content)

        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val left: Int
            val top: Int
            val right: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                left = sys.left
                top = sys.top
                right = sys.right
                bottom = sys.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            content.setPadding(left + dp(16), top + dp(14), right + dp(16), bottom + dp(28))
            insets
        }

        // Hero Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(2), dp(18))
        }

        val iconView = ImageView(this).apply {
            setImageResource(R.drawable.ic_app_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                rightMargin = dp(12)
            }
        }
        header.addView(iconView)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "AutoSurfboard"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        titleCol.addView(TextView(this).apply {
            text = "LSPosed · Surfboard 自动代理"
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(titleCol)

        moduleBadge = TextView(this).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        header.addView(moduleBadge)
        content.addView(header)

        // Dashboard Status Card
        val statusCard = createCard(padH = 14, padV = 14)
        val tileRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val vpnTile = createMetricTile(
            label = "VPN 通道",
            dotOut = { vpnDot = it },
            valueOut = { vpnValueText = it },
            hintText = "点击刷新状态"
        ).apply {
            background = rippleBg(palette.innerTile, 14)
            attachPressScale(this)
            setOnClickListener { refreshStatus() }
            (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(8)
        }

        val rootTile = createMetricTile(
            label = "Root 权限",
            dotOut = { rootDot = it },
            valueOut = { rootValueText = it },
            hintText = "点击刷新 / 授权",
            hintOut = { rootHintText = it }
        ).apply {
            background = rippleBg(palette.innerTile, 14)
            attachPressScale(this)
            setOnClickListener { refreshRootStatus(showToast = true) }
            (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(8)
        }

        tileRow.addView(vpnTile)
        tileRow.addView(rootTile)
        statusCard.addView(tileRow)

        val recordRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(2))
        }
        lastStopEventText = TextView(this).apply {
            textSize = 12f
            setTextColor(palette.textSecondary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            text = "最近关闭记录：暂无"
        }
        recordRow.addView(lastStopEventText)
        statusCard.addView(recordRow)

        prefsWarningText = TextView(this).apply {
            textSize = 12f
            setTextColor(palette.danger)
            background = roundedBg(palette.dangerSoft, 12)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
            visibility = if (usingWorldReadable) View.GONE else View.VISIBLE
            text = "未检测到 LSPosed 跨进程配置权限，配置暂仅本地保存。请在 LSPosed 启用后强杀重启本应用。"
        }
        statusCard.addView(prefsWarningText)
        content.addView(statusCard)

        // Quick Control Bar
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        }

        val btnTestStart = Button(this).apply {
            text = "启动 Surfboard"
            isAllCaps = false
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.accent)
            background = rippleBg(palette.accentSoft, 14)
            stateListAnimator = null
            attachPressScale(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                val uri = editStartUri.text.toString().trim().ifEmpty { ModuleConfig.DEFAULT_START_URI }
                val ok = SurfboardController.startSurfboard(this@MainActivity, uri, force = true)
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "已发送启动指令" else "发送启动指令失败，请检查 Surfboard 是否已安装",
                    Toast.LENGTH_SHORT
                ).show()
                window.decorView.postDelayed({ refreshStatus() }, 1500L)
            }
        }

        val btnTestStop = Button(this).apply {
            text = "停止 Surfboard"
            isAllCaps = false
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.danger)
            background = rippleBg(palette.dangerSoft, 14)
            stateListAnimator = null
            attachPressScale(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                leftMargin = dp(6)
            }
            setOnClickListener {
                val uri = editStopUri.text.toString().trim().ifEmpty { ModuleConfig.DEFAULT_STOP_URI }
                if (switchUseRootStop.isChecked) {
                    Thread {
                        val (ok, detail) = SurfboardController.stopSurfboardViaRoot(uri)
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                if (ok) "Root 关闭指令已发送" else "Root 关闭失败: $detail",
                                Toast.LENGTH_LONG
                            ).show()
                            window.decorView.postDelayed({ refreshStatus() }, 1500L)
                        }
                    }.start()
                } else {
                    val ok = SurfboardController.stopSurfboard(this@MainActivity, uri)
                    Toast.makeText(
                        this@MainActivity,
                        if (ok) "已发送停止指令" else "发送停止指令失败，请检查 Surfboard 是否已安装",
                        Toast.LENGTH_SHORT
                    ).show()
                    window.decorView.postDelayed({ refreshStatus() }, 1500L)
                }
            }
        }

        quickRow.addView(btnTestStart)
        quickRow.addView(btnTestStop)
        content.addView(quickRow)

        // Basic Controls Card
        content.addView(createSectionTitle("基础控制"))
        val basicCard = createCard()
        switchEnabled = addSwitchRow(basicCard, "启用模块总开关")
        switchAutoStart = addSwitchRow(
            basicCard,
            "自动启动 Surfboard",
            "目标应用进入前台时自动触发",
            addTopDivider = true
        )
        switchAutoStop = addSwitchRow(
            basicCard,
            "退出自动关闭 Surfboard",
            "所有受管界面退出后触发",
            addTopDivider = true
        )
        switchOnlyStopIfStartedByUs = addSwitchRow(
            basicCard,
            "仅在本模块启动时自动关闭",
            "避免误关你手动开启的 Surfboard",
            addTopDivider = true
        )
        switchUseRootStop = addSwitchRow(
            basicCard,
            "使用 Root 方式关闭 Surfboard（推荐）",
            "无视 HyperOS 后台限制与弹出拦截",
            addTopDivider = true
        )
        editStopDelaySec = addInlineNumberRow(
            basicCard,
            "退出延迟关闭",
            "建议 3~5 秒防切后台误断",
            "秒",
            64
        )
        content.addView(basicCard)

        // Network Gate Card
        content.addView(createSectionTitle("防地区泄露（网络闸门）"))
        val gateCard = createCard()
        switchWaitVpnReady = addSwitchRow(
            gateCard,
            "等待 VPN 就绪后再放行网络请求",
            "挂起非主线程 DNS / Socket 直至 VPN 网卡稳定 150ms"
        )
        switchStrictBlock = addSwitchRow(
            gateCard,
            "超时未就绪时拦截请求（严格防泄露）",
            "超时拒绝直连，避免暴露真实地区 IP",
            addTopDivider = true
        )
        editWaitTimeoutMs = addInlineNumberRow(
            gateCard,
            "等待 VPN 超时",
            "默认 5000 ms",
            "ms",
            84
        )
        content.addView(gateCard)

        // Kernel Kill-Switch Card
        content.addView(createSectionTitle("内核级防泄露（Root iptables）"))
        val ksCard = createCard()
        switchKillSwitch = addSwitchRow(
            ksCard,
            "仅允许走 VPN 网卡（Kill-Switch）",
            "禁止受保护应用直连，彻底防 Cronet / QUIC / 后台泄露"
        )
        addDivider(ksCard)
        val ksInfoBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        killSwitchStatusText = TextView(this).apply {
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textSecondary)
            text = KillSwitchManager.getLastStatus(this@MainActivity)
        }
        killSwitchAppsText = TextView(this).apply {
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(4), 0, dp(10))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val btnPickApps = Button(this).apply {
            text = "管理保护应用"
            isAllCaps = false
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.accent)
            background = rippleBg(palette.accentSoft, 12)
            stateListAnimator = null
            attachPressScale(this)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(42)
            )
            setOnClickListener {
                startActivity(Intent(this@MainActivity, ProtectedAppsActivity::class.java))
            }
        }
        ksInfoBox.addView(killSwitchStatusText)
        ksInfoBox.addView(killSwitchAppsText)
        ksInfoBox.addView(btnPickApps)
        ksCard.addView(ksInfoBox)
        content.addView(ksCard)

        // URI Card
        content.addView(createSectionTitle("高级 · 控制 URI"))
        val uriCard = createCard()
        editStartUri = addUriInputRow(uriCard, "启动 URI")
        editStopUri = addUriInputRow(uriCard, "停止 URI", addTopDivider = true)
        content.addView(uriCard)

        // Background Keep-Alive Card
        content.addView(createSectionTitle("后台保活权限（防拦截广播）"))
        val bgCard = createCard(padH = 14, padV = 14)
        batteryStatusText = TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textSecondary)
            setPadding(dp(2), 0, dp(2), dp(10))
            text = "电池策略：检测中..."
        }
        val bgBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val btnBattery = Button(this).apply {
            text = "无限制省电"
            isAllCaps = false
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.accent)
            background = rippleBg(palette.accentSoft, 12)
            stateListAnimator = null
            attachPressScale(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                Thread {
                    SurfboardController.grantBackgroundPermissionsViaRoot(packageName)
                    val ignoredNow = SurfboardController.isIgnoringBatteryOptimizations(this@MainActivity)
                    runOnUiThread {
                        refreshBatteryStatus()
                        if (ignoredNow) {
                            Toast.makeText(
                                this@MainActivity,
                                "已通过 Root 设为无限制省电并放行后台",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val opened = SurfboardController.requestIgnoreBatteryOptimization(this@MainActivity)
                            if (!opened) {
                                Toast.makeText(
                                    this@MainActivity,
                                    "无法打开电池优化设置页，请在系统设置中手动设为无限制",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }.start()
            }
        }
        val btnAutostart = Button(this).apply {
            text = "自启动设置"
            isAllCaps = false
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            background = rippleBg(palette.innerTile, 12, palette.cardBorder, 1)
            stateListAnimator = null
            attachPressScale(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                leftMargin = dp(6)
            }
            setOnClickListener {
                val opened = SurfboardController.openAutostartSettings(this@MainActivity)
                if (!opened) {
                    Toast.makeText(
                        this@MainActivity,
                        "无法打开自启动设置页，请在系统应用设置中手动开启",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        bgBtnRow.addView(btnBattery)
        bgBtnRow.addView(btnAutostart)
        bgCard.addView(batteryStatusText)
        bgCard.addView(bgBtnRow)
        content.addView(bgCard)

        // Help Card
        content.addView(createSectionTitle("使用说明"))
        val helpCard = createCard(padH = 16, padV = 14)
        helpCard.addView(TextView(this).apply {
            textSize = 12.5f
            setTextColor(palette.textSecondary)
            setLineSpacing(dp(4).toFloat(), 1.0f)
            text = """
                • LSPosed 中启用本模块，并在作用域仅勾选目标应用（如 Gemini 需同时勾 Google）。
                • Surfboard 提前选好节点并开启分应用代理（建议只勾对应目标应用）。
                • HyperOS 请为本应用开启「自启动」和「省电策略：无限制」，以防后台广播被拦截。
                • 开启「内核级防泄露」后，会自动读取 LSPosed 作用域内全部应用并默认勾选，也可在「管理保护应用」单独排除或增减。
                • 修改任意开关或参数会自动即时保存，目标应用下次请求或重启即生效。
            """.trimIndent()
        })
        content.addView(helpCard)

        return scroll
    }

    private fun refreshStatus() {
        val active = ModuleStatus.isModuleActive() || usingWorldReadable
        if (active) {
            moduleBadge.text = "● 已激活"
            moduleBadge.setTextColor(palette.success)
            moduleBadge.background = roundedBg(palette.successSoft, 20)
        } else {
            moduleBadge.text = "● 未激活"
            moduleBadge.setTextColor(palette.danger)
            moduleBadge.background = roundedBg(palette.dangerSoft, 20)
        }

        val vpnUp = SurfboardController.isVpnActive(this)
        (vpnDot.background as? GradientDrawable)?.setColor(if (vpnUp) palette.success else palette.textSecondary)
        vpnValueText.text = if (vpnUp) "已连接" else "未连接"
        vpnValueText.setTextColor(if (vpnUp) palette.success else palette.textPrimary)

        val lastStop = getSharedPreferences(StopControlReceiver.STATUS_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(StopControlReceiver.KEY_LAST_STOP_EVENT, "暂无")
        lastStopEventText.text = "最近关闭：$lastStop"

        refreshKillSwitchUi()
        refreshBatteryStatus()
        refreshRootStatus(showToast = false)
        autoRefreshLsposedScopeAndSync()
    }

    private fun refreshBatteryStatus() {
        val ignored = SurfboardController.isIgnoringBatteryOptimizations(this)
        if (ignored) {
            batteryStatusText.text = "电池策略：无限制（已忽略电池优化）"
            batteryStatusText.setTextColor(palette.success)
        } else {
            batteryStatusText.text = "电池策略：受限（建议点下方按钮设为无限制）"
            batteryStatusText.setTextColor(palette.danger)
        }
    }

    private fun autoRefreshLsposedScopeAndSync() {
        Thread {
            val before = KillSwitchManager.getProtectedPackages(this@MainActivity)
            KillSwitchManager.refreshLsposedScope(this@MainActivity)
            val after = KillSwitchManager.getProtectedPackages(this@MainActivity)
            if (KillSwitchManager.isEnabled(this@MainActivity) && after != before) {
                KillSwitchManager.syncRules(this@MainActivity, refreshScopeFirst = false)
            }
            runOnUiThread {
                refreshKillSwitchUi()
            }
        }.start()
    }

    private fun refreshKillSwitchUi() {
        val status = KillSwitchManager.getLastStatus(this)
        val enabled = KillSwitchManager.isEnabled(this)
        killSwitchStatusText.text = status
        killSwitchStatusText.setTextColor(
            when {
                !enabled -> palette.textSecondary
                status.startsWith("已锁定") -> palette.success
                status.contains("失败") || status.contains("未找到") -> palette.danger
                else -> palette.textPrimary
            }
        )

        val pkgs = KillSwitchManager.getProtectedPackages(this)
        val lspScope = KillSwitchManager.getLsposedScope(this)
        val excludedCount = (lspScope - pkgs).size
        if (pkgs.isEmpty()) {
            killSwitchAppsText.text = if (lspScope.isNotEmpty()) {
                "已保护应用：0（已手动排除 $excludedCount 个 LSPosed 应用）"
            } else {
                "已保护应用：暂无（将自动同步 LSPosed 作用域）"
            }
        } else {
            val pm = packageManager
            val labels = pkgs.sorted().map { pkg ->
                try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } catch (_: Throwable) {
                    pkg
                }
            }
            val excludedSuffix = if (excludedCount > 0) " · 已排除 $excludedCount 个" else ""
            killSwitchAppsText.text = "已保护 (${pkgs.size}$excludedSuffix)：${labels.joinToString("、")}"
        }
    }

    private fun syncKillSwitchAsync(showToast: Boolean, refreshScopeFirst: Boolean = true) {
        killSwitchStatusText.text = "正在同步 LSPosed 作用域与内核规则..."
        killSwitchStatusText.setTextColor(palette.textSecondary)
        Thread {
            val (ok, status) = KillSwitchManager.syncRules(this@MainActivity, refreshScopeFirst = refreshScopeFirst)
            runOnUiThread {
                refreshKillSwitchUi()
                if (showToast) {
                    Toast.makeText(
                        this@MainActivity,
                        status,
                        if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun refreshRootStatus(showToast: Boolean) {
        (rootDot.background as? GradientDrawable)?.setColor(palette.textSecondary)
        rootValueText.text = "检测中..."
        rootValueText.setTextColor(palette.textPrimary)
        Thread {
            val granted = SurfboardController.checkRootAccess()
            runOnUiThread {
                if (granted) {
                    (rootDot.background as? GradientDrawable)?.setColor(palette.success)
                    rootValueText.text = "已授权"
                    rootValueText.setTextColor(palette.success)
                    rootHintText.text = "点击重新检测"
                } else {
                    (rootDot.background as? GradientDrawable)?.setColor(palette.danger)
                    rootValueText.text = "未授权"
                    rootValueText.setTextColor(palette.danger)
                    rootHintText.text = "请在管理器授予 Root"
                }
                if (showToast) {
                    Toast.makeText(
                        this@MainActivity,
                        if (granted) "Root 权限已授权" else "未获取到 Root 权限，请在管理器中授权后重试",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }.start()
    }

    private fun loadValues() {
        isBindingValues = true
        try {
            switchEnabled.isChecked = prefs.getBoolean(ModuleConfig.KEY_ENABLED, ModuleConfig.DEFAULT_ENABLED)
            switchAutoStart.isChecked = prefs.getBoolean(ModuleConfig.KEY_AUTO_START, ModuleConfig.DEFAULT_AUTO_START)
            switchAutoStop.isChecked = prefs.getBoolean(ModuleConfig.KEY_AUTO_STOP, ModuleConfig.DEFAULT_AUTO_STOP)
            switchOnlyStopIfStartedByUs.isChecked = prefs.getBoolean(
                ModuleConfig.KEY_ONLY_STOP_IF_STARTED_BY_US,
                ModuleConfig.DEFAULT_ONLY_STOP_IF_STARTED_BY_US
            )
            switchUseRootStop.isChecked = prefs.getBoolean(
                ModuleConfig.KEY_USE_ROOT_STOP,
                ModuleConfig.DEFAULT_USE_ROOT_STOP
            )
            switchWaitVpnReady.isChecked = prefs.getBoolean(
                ModuleConfig.KEY_WAIT_VPN_READY,
                ModuleConfig.DEFAULT_WAIT_VPN_READY
            )
            switchStrictBlock.isChecked = prefs.getBoolean(
                ModuleConfig.KEY_STRICT_BLOCK_ON_TIMEOUT,
                ModuleConfig.DEFAULT_STRICT_BLOCK_ON_TIMEOUT
            )
            editStopDelaySec.setText(
                prefs.getInt(ModuleConfig.KEY_STOP_DELAY_SEC, ModuleConfig.DEFAULT_STOP_DELAY_SEC).toString()
            )
            editWaitTimeoutMs.setText(
                prefs.getInt(ModuleConfig.KEY_WAIT_TIMEOUT_MS, ModuleConfig.DEFAULT_WAIT_TIMEOUT_MS).toString()
            )
            editStartUri.setText(prefs.getString(ModuleConfig.KEY_START_URI, ModuleConfig.DEFAULT_START_URI))
            editStopUri.setText(prefs.getString(ModuleConfig.KEY_STOP_URI, ModuleConfig.DEFAULT_STOP_URI))
            switchKillSwitch.isChecked = KillSwitchManager.isEnabled(this)
        } finally {
            isBindingValues = false
        }
    }

    private fun saveValues(normalizeInputs: Boolean) {
        val stopDelaySec = editStopDelaySec.text.toString().trim().toIntOrNull()
            ?.coerceIn(0, 300) ?: ModuleConfig.DEFAULT_STOP_DELAY_SEC
        val waitTimeoutMs = editWaitTimeoutMs.text.toString().trim().toIntOrNull()
            ?.coerceIn(500, 30000) ?: ModuleConfig.DEFAULT_WAIT_TIMEOUT_MS
        val startUri = editStartUri.text.toString().trim().ifEmpty { ModuleConfig.DEFAULT_START_URI }
        val stopUri = editStopUri.text.toString().trim().ifEmpty { ModuleConfig.DEFAULT_STOP_URI }

        prefs.edit()
            .putBoolean(ModuleConfig.KEY_ENABLED, switchEnabled.isChecked)
            .putBoolean(ModuleConfig.KEY_AUTO_START, switchAutoStart.isChecked)
            .putBoolean(ModuleConfig.KEY_AUTO_STOP, switchAutoStop.isChecked)
            .putBoolean(ModuleConfig.KEY_ONLY_STOP_IF_STARTED_BY_US, switchOnlyStopIfStartedByUs.isChecked)
            .putBoolean(ModuleConfig.KEY_USE_ROOT_STOP, switchUseRootStop.isChecked)
            .putBoolean(ModuleConfig.KEY_WAIT_VPN_READY, switchWaitVpnReady.isChecked)
            .putBoolean(ModuleConfig.KEY_STRICT_BLOCK_ON_TIMEOUT, switchStrictBlock.isChecked)
            .putInt(ModuleConfig.KEY_STOP_DELAY_SEC, stopDelaySec)
            .putInt(ModuleConfig.KEY_WAIT_TIMEOUT_MS, waitTimeoutMs)
            .putString(ModuleConfig.KEY_START_URI, startUri)
            .putString(ModuleConfig.KEY_STOP_URI, stopUri)
            .apply()

        if (normalizeInputs) {
            isBindingValues = true
            try {
                if (editStopDelaySec.text.toString() != stopDelaySec.toString()) {
                    editStopDelaySec.setText(stopDelaySec.toString())
                }
                if (editWaitTimeoutMs.text.toString() != waitTimeoutMs.toString()) {
                    editWaitTimeoutMs.setText(waitTimeoutMs.toString())
                }
                if (editStartUri.text.toString() != startUri) {
                    editStartUri.setText(startUri)
                }
                if (editStopUri.text.toString() != stopUri) {
                    editStopUri.setText(stopUri)
                }
            } finally {
                isBindingValues = false
            }
        }
    }
}
