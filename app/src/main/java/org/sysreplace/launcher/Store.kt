package org.sysreplace.launcher

import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.MediaStore
import android.util.AtomicFile
import android.util.LruCache
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.sysreplace.common.SRSettings
import java.io.File
import java.io.FileOutputStream
import java.text.Collator
import java.util.concurrent.Executors
import kotlin.math.ceil

/** Containers an item can be in, besides a folder (whose id is used). */
const val HOME = -1L
const val DOCK = -2L

/** An app the system lists in the launcher, for one user (work profiles have their own). */
class AppInfo(val key: String, val component: ComponentName, val user: UserHandle, val label: String, val info: LauncherActivityInfo) {
    val pkg: String get() = component.packageName
}

/**
 * Something placed on the home screen, in the dock or in a folder. On the home screen [page], [x], [y]
 * and the span [w] × [h] say where; in the dock and in folders [x] is the position.
 * Keys: an app is "package/activity#user serial", a shortcut "package#user serial" plus [shortcutId].
 */
data class Item(
    val id: Long, val type: String, val container: Long, val page: Int = 0, val x: Int = 0, val y: Int = 0,
    val w: Int = 1, val h: Int = 1, val key: String = "", val title: String = "", val widgetId: Int = -1, val shortcutId: String = "",
) {
    val isIcon get() = type == APP || type == SHORTCUT
    val pkg get() = key.substringBefore('#').substringBefore('/')

    fun json(): JSONObject = JSONObject().put("id", id).put("type", type).put("c", container).put("p", page).put("x", x).put("y", y)
        .put("w", w).put("h", h).put("k", key).put("t", title).put("wid", widgetId).put("sid", shortcutId)

    companion object {
        const val APP = "app"; const val FOLDER = "folder"; const val WIDGET = "widget"; const val SHORTCUT = "shortcut"
        fun from(o: JSONObject) = Item(o.getLong("id"), o.getString("type"), o.getLong("c"), o.optInt("p"), o.optInt("x"), o.optInt("y"),
            o.optInt("w", 1), o.optInt("h", 1), o.optString("k"), o.optString("t"), o.optInt("wid", -1), o.optString("sid"))
    }
}

/** Where a dragged icon would land. */
sealed interface Target {
    data class Cell(val page: Int, val x: Int, val y: Int) : Target
    data class Dock(val index: Int) : Target
}

/** The installed apps and the home screen layout, shared by the home screen, settings and pin requests. */
object Store {
    private lateinit var ctx: Context
    val items = mutableStateListOf<Item>()
    val apps = mutableStateListOf<AppInfo>()
    private var byKey: Map<String, AppInfo> = emptyMap()
    /** Bumped when apps change, so icons load again. */
    var version by mutableIntStateOf(0)
    val host: AppWidgetHost by lazy { WidgetHost(ctx) }
    private val io = Executors.newSingleThreadExecutor()
    private val file get() = File(ctx.filesDir, "workspace.json")
    /** Written to a new file, synced and renamed: a crash or power cut mid-write leaves the old layout whole. */
    private val layout by lazy { AtomicFile(file) }
    /** Where a layout file that couldn't be read is kept, so no save ever overwrites the only copy. */
    private val badFile get() = File(file.path + ".bad")
    /** The layout file couldn't be read completely: it's copied to [badFile] before anything is saved. */
    @Volatile private var loadFailed = false
    /** Size of one home screen cell in dp, to size new widgets. */
    /** One home screen cell in dp (width to height); icons grow with it on tablets. */
    var cellDp by mutableStateOf(80f to 110f)

    /** Tablets (smallest width 600 dp or more) start with a 6 × 5 grid and 6 drawer columns, phones with 5 × 6 and 5. */
    val tablet get() = android.content.res.Resources.getSystem().configuration.smallestScreenWidthDp >= 600
    val defCols get() = if (tablet) "6" else "5"
    val defRows get() = if (tablet) "5" else "6"

