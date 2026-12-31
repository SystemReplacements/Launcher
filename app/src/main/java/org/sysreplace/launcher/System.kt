package org.sysreplace.launcher

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.sysreplace.common.SRAppTheme
import kotlin.math.hypot

/** Widget host whose views report a long press, so widgets get the same menu as icons. */
class WidgetHost(ctx: Context) : AppWidgetHost(ctx, 1024) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView = WidgetHostView(context)
}

class WidgetHostView(ctx: Context) : AppWidgetHostView(ctx) {
    var onLong: (() -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var fired = false
    private val longPress = Runnable { fired = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); onLong?.invoke() }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { fired = false; downX = e.x; downY = e.y; handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > slop) handler.removeCallbacks(longPress)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
        }
        return fired
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) handler.removeCallbacks(longPress)
        return fired || super.onTouchEvent(e)
    }
}

/** Optional accessibility service: only to lock the screen and open notifications. */
class LockService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        @Volatile var instance: LockService? = null

        fun lock(ctx: Context) {
            val s = instance
            if (s != null && Build.VERSION.SDK_INT >= 28) { s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN); return }
            Toast.makeText(ctx, "Turn on Launcher in Accessibility to lock with a double tap", Toast.LENGTH_LONG).show()
            runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        @SuppressLint("WrongConstant")
        fun notifications(ctx: Context) {
            instance?.let { it.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); return }
            runCatching {
                val sb = ctx.getSystemService("statusbar")
                Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
            }
        }
    }
}

/**
 * Tells the wallpaper service the real screen size, as the stock launcher does. Without it Android keeps the wallpaper
 * cropped and scaled for another size and stretches that copy, so it looks smaller and blurry. Only sent when it
 * differs, because each change makes Android crop the wallpaper again from the original picture.
 */
fun fitWallpaper(activity: android.app.Activity) {
    val (a, b) = if (Build.VERSION.SDK_INT >= 30) activity.windowManager.maximumWindowMetrics.bounds.let { it.width() to it.height() }
    else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") activity.windowManager.defaultDisplay.getRealMetrics(it) }
        .let { it.widthPixels to it.heightPixels }
    val w = minOf(a, b)
    val h = maxOf(a, b)   // portrait, so turning the phone doesn't crop it again
    val wm = WallpaperManager.getInstance(activity)
    if (w > 0 && (wm.desiredMinimumWidth != w || wm.desiredMinimumHeight != h)) runCatching { wm.suggestDesiredDimensions(w, h) }
}

/** True when the wallpaper is light enough for dark text and status bar icons. */
fun wallpaperWantsDarkText(ctx: Context): Boolean {
    if (Build.VERSION.SDK_INT < 27) return false
    val c = runCatching { WallpaperManager.getInstance(ctx).getWallpaperColors(WallpaperManager.FLAG_SYSTEM) }.getOrNull() ?: return false
    if (Build.VERSION.SDK_INT >= 31) return (c.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
    return Color(c.primaryColor.toArgb()).luminance() > 0.6f
}

fun isDefaultHome(ctx: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 29) ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
    else ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName == ctx.packageName

fun requestDefaultHome(act: ComponentActivity) {
    if (Build.VERSION.SDK_INT >= 29) {
        val rm = act.getSystemService(RoleManager::class.java)
        if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && runCatching {
                @Suppress("DEPRECATION") act.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 7)
            }.isSuccess) return
    }
    runCatching { act.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        .onFailure { act.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}

/** Confirms "Add to home screen" requests from other apps: shortcuts and widgets. */
class PinActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val req = getSystemService(LauncherApps::class.java).getPinItemRequest(intent)
        if (req == null || !req.isValid) { finish(); return }
        val label = when (req.requestType) {
            LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT -> req.shortcutInfo?.shortLabel?.toString()
            else -> req.getAppWidgetProviderInfo(this)?.loadLabel(packageManager)
        } ?: ""
        setContent {
            SRAppTheme {
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("Add to home screen?") },
                    text = { Text(label) },
                    confirmButton = { TextButton(onClick = { add(req); finish() }) { Text("Add") } },
                    dismissButton = { TextButton(onClick = { finish() }) { Text("Cancel") } },
                )
            }
        }
    }

    private fun add(req: LauncherApps.PinItemRequest) {
        if (req.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT) {
            val s = req.shortcutInfo ?: return
            if (req.accept()) Store.addShortcut(s)
        } else {
            val info = req.getAppWidgetProviderInfo(this) ?: return
            val id = Store.host.allocateAppWidgetId()
            if (req.accept(Bundle().apply { putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id) })) Store.addWidget(id, info, 0)
            else Store.host.deleteAppWidgetId(id)
        }
    }
}

// Built once: the drawer search runs these for every app on every key press.
private val MARKS = Regex("\\p{M}+")
private val WORD_BREAK = Regex("[^\\p{L}\\p{N}]+")

private fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(MARKS, "").replace('ł', 'l')

/** An app label made searchable: lowercase without accents, and its word initials. */
private class Searchable(val text: String, val initials: String)

/** Worked out once per label, not on every key press. */
private val searchable = java.util.concurrent.ConcurrentHashMap<String, Searchable>()

private fun searchableOf(label: String): Searchable = searchable[label] ?: run {
    val l = norm(label)
    if (searchable.size > 2000) searchable.clear() // labels of uninstalled or renamed apps don't pile up
    Searchable(l, l.split(WORD_BREAK).filter { it.isNotEmpty() }.joinToString("") { it.take(1) }).also { searchable[label] = it }
}

/** A search text in the form [matchesKey] compares: normalised once per key press, not once per app. */
fun searchKey(query: String) = norm(query.trim())

/** Drawer search: ignores case and accents (ą → a, ł → l), matches anywhere or by word initials. */
fun matches(label: String, query: String): Boolean = matchesKey(label, searchKey(query))

/** [matches] with a query already made by [searchKey]. */
fun matchesKey(label: String, q: String): Boolean {
    if (q.isEmpty()) return true
    val s = searchableOf(label)
    if (s.text.contains(q)) return true
    return q.length > 1 && s.initials.startsWith(q)
}

