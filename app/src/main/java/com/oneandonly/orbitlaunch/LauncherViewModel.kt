package com.oneandonly.orbitlaunch

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.util.DisplayMetrics
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs: SharedPreferences =
        application.getSharedPreferences("launcher_prefs", Context.MODE_PRIVATE)

    private val launcherApps =
        application.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    private val userManager =
        application.getSystemService(Context.USER_SERVICE) as UserManager

    private val iconPx: Int = run {
        val density = application.resources.displayMetrics.density
        (128f * density).toInt().coerceIn(256, 512)
    }

    private val iconLoadDpi: Int = run {
        val dpi = application.resources.displayMetrics.densityDpi
        min(dpi * 2, DisplayMetrics.DENSITY_XXXHIGH * 2)
    }

    private val _installedApps = MutableStateFlow<List<AppInfo>>(emptyList())
    private val _shortcuts = MutableStateFlow<List<AppInfo>>(emptyList())
    private val _hiddenIds = MutableStateFlow<List<String>>(emptyList())

    val apps: StateFlow<List<AppInfo>> = combine(_installedApps, _shortcuts, _hiddenIds) { installed, shortcuts, hidden ->
        (installed + shortcuts)
            .filterNot { hidden.contains(it.id) }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.isWorkProfile }))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hiddenApps: StateFlow<List<AppInfo>> = combine(_installedApps, _shortcuts, _hiddenIds) { installed, shortcuts, hidden ->
        (installed + shortcuts)
            .filter { hidden.contains(it.id) }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.isWorkProfile }))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val shortcutIconDir: File by lazy {
        File(application.filesDir, "shortcut_icons").apply { mkdirs() }
    }

    init {
        loadShortcuts()
        loadHidden()
        refreshApps()
    }

    fun refreshApps(forceReload: Boolean = false): Job = viewModelScope.launch(Dispatchers.IO) {
        loadHidden()
        val myPkg = getApplication<Application>().packageName
        val myUser = Process.myUserHandle()
        val settingsPrefs = getApplication<Application>().getSharedPreferences("settings", Context.MODE_PRIVATE)
        val shape = settingsPrefs.getString("icon_shape", "round").let {
            if (it == "round" || it == "square" || it == "hexagon" || it == "original") it else "round"
        }
        val scale = settingsPrefs.getFloat("icon_scale", 1.0f)
        val cornerRadius = settingsPrefs.getFloat("icon_corner_radius", 0.2f)
        val cache = if (forceReload) emptyMap()
            else _installedApps.value.associateBy { it.id }
                .filterValues { it.icon.width >= iconPx && it.icon.height >= iconPx }

        _installedApps.value = userManager.userProfiles.flatMap { userHandle ->
            try {
                launcherApps.getActivityList(null, userHandle).mapNotNull { info ->
                    if (info.applicationInfo.packageName == myPkg) return@mapNotNull null
                    val key = "${info.applicationInfo.packageName}|${info.componentName.className}|$userHandle"
                    cache[key] ?: AppInfo(
                        label = info.label.toString(),
                        packageName = info.applicationInfo.packageName,
                        activityName = info.componentName.className,
                        icon = applyIconShape(
                            applyIconScale(
                                rawIconBitmap(
                                    info.getIcon(iconLoadDpi),
                                    foregroundOnly = shape == "original"
                                ),
                                scale
                            ),
                            shape,
                            cornerRadius
                        ),
                        userHandle = userHandle,
                        isWorkProfile = userHandle != myUser
                    )
                }
            } catch (_: Exception) { emptyList() }
        }

        if (forceReload) reshapeShortcuts(shape, cornerRadius)
    }

    private fun reshapeShortcuts(shape: String?, cornerRadius: Float) {
        _shortcuts.value = _shortcuts.value.map { shortcut ->
            val iconFile = File(shortcutIconDir, "${shortcut.packageName}.png")
            val rawIcon = if (iconFile.exists()) BitmapFactory.decodeFile(iconFile.absolutePath) else defaultWebIcon()
            shortcut.copy(icon = applyIconShape(normalizeIconSize(rawIcon), shape, cornerRadius))
        }
    }

    private fun rawIconBitmap(drawable: Drawable, foregroundOnly: Boolean = false): Bitmap {
        val bmp = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
        bmp.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(bmp)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable is AdaptiveIconDrawable) {
            drawable.setBounds(0, 0, iconPx, iconPx)
            if (!foregroundOnly) {
                drawable.background?.apply { setBounds(0, 0, iconPx, iconPx); draw(canvas) }
            }
            val fg = drawable.foreground
            if (fg != null) {
                fg.setBounds(0, 0, iconPx, iconPx)
                fg.draw(canvas)
            } else if (foregroundOnly) {
                drawable.setBounds(0, 0, iconPx, iconPx)
                drawable.draw(canvas)
            }
        } else {
            drawable.setBounds(0, 0, iconPx, iconPx)
            drawable.draw(canvas)
        }
        return bmp
    }

    private fun applyIconScale(bitmap: Bitmap, scale: Float = currentIconScale()): Bitmap {
        if (scale == 1f && bitmap.width == iconPx && bitmap.height == iconPx) {
            return bitmap
        }
        val output = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888)
        output.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(output)
        val newSize = iconPx * scale
        val offset = (iconPx - newSize) / 2f
        val destRect = RectF(offset, offset, offset + newSize, offset + newSize)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(bitmap, null, destRect, paint)
        return output
    }

    private fun normalizeIconSize(bitmap: Bitmap): Bitmap = applyIconScale(bitmap, 1.0f)

    private fun applyIconShape(
        bitmap: Bitmap,
        shape: String? = currentIconShape(),
        cornerRadius: Float = currentCornerRadius()
    ): Bitmap {
        if (shape == "original" || (shape != "round" && shape != "square" && shape != "hexagon")) {
            return bitmap
        }
        val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        output.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rect = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        when (shape) {
            "round" -> canvas.drawOval(rect, paint)
            "hexagon" -> canvas.drawPath(flatTopHexagonPath(bitmap.width.toFloat()), paint)
            else -> {
                val radiusPx = cornerRadius.coerceIn(0f, 0.5f) * (bitmap.width / 2f)
                canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
            }
        }
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        return output
    }

    private fun flatTopHexagonPath(size: Float): Path {
        val path = Path()
        val cx = size / 2f
        val cy = size / 2f
        val r = size / 2f - 0.5f
        for (i in 0 until 6) {
            val angle = Math.PI / 3.0 * i - Math.PI / 6.0
            val x = cx + r * cos(angle).toFloat()
            val y = cy + r * sin(angle).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    private fun settingsPrefs() = getApplication<Application>().getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun currentIconScale() = settingsPrefs().getFloat("icon_scale", 1.0f)
    private fun currentIconShape() = settingsPrefs().getString("icon_shape", "round").let {
        if (it == "round" || it == "square" || it == "hexagon" || it == "original") it else "round"
    }
    private fun currentCornerRadius() = settingsPrefs().getFloat("icon_corner_radius", 0.2f)

    fun hideApp(app: AppInfo) {
        if (_hiddenIds.value.contains(app.id)) return
        _hiddenIds.value = _hiddenIds.value + app.id
        persistHidden()
    }

    fun unhideApp(app: AppInfo) {
        _hiddenIds.value = _hiddenIds.value - app.id
        persistHidden()
    }

    fun launchApp(app: AppInfo) {
        try {
            if (app.isShortcut) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(app.shortcutUrl))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                getApplication<Application>().startActivity(intent)
            } else {
                launcherApps.startMainActivity(
                    ComponentName(app.packageName, app.activityName),
                    app.userHandle, null, null
                )
            }
        } catch (_: Exception) {}
    }

    suspend fun fetchFavicon(url: String): Bitmap? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val normalized = if (!url.startsWith("http://") && !url.startsWith("https://")) "https://$url" else url
            val host = Uri.parse(normalized).host ?: return@withContext null
            conn = URL("https://www.google.com/s2/favicons?sz=128&domain=$host")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun defaultWebIcon(): Bitmap {
        val drawable = ContextCompat.getDrawable(getApplication(), R.drawable.ic_web)!!
        return drawable.toBitmap(iconPx, iconPx)
    }

    fun addShortcut(title: String, url: String, icon: Bitmap) {
        val normalized = if (!url.startsWith("http://") && !url.startsWith("https://")) "https://$url" else url
        val id = "shortcut_${System.currentTimeMillis()}"
        val iconFile = File(shortcutIconDir, "$id.png")
        try {
            FileOutputStream(iconFile).use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (_: Exception) {}

        val shortcut = AppInfo(
            label = title,
            packageName = id,
            activityName = "",
            icon = applyIconShape(normalizeIconSize(icon)),
            userHandle = Process.myUserHandle(),
            isWorkProfile = false,
            isShortcut = true,
            shortcutUrl = normalized
        )
        _shortcuts.value = _shortcuts.value + shortcut
        persistShortcuts()
    }

    fun deleteShortcut(app: AppInfo) {
        if (!app.isShortcut) return
        _shortcuts.value = _shortcuts.value.filterNot { it.packageName == app.packageName }
        File(shortcutIconDir, "${app.packageName}.png").delete()
        persistShortcuts()
    }

    private fun persistShortcuts() {
        val arr = JSONArray()
        _shortcuts.value.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.packageName)
                put("title", s.label)
                put("url", s.shortcutUrl)
            })
        }
        prefs.edit().putString("shortcuts", arr.toString()).apply()
    }

    private fun loadShortcuts() {
        val raw = prefs.getString("shortcuts", null) ?: return
        try {
            val arr = JSONArray(raw)
            val myUser = Process.myUserHandle()
            val loaded = (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val iconFile = File(shortcutIconDir, "$id.png")
                val icon = if (iconFile.exists()) BitmapFactory.decodeFile(iconFile.absolutePath) else null
                AppInfo(
                    label = obj.getString("title"),
                    packageName = id,
                    activityName = "",
                    icon = applyIconShape(normalizeIconSize(icon ?: defaultWebIcon())),
                    userHandle = myUser,
                    isWorkProfile = false,
                    isShortcut = true,
                    shortcutUrl = obj.getString("url")
                )
            }
            _shortcuts.value = loaded
        } catch (_: Exception) {}
    }

    private fun persistHidden() = prefs.edit().putString("hidden_apps", _hiddenIds.value.joinToString(",")).apply()

    private fun loadHidden() {
        val saved = prefs.getString("hidden_apps", "") ?: ""
        _hiddenIds.value = if (saved.isBlank()) emptyList()
        else saved.split(",").filter { it.isNotBlank() }
    }
}