    val la: LauncherApps get() = ctx.getSystemService(LauncherApps::class.java)
    private val um: UserManager get() = ctx.getSystemService(UserManager::class.java)

    val cols get() = SRSettings.string("ln_cols", defCols).toIntOrNull() ?: 5
    val rows get() = SRSettings.string("ln_rows", defRows).toIntOrNull() ?: 6
    val drawer get() = SRSettings.bool("ln_drawer", true)
    val glance get() = SRSettings.bool("ln_glance", true)
    val locked get() = SRSettings.bool("ln_locked", false)
    val hidden: Set<String> get() = SRSettings.string("ln_hidden", "").split('\n').filter { it.isNotEmpty() }.toSet()

    fun init(c: Context) {
        if (::ctx.isInitialized) return
        ctx = c.applicationContext
        SRSettings.init(ctx)
        reloadApps()
        // ".bak": where older Androids' AtomicFile keeps the layout while a write is in progress.
        if (file.exists() || File(file.path + ".bak").exists()) {
            val text = runCatching { String(layout.readFully(), Charsets.UTF_8) }.getOrNull()
            val read = ArrayList<Item>()
            val complete = text != null && readItems(text, read)
            if (!complete) { loadFailed = true; keepBad() }
            items.addAll(read)
            // Only when nothing at all could be read: a partly damaged layout keeps what it has.
            if (!complete && read.isEmpty()) defaults()
        } else defaults()
        purgeMissing()
        rescueOrphans()
        if (!drawer) ensureAll()
        la.registerCallback(object : LauncherApps.Callback() {
            override fun onPackageRemoved(p: String, u: UserHandle) = changed(p, u, removed = true)
            override fun onPackageAdded(p: String, u: UserHandle) = changed(p, u, added = true)
            override fun onPackageChanged(p: String, u: UserHandle) = changed(p, u)
            override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = p.forEach { changed(it, u) }
            override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = p.forEach { changed(it, u) }
        }, Handler(Looper.getMainLooper()))
    }

    // ------------------------------------------------------------------------------------------ apps

    fun serial(u: UserHandle) = um.getSerialNumberForUser(u)
    fun userOf(key: String): UserHandle = key.substringAfterLast('#', "").toLongOrNull()?.let { um.getUserForSerialNumber(it) } ?: Process.myUserHandle()
    fun keyOf(c: ComponentName, u: UserHandle) = c.flattenToShortString() + "#" + serial(u)
    fun app(key: String) = byKey[key]

    /**
     * The icon of the app [key], read from Android's current details of it. An update moves an app's files, so the
     * details from before it can only give Android's generic icon; while the app is being updated (not in the
     * list) this gives null, and the old picture stays.
     */
    fun appIcon(key: String, themed: Boolean): android.graphics.drawable.Drawable? {
        val a = byKey[key] ?: return null
        // The icon pack's picture when it has one for the app (work-profile apps keep their badged icon).
        if (a.user == Process.myUserHandle())
            IconPacks.icon(ctx, SRSettings.string("ln_icon_pack", ""), a.component)?.let { return PackIcon(it) }
        return if (themed) a.info.getIcon(0) else a.info.getBadgedIcon(0)
    }

    fun reloadApps() {
        val list = um.userProfiles.flatMap { u ->
            runCatching { la.getActivityList(null, u) }.getOrDefault(emptyList()).map { AppInfo(keyOf(it.componentName, u), it.componentName, u, it.label.toString(), it) }
        }
        setApps(list)
    }

    /** Reads only [pkg]'s entries again (labels of every app take a while to load), the rest stay as they are. */
    private fun reloadPackage(pkg: String, user: UserHandle) {
        val fresh = runCatching { la.getActivityList(pkg, user) }.getOrDefault(emptyList())
            .map { AppInfo(keyOf(it.componentName, user), it.componentName, user, it.label.toString(), it) }
        setApps(apps.filter { !(it.pkg == pkg && it.user == user) } + fresh)
    }

