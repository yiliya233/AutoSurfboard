package com.suiseiko.autosurfboard

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView

class ProtectedAppsActivity : Activity() {

    private data class Palette(
        val isDark: Boolean,
        val bg: Int,
        val card: Int,
        val cardBorder: Int,
        val accent: Int,
        val accentSoft: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val switchTrackOff: Int,
        val ripple: Int
    )

    private data class AppEntry(
        val pkg: String,
        val label: String,
        val isLsp: Boolean,
        var selected: Boolean
    )

    private sealed class ListItem {
        data class Header(val title: String) : ListItem()
        data class App(val entry: AppEntry) : ListItem()
    }

    private lateinit var palette: Palette
    private lateinit var countBadge: TextView
    private lateinit var scopeHintText: TextView
    private lateinit var listView: ListView
    private lateinit var loadingContainer: LinearLayout
    private lateinit var searchEdit: EditText

    private val allApps = mutableListOf<AppEntry>()
    private val displayedItems = mutableListOf<ListItem>()
    private val iconCache = mutableMapOf<String, Drawable>()
    private var currentQuery = ""
    private var dirtyNeedsSync = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val syncRunnable = Runnable {
        if (dirtyNeedsSync) {
            dirtyNeedsSync = false
            Thread {
                KillSwitchManager.syncRules(applicationContext, refreshScopeFirst = false)
            }.start()
        }
    }

