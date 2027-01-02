package org.sysreplace.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** An icon pack's icon, so themed icons can put it on the themed background in the themed color. */
class PackIcon(d: Drawable) : DrawableWrapper(d)

/**
 * Icon packs: apps such as Arcticons that other launchers use through the ADW / Nova theme intents. Each has an
 * appfilter.xml that maps apps (ComponentInfo{package/activity}) to its drawables; apps it doesn't cover keep
 * their own icon.
 */
object IconPacks {
    /** The intents icon packs answer to; most answer to several. */
    private val ACTIONS = listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.teslacoilsw.launcher.THEME", "com.gau.go.launcherex.theme")

    /** Arcticons: free and open source line icons, on F-Droid. */
    const val ARCTICONS = "com.donnnno.arcticons"

    private class Pack(val pkg: String, val res: Resources, val map: Map<String, String>) {
        private val ids = HashMap<String, Int>()
        fun icon(cn: ComponentName): Drawable? {
            val name = map["${cn.packageName}/${cn.className}"] ?: map[cn.packageName] ?: return null
            val id = ids.getOrPut(name) { res.getIdentifier(name, "drawable", pkg) }
            if (id == 0) return null
            return runCatching { res.getDrawableForDensity(id, res.displayMetrics.densityDpi, null) }.getOrNull()
        }
    }

    @Volatile private var loaded: Pack? = null

    /** Installed icon packs: (package, name), by name. */
    fun installed(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        return ACTIONS.flatMap { a -> runCatching { pm.queryIntentActivities(Intent(a), 0) }.getOrDefault(emptyList()) }
            .map { it.activityInfo.packageName }.distinct()
            .map { it to (runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }.getOrDefault(it)) }
            .sortedBy { it.second.lowercase() }
    }

    /** The icon the pack [pkg] has for [cn], or null (no pack, not installed, or the app isn't in it). */
    fun icon(ctx: Context, pkg: String, cn: ComponentName): Drawable? {
        if (pkg.isEmpty()) return null
        val p = loaded?.takeIf { it.pkg == pkg } ?: load(ctx, pkg)?.also { loaded = it } ?: return null
        return p.icon(cn)
    }

    /** Drops the loaded pack (it was updated or removed). */
    fun forget(pkg: String) { if (loaded?.pkg == pkg) loaded = null }

    private fun load(ctx: Context, pkg: String): Pack? = runCatching {
        val res = ctx.packageManager.getResourcesForApplication(pkg)
        val map = HashMap<String, String>()
        val id = res.getIdentifier("appfilter", "xml", pkg)
        val parser: XmlPullParser = if (id != 0) res.getXml(id) else
            XmlPullParserFactory.newInstance().newPullParser().apply { setInput(res.assets.open("appfilter.xml"), "UTF-8") }
        // <item component="ComponentInfo{com.example/com.example.Main}" drawable="example" />
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && parser.name == "item") {
                val comp = parser.getAttributeValue(null, "component")
                val drawable = parser.getAttributeValue(null, "drawable")
                if (comp != null && !drawable.isNullOrEmpty()) {
                    val c = comp.substringAfter("ComponentInfo{", "").substringBefore("}")
                    if (c.contains('/')) {
                        val (p, cls) = c.split('/', limit = 2)
                        val full = if (cls.startsWith(".")) p + cls else cls
                        map.putIfAbsent("$p/$full", drawable)
                        // Also by package alone, for apps whose main activity changed since the pack was made.
                        map.putIfAbsent(p, drawable)
                    }
                }
            }
            ev = parser.next()
        }
        Pack(pkg, res, map)
    }.getOrNull()

    fun isInstalled(ctx: Context, pkg: String) =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
}