    private fun setApps(list: List<AppInfo>) {
        val col = Collator.getInstance()
        val sorted = list.sortedWith { a, b -> col.compare(a.label, b.label) }
        apps.clear(); apps.addAll(sorted); byKey = sorted.associateBy { it.key }
    }

    private fun changed(pkg: String, user: UserHandle, added: Boolean = false, removed: Boolean = false) {
        Icons.forget(pkg); reloadPackage(pkg, user)
        // The icon pack in use changed: every icon from it is redrawn.
        if (pkg == SRSettings.string("ln_icon_pack", "")) { IconPacks.forget(pkg); Icons.forgetAll() }
        version++
        // Android also reports "removed" in races during an update: only an app that is really gone loses its icons.
        if (removed && !installed(pkg, user)) {
            val s = serial(user).toString()
            items.filter { it.pkg == pkg && (it.type == Item.WIDGET || it.key.substringAfterLast('#') == s) }.forEach {
                if (it.type == Item.WIDGET) host.deleteAppWidgetId(it.widgetId)
                items.remove(it)
            }
            cleanupFolders(); compactPages(); save()
        } else purgeMissing()
        if (!drawer) ensureAll()
        else if (added && SRSettings.bool("ln_add_new", true)) {
            val hid = hidden
            apps.filter { it.pkg == pkg && it.user == user && !onHome(it.key) && it.key !in hid }
                .forEach { placeFree(Item(nextId(), Item.APP, HOME, key = it.key)) }
        }
    }

    /** Whether [pkg] is installed for [user], even if it shows no icon right now (being updated, briefly disabled). */
    private fun installed(pkg: String, user: UserHandle) =
        runCatching { la.getApplicationInfo(pkg, 0, user) != null }.getOrDefault(false)

    /**
     * Icons whose app isn't in the app list. While Android installs an update (Store updating several apps in a row),
     * the app is missing from the list for a moment: its icon stays, and shows again when the update is done.
     * An app whose launcher activity got another name in an update keeps its place under the new name.
     * Only icons of apps that are really uninstalled are dropped (never those of a paused work profile).
     */
    private fun purgeMissing() {
        val quiet = um.userProfiles.filter { runCatching { um.isQuietModeEnabled(it) }.getOrDefault(false) }.map { serial(it).toString() }.toSet()
        var changed = false
        items.filter { it.type == Item.APP && it.key !in byKey && it.key.substringAfterLast('#') !in quiet }.forEach { item ->
            val user = userOf(item.key)
            val renamed = apps.firstOrNull { it.pkg == item.pkg && it.user == user && !onHome(it.key) }
            when {
                renamed != null -> { put(item.copy(key = renamed.key)); changed = true }
                !installed(item.pkg, user) -> { items.remove(item); changed = true }
            }
        }
        if (changed) { cleanupFolders(); compactPages(); save() }
    }

    fun onHome(key: String) = items.any { it.type == Item.APP && it.key == key }

    fun setHidden(key: String, hide: Boolean) {
        val s = hidden.toMutableSet(); if (hide) s.add(key) else s.remove(key)
        SRSettings.set("ln_hidden", s.joinToString("\n"))
        if (!drawer) {
            if (hide) { items.removeAll { it.type == Item.APP && it.key == key }; cleanupFolders(); compactPages(); save() } else ensureAll()
        }
    }

    /** With the app drawer off, every app (except hidden ones) has an icon somewhere. */
    fun ensureAll() {
        val hid = hidden
        var changed = items.removeAll { it.type == Item.APP && it.key in hid }
        val present = items.filter { it.type == Item.APP }.map { it.key }.toSet()
        apps.forEach { a ->
            if (a.key !in present && a.key !in hid) { placeFree(Item(nextId(), Item.APP, HOME, key = a.key), save = false); changed = true }
        }
        if (changed) { cleanupFolders(); compactPages(); save() }
    }