    private lateinit var adapter: BaseAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = resolvePalette()
        val rootView = buildUi()
        setContentView(rootView)
        setupEdgeToEdge()
        rootView.requestApplyInsets()
        loadAppsAsync()
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(syncRunnable)
        if (dirtyNeedsSync) {
            dirtyNeedsSync = false
            Thread {
                KillSwitchManager.syncRules(applicationContext, refreshScopeFirst = false)
            }.start()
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
                accent = Color.parseColor("#38BDF8"),
                accentSoft = Color.parseColor("#0C2D48"),
                textPrimary = Color.parseColor("#F1F5F9"),
                textSecondary = Color.parseColor("#94A3B8"),
                switchTrackOff = Color.parseColor("#334155"),
                ripple = Color.parseColor("#33FFFFFF")
            )
        } else {
            Palette(
                isDark = false,
                bg = Color.parseColor("#F2F4F7"),
                card = Color.parseColor("#FFFFFF"),
                cardBorder = Color.parseColor("#E6EAF0"),
                accent = Color.parseColor("#0EA5E9"),
                accentSoft = Color.parseColor("#E0F2FE"),
                textPrimary = Color.parseColor("#0F172A"),
                textSecondary = Color.parseColor("#64748B"),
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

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

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val headerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(12))
        }

        val backBtn = TextView(this).apply {
            text = "‹"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(palette.textPrimary)
            background = rippleBg(palette.card, 12, palette.cardBorder, 1)
            setPadding(0, 0, 0, dp(3))
            attachPressScale(this)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                rightMargin = dp(12)
            }
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "管理保护应用"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        scopeHintText = TextView(this).apply {
            text = "正在同步 LSPosed 作用域..."
            textSize = 11.5f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(1), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(scopeHintText)
        topBar.addView(titleCol)

        countBadge = TextView(this).apply {
            text = "已保护 0"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.accent)
            background = roundedBg(palette.accentSoft, 20)
            setPadding(dp(11), dp(5), dp(11), dp(5))
        }
        topBar.addView(countBadge)
        headerContainer.addView(topBar)

        // Search Bar
        searchEdit = EditText(this).apply {
            hint = "搜索应用名称或包名..."
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            background = roundedBg(palette.card, 14, palette.cardBorder, 1)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString()?.trim()?.lowercase() ?: ""
                rebuildDisplayedItems()
            }
        })
        headerContainer.addView(searchEdit)
        root.addView(headerContainer)

        // List + Loading Overlay
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        adapter = createAdapter()
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            selector = roundedBg(Color.TRANSPARENT, 0)
            setPadding(dp(16), dp(4), dp(16), dp(28))
            adapter = this@ProtectedAppsActivity.adapter
            visibility = View.GONE
        }
        frame.addView(listView)

        loadingContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(ProgressBar(this@ProtectedAppsActivity))
            addView(TextView(this@ProtectedAppsActivity).apply {
                text = "正在读取 LSPosed 作用域与应用列表..."
                textSize = 13f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(12), 0, 0)
            })
        }
        frame.addView(loadingContainer)
        root.addView(frame)

        root.setOnApplyWindowInsetsListener { _, insets ->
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
            headerContainer.setPadding(left + dp(16), top + dp(12), right + dp(16), dp(8))
            listView.setPadding(left + dp(16), dp(4), right + dp(16), bottom + dp(28))
            insets
        }

        return root
    }

    private fun createAdapter(): BaseAdapter {
        return object : BaseAdapter() {
            override fun getCount(): Int = displayedItems.size
            override fun getItem(position: Int): Any = displayedItems[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getViewTypeCount(): Int = 2
            override fun getItemViewType(position: Int): Int {
                return when (displayedItems[position]) {
                    is ListItem.Header -> 0
                    is ListItem.App -> 1
                }
            }
            override fun isEnabled(position: Int): Boolean = displayedItems[position] is ListItem.App

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                return when (val item = displayedItems[position]) {
                    is ListItem.Header -> {
                        val tv = (convertView as? TextView) ?: TextView(this@ProtectedAppsActivity).apply {
                            textSize = 12f
                            letterSpacing = 0.04f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(palette.textSecondary)
                            setPadding(dp(6), dp(14), dp(6), dp(8))
                        }
                        tv.text = item.title
                        tv
                    }

                    is ListItem.App -> {
                        val holder: AppRowHolder
                        val rowView: View
                        if (convertView == null || convertView.tag !is AppRowHolder) {
                            holder = createAppRow()
                            rowView = holder.wrapper
                            rowView.tag = holder
                        } else {
                            holder = convertView.tag as AppRowHolder
                            rowView = convertView
                        }
                        bindAppRow(holder, item.entry)
                        rowView
                    }
                }
            }
        }
    }

    private class AppRowHolder(
        val wrapper: FrameLayout,
        val card: LinearLayout,
        val icon: ImageView,
        val title: TextView,
        val lspTag: TextView,
        val pkg: TextView,
        val toggle: Switch
    )

    private fun createAppRow(): AppRowHolder {
        val wrapper = FrameLayout(this).apply {
            setPadding(0, 0, 0, dp(8))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleBg(palette.card, 16, palette.cardBorder, 1)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            attachPressScale(this)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val icon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                rightMargin = dp(12)
            }
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
        }

        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val lspTag = TextView(this).apply {
            text = "LSPosed"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.accent)
            background = roundedBg(palette.accentSoft, 8)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(6)
            }
        }

        nameRow.addView(title)
        nameRow.addView(lspTag)

        val pkg = TextView(this).apply {
            textSize = 11.5f
            setTextColor(palette.textSecondary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }

        textCol.addView(nameRow)
        textCol.addView(pkg)

        val toggle = Switch(this).apply {
            try {
                thumbDrawable = buildSwitchThumb()
                trackDrawable = buildSwitchTrack()
                switchMinWidth = dp(48)
                minimumWidth = dp(48)
                showText = false
                splitTrack = false
            } catch (_: Throwable) {
            }
            isClickable = false
            isFocusable = false
        }

        card.addView(icon)
        card.addView(textCol)
        card.addView(toggle)
        wrapper.addView(card)

        return AppRowHolder(wrapper, card, icon, title, lspTag, pkg, toggle)
    }

    private fun bindAppRow(holder: AppRowHolder, entry: AppEntry) {
        holder.title.text = entry.label
        holder.pkg.text = entry.pkg
        holder.lspTag.visibility = if (entry.isLsp) View.VISIBLE else View.GONE

        val cached = iconCache[entry.pkg]
        if (cached != null) {
            holder.icon.setImageDrawable(cached)
        } else {
            holder.icon.setImageResource(android.R.drawable.sym_def_app_icon)
            Thread {
                val loaded = try {
                    packageManager.getApplicationIcon(entry.pkg)
                } catch (_: Throwable) {
                    null
                }
                if (loaded != null) {
                    mainHandler.post {
                        iconCache[entry.pkg] = loaded
                        if (holder.pkg.text == entry.pkg) {
                            holder.icon.setImageDrawable(loaded)
                        }
                    }
                }
            }.start()
        }

        holder.toggle.setOnCheckedChangeListener(null)
        holder.toggle.isChecked = entry.selected
        holder.card.setOnClickListener { view ->
            entry.selected = !entry.selected
            holder.toggle.isChecked = entry.selected
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            persistSelectionAndScheduleSync()
        }
    }

    private fun persistSelectionAndScheduleSync() {
        val selected = allApps.filter { it.selected }.map { it.pkg }.toSet()
        KillSwitchManager.updateUserSelection(this, selected)
        updateCountBadge()

        dirtyNeedsSync = true
        mainHandler.removeCallbacks(syncRunnable)
        mainHandler.postDelayed(syncRunnable, 500L)
    }

    private fun updateCountBadge() {
        val count = allApps.count { it.selected }
        countBadge.text = "已保护 $count"
    }

    private fun rebuildDisplayedItems() {
        displayedItems.clear()
        val filtered = if (currentQuery.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.lowercase().contains(currentQuery) ||
                    it.pkg.lowercase().contains(currentQuery)
            }
        }

        val lspGroup = filtered.filter { it.isLsp }
        val otherGroup = filtered.filter { !it.isLsp }

        if (lspGroup.isNotEmpty()) {
            displayedItems.add(ListItem.Header("LSPosed 作用域（默认保护 · ${lspGroup.size}）"))
            lspGroup.forEach { displayedItems.add(ListItem.App(it)) }
        }
        if (otherGroup.isNotEmpty()) {
            displayedItems.add(ListItem.Header("其他已安装应用（${otherGroup.size}）"))
            otherGroup.forEach { displayedItems.add(ListItem.App(it)) }
        }
        adapter.notifyDataSetChanged()
    }

    private fun loadAppsAsync() {
        Thread {
            val lspScope = KillSwitchManager.refreshLsposedScope(this@ProtectedAppsActivity)
            val debugMsg = KillSwitchManager.getScopeDebug(this@ProtectedAppsActivity)
            val protectedSet = KillSwitchManager.getProtectedPackages(this@ProtectedAppsActivity)
            val pm = packageManager

            val mustInclude = setOf(
                "com.google.android.googlequicksearchbox",
                "com.google.android.apps.bard",
                "com.twitter.android"
            )
            val skip = setOf(
                "android",
                "com.android.systemui",
                ModuleConfig.MODULE_PACKAGE,
                ModuleConfig.SURFBOARD_PACKAGE
            )

            val entries = pm.getInstalledApplications(0)
                .filter { info ->
                    info.packageName !in skip &&
                        info.uid >= 10000 &&
                        ((info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                            info.packageName in lspScope ||
                            info.packageName in protectedSet ||
                            info.packageName in mustInclude)
                }
                .map { info ->
                    val label = try {
                        pm.getApplicationLabel(info).toString()
                    } catch (_: Throwable) {
                        info.packageName
                    }
                    AppEntry(
                        pkg = info.packageName,
                        label = label,
                        isLsp = info.packageName in lspScope,
                        selected = info.packageName in protectedSet
                    )
                }
                .sortedWith(
                    compareByDescending<AppEntry> { it.isLsp }
                        .thenByDescending { it.selected }
                        .thenBy { it.label.lowercase() }
                )

            // Pre-warm icons for top 20 visible rows for snappy initial render
            entries.take(20).forEach { entry ->
                try {
                    iconCache[entry.pkg] = pm.getApplicationIcon(entry.pkg)
                } catch (_: Throwable) {
                }
            }

            mainHandler.post {
                allApps.clear()
                allApps.addAll(entries)
                scopeHintText.text = debugMsg.ifEmpty { "LSPosed 作用域：${lspScope.size} 个应用" }
                updateCountBadge()
                rebuildDisplayedItems()
                loadingContainer.visibility = View.GONE
                listView.visibility = View.VISIBLE
            }
        }.start()
    }
}
