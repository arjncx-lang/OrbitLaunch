package com.oneandonly.orbitlaunch

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val viewModel by lazy { ViewModelProvider(this)[LauncherViewModel::class.java] }
    private lateinit var honeycomb: HoneycombView
    private var allApps: List<AppInfo> = emptyList()
    private var lastIconShape: String? = null
    private var settingsHoneycombApp: AppInfo? = null
    private var navBarInsetPx: Int = 0
    private var showStatusBar: Boolean = true

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { viewModel.refreshApps() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        lastIconShape = iconAppearanceFingerprint()

        val settings = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (settings.getInt("icon_raster_version", 0) < 2) {
            settings.edit().putInt("icon_raster_version", 2).apply()
            lastIconShape = "hd-upgrade"
        }

        applyTransparentSystemBars()

        val root = findViewById<LinearLayout>(R.id.root)
        val clockSection = findViewById<LinearLayout>(R.id.clockSection)
        val ivDayNight = findViewById<ImageView>(R.id.ivDayNight)
        val tvAmPm = findViewById<TextView>(R.id.tvAmPm)
        val tvDate = findViewById<TextView>(R.id.tvDate)
        val etSearch = findViewById<EditText>(R.id.etSearch)
        honeycomb = findViewById(R.id.honeycomb)
        val btnRefresh = findViewById<ImageView>(R.id.btnRefresh)
        val btnAddShortcut = findViewById<ImageView>(R.id.btnAddShortcut)
        val btnSearch = findViewById<ImageView>(R.id.btnSearch)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sb = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val nb = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            navBarInsetPx = nb.bottom.takeIf { it > 0 } ?: systemNavBarHeightPx()
            clockSection.setPadding(0, sb.top + 8.dp, 0, 8.dp)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        btnRefresh.setOnClickListener {
            val spin = ObjectAnimator.ofFloat(it, View.ROTATION, it.rotation, it.rotation + 360f).apply {
                duration = 700
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
            etSearch.text?.clear()
            val job = viewModel.refreshApps(forceReload = true)
            lifecycleScope.launch {
                job.join()
                delay(700)
                spin.cancel()
                Toast.makeText(this@MainActivity, "Refreshed", Toast.LENGTH_SHORT).show()
            }
        }

        btnAddShortcut.setOnClickListener { showAddShortcutDialog() }

        btnSearch.setOnClickListener {
            if (etSearch.visibility == View.VISIBLE) closeSearch(etSearch) else openSearch(etSearch)
        }

        etSearch.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val drawableEnd = etSearch.compoundDrawables[2]
                if (drawableEnd != null && event.rawX >= etSearch.right - etSearch.paddingEnd - drawableEnd.bounds.width()) {
                    closeSearch(etSearch)
                    return@setOnTouchListener true
                }
            }
            false
        }

        lifecycleScope.launch {
            while (true) {
                updateDateAndDayNight(tvDate, ivDayNight, tvAmPm)
                delay(60_000)
            }
        }

        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)

        honeycomb.listener = object : HoneycombView.Listener {
            override fun onAppClick(app: AppInfo) {
                if (app.isLauncherSettings) openLauncherSettings() else viewModel.launchApp(app)
            }
            override fun onAppLongClick(app: AppInfo) {
                if (app.isLauncherSettings) openLauncherSettings() else showAppMenu(app)
            }
            override fun onClusterZoomChanged(zoom: Float) {
                getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .edit()
                    .putFloat("honeycomb_zoom", zoom.coerceIn(0.45f, 2.4f))
                    .apply()
            }
        }
        applyHoneycombAppearance(prefs)
        applyChromeVisibility(prefs)

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                val filtered = if (q.isBlank()) allApps else allApps.filter { it.label.contains(q, true) }
                submitAppsToHome(filtered, searching = q.isNotBlank())
            }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })

        lifecycleScope.launch {
            viewModel.apps.collect { apps ->
                allApps = apps
                val q = etSearch.text?.toString() ?: ""
                val filtered = if (q.isBlank()) apps else apps.filter { it.label.contains(q, true) }
                submitAppsToHome(filtered, searching = q.isNotBlank())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyTransparentSystemBars()
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)

        updateDateAndDayNight(
            findViewById(R.id.tvDate),
            findViewById(R.id.ivDayNight),
            findViewById(R.id.tvAmPm)
        )

        val etSearch = findViewById<EditText>(R.id.etSearch)
        if (etSearch.visibility == View.VISIBLE) closeSearch(etSearch)

        applyChromeVisibility(prefs)
        applyHoneycombAppearance(prefs)

        val iconAppearance = iconAppearanceFingerprint()
        val iconAppearanceChanged = iconAppearance != lastIconShape
        lastIconShape = iconAppearance

        // Rebuild settings tile if icon density pipeline changed
        if (iconAppearanceChanged) settingsHoneycombApp = null

        viewModel.refreshApps(forceReload = iconAppearanceChanged)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        viewModel.refreshApps()
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(packageReceiver) } catch (_: Exception) {}
    }

    private fun iconAppearanceFingerprint(): String {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val shape = prefs.getString("icon_shape", "round").let {
            if (it == "round" || it == "square" || it == "hexagon" || it == "original") it else "round"
        }
        return "$shape|${prefs.getFloat("icon_scale", 1.0f)}|${prefs.getFloat("icon_corner_radius", 0.2f)}"
    }

    private fun applyTransparentSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.enableEdgeToEdge(window)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            window.navigationBarDividerColor = Color.TRANSPARENT
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        window.decorView.post { clearDecorSystemBarBackgrounds() }
        applyStatusBarVisibility()
    }

    private fun applyStatusBarVisibility() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        showStatusBar = prefs.getBoolean("show_status_bar", true)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (showStatusBar) {
            controller.show(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun clearDecorSystemBarBackgrounds() {
        val decor = window.decorView
        listOf(
            android.R.id.navigationBarBackground,
            android.R.id.statusBarBackground
        ).forEach { id ->
            decor.findViewById<View>(id)?.let { bar ->
                bar.setBackgroundColor(Color.TRANSPARENT)
                bar.background = null
                bar.alpha = 0f
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
    }

    private fun applyChromeVisibility(prefs: android.content.SharedPreferences) {
        val searchEnabled = prefs.getBoolean("search_enabled", true)
        findViewById<ImageView>(R.id.btnSearch).visibility =
            if (searchEnabled) View.VISIBLE else View.GONE
        findViewById<ImageView>(R.id.btnRefresh).visibility =
            if (prefs.getBoolean("show_refresh", true)) View.VISIBLE else View.GONE
        findViewById<ImageView>(R.id.btnAddShortcut).visibility =
            if (prefs.getBoolean("show_add", true)) View.VISIBLE else View.GONE

        val showTime = prefs.getBoolean("show_time", true)
        val timeVis = if (showTime) View.VISIBLE else View.GONE
        findViewById<ImageView>(R.id.ivDayNight).visibility = timeVis
        findViewById<TextView>(R.id.tvAmPm).visibility = timeVis
        findViewById<TextView>(R.id.tvDate).visibility = timeVis

        applyStatusBarVisibility()
    }

    private fun openLauncherSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun settingsHoneycombEntry(): AppInfo {
        settingsHoneycombApp?.let { return it }
        val entry = AppInfo(
            label = "Settings",
            packageName = "$packageName.launcher_settings",
            activityName = "LauncherSettings",
            icon = createSettingsHoneycombIcon(),
            userHandle = Process.myUserHandle(),
            isLauncherSettings = true
        )
        settingsHoneycombApp = entry
        return entry
    }

    private fun createSettingsHoneycombIcon(): Bitmap {
        val size = (128f * resources.displayMetrics.density).toInt().coerceIn(256, 512)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3A3C.toInt() }
        val r = size / 2f
        canvas.drawCircle(r, r, r, bg)
        val gear = ContextCompat.getDrawable(this, R.drawable.ic_settings)!!.mutate()
        val pad = (size * 0.22f).toInt()
        gear.setBounds(pad, pad, size - pad, size - pad)
        gear.setTint(0xFFFFFFFF.toInt())
        gear.draw(canvas)
        return bmp
    }

    /**
     * Honeycomb layout appearance:
     * - [honeycomb_zoom] = whole-cluster zoom (pinch / double-tap on home)
     * - [honeycomb_closeness] = relative packing (0 loose … 1 packed)
     * - app names / label size
     */
    private fun applyHoneycombAppearance(prefs: android.content.SharedPreferences) {
        val clusterZoom = if (prefs.contains("honeycomb_zoom")) {
            prefs.getFloat("honeycomb_zoom", 1f)
        } else {
            1f
        }.coerceIn(0.45f, 2.4f)
        val closeness = prefs.getFloat("honeycomb_closeness", 0.55f).coerceIn(0f, 1f)
        val spacingFactor = 1.55f - closeness * (1.55f - 0.90f)
        val names = prefs.getBoolean("show_app_names", true)
        val labelSp = prefs.getFloat("label_text_size", 11f).coerceIn(9f, 17f)
        honeycomb.setAppearance(
            clusterZoom = clusterZoom,
            spacingFactor = spacingFactor,
            showLabels = names,
            labelTextSizeSp = labelSp
        )
    }

    private fun submitAppsToHome(apps: List<AppInfo>, searching: Boolean) {
        val settings = settingsHoneycombEntry()
        val honeycombApps = if (searching) {
            val q = findViewById<EditText>(R.id.etSearch).text?.toString().orEmpty()
            if (settings.label.contains(q, ignoreCase = true)) listOf(settings) + apps
            else apps
        } else {
            // First node is the spiral center
            listOf(settings) + apps
        }
        honeycomb.setApps(honeycombApps)
    }

    private fun updateDateAndDayNight(tvDate: TextView, ivDayNight: ImageView, tvAmPm: TextView) {
        val now = Date()
        tvDate.text = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(now)
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val isAm = hour < 12
        tvAmPm.text = if (isAm) "AM" else "PM"
        val isDay = hour in 6..17
        ivDayNight.setImageResource(if (isDay) R.drawable.ic_sun else R.drawable.ic_moon)
        ivDayNight.contentDescription = if (isDay) "Day" else "Night"
    }

    private fun systemNavBarHeightPx(): Int {
        val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
    }

    private fun openSearch(etSearch: EditText) {
        etSearch.visibility = View.VISIBLE
        etSearch.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearch(etSearch: EditText) {
        etSearch.text?.clear()
        etSearch.visibility = View.GONE
        etSearch.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
        submitAppsToHome(allApps, searching = false)
    }

    private fun showAppMenu(app: AppInfo) {
        val title = app.label + if (app.isWorkProfile) " (Work)" else ""
        val options = mutableListOf<String>().apply {
            add("Hide")
            if (app.isShortcut) add("Delete Shortcut") else add("App Info")
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Hide" -> viewModel.hideApp(app)
                    "Delete Shortcut" -> viewModel.deleteShortcut(app)
                    "App Info" -> {
                        try {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", app.packageName, null)
                                }
                            )
                        } catch (_: Exception) {}
                    }
                }
            }
            .show()
    }

    private fun showAddShortcutDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val gap = (12 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        val etUrl = EditText(this).apply {
            hint = "https://example.com"
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
            setSingleLine()
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val etTitle = EditText(this).apply {
            hint = "Title for this shortcut"
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
            setSingleLine()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gap }
        }
        container.addView(etUrl)
        container.addView(etTitle)

        AlertDialog.Builder(this)
            .setTitle("Add website shortcut")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val url = etUrl.text?.toString()?.trim().orEmpty()
                if (url.isBlank()) return@setPositiveButton
                val title = etTitle.text?.toString()?.trim().orEmpty()
                    .ifBlank { Uri.parse(if (url.startsWith("http")) url else "https://$url").host ?: url }
                lifecycleScope.launch {
                    val fetchedIcon = viewModel.fetchFavicon(url)
                    viewModel.addShortcut(title, url, fetchedIcon ?: viewModel.defaultWebIcon())
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