    /** First start: phone, messages, browser and camera in the dock. */
    private fun defaults() {
        val pm = ctx.packageManager
        val me = Process.myUserHandle()
        var i = 0
        listOf(Intent(Intent.ACTION_DIAL), Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)).forEach { intent ->
            val pkg = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: return@forEach
            val a = apps.firstOrNull { it.pkg == pkg && it.user == me } ?: return@forEach
            if (items.none { it.key == a.key }) items.add(Item(nextId(), Item.APP, DOCK, x = i++, key = a.key))
        }
        save()
    }

    fun reset() {
        items.filter { it.type == Item.WIDGET }.forEach { runCatching { host.deleteAppWidgetId(it.widgetId) } }
        items.clear(); defaults()
        if (!drawer) ensureAll()
    }

    // ------------------------------------------------------------------------------------- layout

    fun nextId() = (items.maxOfOrNull { it.id } ?: 0L) + 1
    val pages get() = (items.filter { it.container == HOME }.maxOfOrNull { it.page } ?: 0) + 1
    fun children(folder: Long) = items.filter { it.container == folder }.sortedBy { it.x }
    fun at(page: Int, x: Int, y: Int) = items.firstOrNull { it.container == HOME && it.page == page && x in it.x until it.x + it.w && y in it.y until it.y + it.h }
    fun dockAt(i: Int) = items.firstOrNull { it.container == DOCK && it.x == i }
    fun reserved(page: Int, y: Int) = glance && page == 0 && y == 0

    private fun grid(page: Int, except: Long): Array<BooleanArray> {
        val r = rows; val c = cols
        val g = Array(r) { BooleanArray(c) }
        if (glance && page == 0) g[0].fill(true)
        items.forEach {
            if (it.container == HOME && it.page == page && it.id != except)
                for (yy in it.y until it.y + it.h) for (xx in it.x until it.x + it.w) if (yy in 0 until r && xx in 0 until c) g[yy][xx] = true
        }
        return g
    }

    fun fits(page: Int, x: Int, y: Int, w: Int, h: Int, except: Long): Boolean {
        if (x < 0 || y < 0 || x + w > cols || y + h > rows) return false
        val g = grid(page, except)
        for (yy in y until y + h) for (xx in x until x + w) if (g[yy][xx]) return false
        return true
    }

    private fun freeSpot(page: Int, w: Int, h: Int): Pair<Int, Int>? {
        val g = grid(page, Long.MIN_VALUE)
        for (y in 0..rows - h) for (x in 0..cols - w) {
            var ok = true
            loop@ for (yy in y until y + h) for (xx in x until x + w) if (g[yy][xx]) { ok = false; break@loop }
            if (ok) return x to y
        }
        return null
    }

    /** Puts [item] in the first free place from [start] on, adding pages when needed. */
    fun placeFree(item: Item, start: Int = 0, save: Boolean = true) {
        val w = item.w.coerceIn(1, cols); val h = item.h.coerceIn(1, rows)
        for (p in start until start + 200) {
            val spot = freeSpot(p, w, h) ?: continue
            items.removeAll { it.id == item.id }
            items.add(item.copy(container = HOME, page = p, x = spot.first, y = spot.second, w = w, h = h))
            if (save) save()
            return
        }
    }

    private fun put(item: Item) {
        val i = items.indexOfFirst { it.id == item.id }
        if (i >= 0) items[i] = item else items.add(item)
    }

    fun update(item: Item) { put(item); save() }

    fun remove(item: Item) {
        if (item.type == Item.WIDGET) runCatching { host.deleteAppWidgetId(item.widgetId) }
        if (item.type == Item.FOLDER) items.removeAll { it.container == item.id }
        items.removeAll { it.id == item.id }
        cleanupFolders(); compactPages(); save()
    }

    /** A folder with one app left becomes that app; an empty one goes. */
    /** Icons whose folder no longer exists (an older version could lose them) go back on the home screen. */
    private fun rescueOrphans() {
        val folders = items.filter { it.type == Item.FOLDER }.map { it.id }.toSet()
        val lost = items.filter { it.container != HOME && it.container != DOCK && it.container !in folders }
        if (lost.isEmpty()) return
        lost.forEach { items.remove(it); placeFree(it.copy(container = HOME, page = 0, x = 0, y = 0), save = false) }
        save()
    }

    private fun cleanupFolders() {
        items.filter { it.type == Item.FOLDER }.forEach { f ->
            val kids = children(f.id)
            when (kids.size) {
                0 -> items.removeAll { it.id == f.id }
                1 -> { items.removeAll { it.id == f.id }; put(kids[0].copy(container = f.container, page = f.page, x = f.x, y = f.y)) }
                else -> kids.forEachIndexed { i, k -> if (k.x != i) put(k.copy(x = i)) }
            }
        }
    }

    /** Removes empty pages (the first page always stays). */
    private fun compactPages() {
        val used = items.filter { it.container == HOME && it.page > 0 }.map { it.page }.distinct().sorted()
        val map = used.withIndex().associate { (i, p) -> p to i + 1 }
        items.toList().forEach { if (it.container == HOME && it.page > 0 && map[it.page] != it.page) put(it.copy(page = map.getValue(it.page))) }
    }

    /** After the grid size changes: anything that no longer fits moves to a free place. */
    fun reflow() {
        var changed = false
        items.filter { it.container == DOCK && it.x >= cols }.forEach { items.remove(it); placeFree(it.copy(container = HOME), save = false); changed = true }
        items.filter { it.container == HOME }.sortedWith(compareBy({ it.page }, { it.y }, { it.x })).forEach { old ->
            val it = old.copy(w = old.w.coerceAtMost(cols), h = old.h.coerceAtMost(rows))
            if (!fits(it.page, it.x, it.y, it.w, it.h, it.id)) { items.removeAll { o -> o.id == it.id }; placeFree(it, it.page, save = false); changed = true }
        }
        if (changed) { compactPages(); save() }
    }

    /** Drops a dragged [item] (new when it came from the app drawer) on [t]. False when it can't go there. */
    fun drop(item: Item, t: Target): Boolean {
        if (locked) return false
        val occupant = when (t) { is Target.Cell -> at(t.page, t.x, t.y); is Target.Dock -> dockAt(t.index) }?.takeIf { it.id != item.id }
        when {
            occupant == null -> when (t) {
                is Target.Cell -> {
                    if (!fits(t.page, t.x, t.y, item.w, item.h, item.id)) return false
                    put(item.copy(container = HOME, page = t.page, x = t.x, y = t.y))
                }
                is Target.Dock -> {
                    if (item.type == Item.WIDGET || t.index !in 0 until cols) return false
                    put(item.copy(container = DOCK, page = 0, x = t.index, y = 0))
                }
            }
            occupant.type == Item.FOLDER && item.isIcon ->
                put(item.copy(container = occupant.id, page = 0, x = children(occupant.id).size, y = 0))
            occupant.isIcon && item.isIcon -> {
                // An icon dragged from the drawer already has the next free id (it isn't in items yet), so the
                // folder gets one past it: sharing it, the folder was overwritten and both icons got lost.
                val f = Item(maxOf(nextId(), item.id + 1), Item.FOLDER, occupant.container, occupant.page, occupant.x, occupant.y)
                items.add(f)
                put(occupant.copy(container = f.id, page = 0, x = 0, y = 0))
                put(item.copy(container = f.id, page = 0, x = 1, y = 0))
            }
            else -> return false
        }
        cleanupFolders(); compactPages(); save()
        return true
    }

    fun save() {
        val a = JSONArray(); items.forEach { a.put(it.json()) }
        val bytes = a.toString().toByteArray(Charsets.UTF_8)
        io.execute {
            // A layout that couldn't be read is never written over before a copy of it is kept.
            if (loadFailed && !keepBad()) return@execute
            var out: FileOutputStream? = null
            try {
                val o = layout.startWrite()
                out = o
                o.write(bytes)
                layout.finishWrite(o)
            } catch (e: Exception) {
                out?.let { runCatching { layout.failWrite(it) } }
            }
        }
    }

    /** Copies the unreadable layout file to [badFile] (once: an earlier copy is never replaced). True when the copy is there. */
    @Synchronized
    private fun keepBad(): Boolean = runCatching {
        if (!badFile.exists() && file.exists()) file.copyTo(badFile)
        badFile.exists() || !file.exists()
    }.getOrDefault(false)

    /**
     * The items of a layout file, as many as can be read: a cut-off file still gives the ones before the cut,
     * and one broken item doesn't lose the others. True only when everything was read.
     */
    private fun readItems(text: String, out: MutableList<Item>): Boolean = runCatching {
        var all = true
        val t = JSONTokener(text)
        require(t.nextClean() == '[')
        if (t.nextClean() != ']') {
            t.back()
            while (true) {
                val o = t.nextValue() as JSONObject
                runCatching { Item.from(o) }.onSuccess { out += it }.onFailure { all = false }
                when (t.nextClean()) {
                    ',' -> continue
                    ']' -> break
                    else -> error("not a list")
                }
            }
        }
        all
    }.getOrDefault(false)

    // ------------------------------------------------------------------------------------ widgets

    /** Cells a widget takes, from its own size hints and the current cell size. */
    fun spanFor(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val d = ctx.resources.displayMetrics.density
        var w = ceil(info.minWidth / d / cellDp.first).toInt(); var h = ceil(info.minHeight / d / cellDp.second).toInt()
        if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0 && info.targetCellHeight > 0) { w = info.targetCellWidth; h = info.targetCellHeight }
        return w.coerceIn(1, cols) to h.coerceIn(1, rows)
    }

    fun addWidget(id: Int, info: AppWidgetProviderInfo, page: Int) {
        val (w, h) = spanFor(info)
        placeFree(Item(nextId(), Item.WIDGET, HOME, w = w, h = h, key = info.provider.flattenToShortString(), widgetId = id), page)
    }

    fun widgetInfo(id: Int): AppWidgetProviderInfo? = AppWidgetManager.getInstance(ctx).getAppWidgetInfo(id)

    fun hasWidgets(a: AppInfo) = runCatching { AppWidgetManager.getInstance(ctx).getInstalledProvidersForProfile(a.user).any { it.provider.packageName == a.pkg } }.getOrDefault(false)

    // ---------------------------------------------------------------------------------- shortcuts

    fun canShortcuts() = runCatching { la.hasShortcutHostPermission() }.getOrDefault(false)

    fun shortcutsFor(a: AppInfo): List<ShortcutInfo> = if (!canShortcuts()) emptyList() else runCatching {
        la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(a.pkg).setActivity(a.component)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST), a.user).orEmpty()
            .filter { it.isEnabled }.sortedWith(compareBy({ !it.isDeclaredInManifest }, { it.rank })).take(4)
    }.getOrDefault(emptyList())

    fun pinnedShortcut(item: Item): ShortcutInfo? = runCatching {
        la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(item.pkg).setShortcutIds(listOf(item.shortcutId))
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), userOf(item.key))?.firstOrNull()
    }.getOrNull()

    /** Pins one of an app's shortcuts and puts it on the home screen. */
    fun pinShortcut(s: ShortcutInfo) {
        runCatching {
            val pinned = la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(s.`package`).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), s.userHandle)
                .orEmpty().map { it.id }
            la.pinShortcuts(s.`package`, (pinned + s.id).distinct(), s.userHandle)
        }
        addShortcut(s)
    }

    fun addShortcut(s: ShortcutInfo) =
        placeFree(Item(nextId(), Item.SHORTCUT, HOME, key = "${s.`package`}#${serial(s.userHandle)}", shortcutId = s.id, title = s.shortLabel?.toString() ?: ""))

    fun shortcutIcon(s: ShortcutInfo): Drawable? = runCatching { la.getShortcutIconDrawable(s, ctx.resources.displayMetrics.densityDpi) }.getOrNull()

    // ------------------------------------------------------------------------------------ actions

    fun launch(view: View, item: Item?, app: AppInfo?, bounds: Rect?) {
        val opts = bounds?.let { ActivityOptions.makeScaleUpAnimation(view, it.left, it.top, it.width(), it.height()).toBundle() }
        runCatching {
            when {
                app != null -> la.startMainActivity(app.component, app.user, bounds, opts)
                item?.type == Item.SHORTCUT -> la.startShortcut(item.pkg, item.shortcutId, bounds, opts, userOf(item.key))
            }
        }.onFailure { Toast.makeText(ctx, ctx.getString(R.string.cant_open), Toast.LENGTH_SHORT).show() }
    }

    fun startShortcut(s: ShortcutInfo) = runCatching { la.startShortcut(s, null, null) }

    fun appInfo(a: AppInfo) = runCatching { la.startAppDetailsActivity(a.component, a.user, null, null) }

    fun uninstall(a: AppInfo) = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)).putExtra(Intent.EXTRA_USER, a.user).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun isSystem(a: AppInfo) = (a.info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
}

/** Icon bitmaps, cached by key, size and theme color. */
object Icons {
    /**
     * Bounded (an eighth of the app's memory, in bytes): each icon size or theme color change adds a new set of
     * keys, and old ones drop out least-recently-used first instead of piling up.
     */
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).coerceIn(4L shl 20, Int.MAX_VALUE.toLong()).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    /** Raised whenever an app changes: an icon read before that (maybe mid-update) is shown but not kept. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    fun cached(k: String): ImageBitmap? = cache.get(k)
    fun forgetAll() { generation.incrementAndGet(); cache.evictAll() }
    fun forget(pkg: String) {
        generation.incrementAndGet()
        cache.snapshot().keys.filter { it.startsWith("$pkg/") || it.startsWith("$pkg#") }.forEach { cache.remove(it) }
    }

    /** [themed] is (symbol, background) for themed icons, or null for the app's own colors. */
    fun load(k: String, px: Int, themed: Pair<Int, Int>?, make: () -> Drawable?): ImageBitmap? =
        cache.get(k) ?: generation.get().let { gen -> make()?.let { render(it, px, themed) }?.also { if (generation.get() == gen) cache.put(k, it) } }

    fun render(d: Drawable, px: Int, themed: Pair<Int, Int>?): ImageBitmap {
        var dr = d
        if (themed != null && d is PackIcon) {
            // An icon pack's picture in the themed colors, on the themed background (line packs like Arcticons).
            val fg = d.drawable!!.mutate().apply { setTint(themed.first) }
            dr = AdaptiveIconDrawable(ColorDrawable(themed.second), android.graphics.drawable.InsetDrawable(fg, 0.27f))
        } else if (themed != null && Build.VERSION.SDK_INT >= 33 && d is AdaptiveIconDrawable) {
            d.monochrome?.let { mono -> dr = AdaptiveIconDrawable(ColorDrawable(themed.second), mono.mutate().apply { setTint(themed.first) }) }
        }
        val b = Bitmap.createBitmap(px.coerceAtLeast(1), px.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        dr.setBounds(0, 0, px, px); dr.draw(Canvas(b))
        return b.asImageBitmap()
    }
}
