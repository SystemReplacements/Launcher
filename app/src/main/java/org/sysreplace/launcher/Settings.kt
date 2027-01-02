package org.sysreplace.launcher

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons as MIcons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.sysreplace.common.ActionSetting
import org.sysreplace.common.PrefChoice
import org.sysreplace.common.PrefSwitch
import org.sysreplace.common.ChoiceSetting
import android.net.Uri
import org.sysreplace.common.Release
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SRAppTheme
import org.sysreplace.common.SRSettings
import org.sysreplace.common.SettingsScreen
import org.sysreplace.common.SettingsSection

/** Empty until the first public release; entries start from then on. */
val CHANGELOG = emptyList<Release>()

class SettingsActivity : SRActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app's own light/dark choice can differ from the phone's: the window matches it before the first frame.
        val dark = when (SRSettings.theme) { "dark" -> true; "light" -> false
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (dark) 0xFF121316.toInt() else 0xFFFDFBFF.toInt()))
        Store.init(this)
        setContent { SRAppTheme { LauncherSettings(this) { finish() } } }
    }
}

@Composable
fun LauncherSettings(act: ComponentActivity, onBack: () -> Unit) {
    var hiddenPage by rememberSaveable { mutableStateOf(false) }
    if (hiddenPage) { HiddenApps { hiddenPage = false }; return }
    val ctx = LocalContext.current
    var resumes by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val isDefault = remember(resumes) { isDefaultHome(ctx) }
    val lockOn = remember(resumes) { LockService.instance != null }
    var reset by remember { mutableStateOf(false) }
    val drawer = Store.drawer

    SettingsScreen("Launcher", CHANGELOG, onBack, dataSummary = "Resets your home screen layout, folders, widgets and settings", showBack = false) {
        if (!isDefault) SettingsSection("Home app", "Use Launcher when you press Home") {
            ActionSetting("Set as home app", "Use Launcher when you press Home") { requestDefaultHome(act) }
        }
        SettingsSection("Home screen", "Grid, icon size, app names") {
            PrefChoice("ln_cols", Store.defCols, "Columns", (3..7).map { "$it" to "$it" })
            PrefChoice("ln_rows", Store.defRows, "Rows", (4..8).map { "$it" to "$it" })
            PrefChoice("ln_icon_size", "1.0", "Icon size", listOf("0.8" to "Small", "1.0" to "Medium", "1.2" to "Large"))
            PrefSwitch("ln_labels", true, "Show app names")
            PrefSwitch("ln_glance", true, "Date and next alarm", "At the top of the first page")
            PrefSwitch("ln_locked", false, "Lock layout", "Icons and widgets can't be moved, added or removed")
        }
        SettingsSection("App drawer", "All your apps, hidden apps") {
            PrefSwitch("ln_drawer", true, "App drawer",
                if (drawer) "Swipe up to see all your apps"
                else "Off: every app is on the home screen, and new apps are added there. Swipe up to search")
            if (drawer) {
                PrefChoice("ln_drawer_cols", Store.defCols, "Drawer columns", (4..6).map { "$it" to "$it" })
                PrefSwitch("ln_add_new", true, "Add new apps to home screen")
            }
            val n = Store.hidden.size
            ActionSetting("Hidden apps", if (n == 0) "None" else "$n hidden") { hiddenPage = true }
        }
        SettingsSection("Dock", "Favourite apps and the search bar") {
            PrefSwitch("ln_dock", true, "Dock", "Your favourite apps at the bottom of every page")
            if (SRSettings.bool("ln_dock", true)) PrefSwitch("ln_dock_search", true, "Search bar", "Below the dock")
        }
        SettingsSection("Icons", "Icon pack, themed icons and their color") {
            // Read again whenever the page shows, so a pack installed meanwhile is listed.
            val packs = remember(Store.version) { IconPacks.installed(ctx) }
            val pack = SRSettings.string("ln_icon_pack", "")
            ChoiceSetting("Icon pack", listOf("" to "None: apps' own icons") + packs, if (pack.isNotEmpty() && packs.none { it.first == pack }) "" else pack) {
                SRSettings.set("ln_icon_pack", it)
            }
            if (packs.none { it.first == IconPacks.ARCTICONS })
                ActionSetting("Get Arcticons", "Free, open source line icons for thousands of apps, from F-Droid") {
                    val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${IconPacks.ARCTICONS}"))
                    runCatching { ctx.startActivity(market) }.onFailure {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/${IconPacks.ARCTICONS}/"))) }
                    }
                }
            if (Build.VERSION.SDK_INT >= 33 || pack.isNotEmpty()) {
                PrefSwitch("ln_themed", false, "Themed icons",
                    if (pack.isNotEmpty()) "Icon pack pictures and apps that support it, in one color" else "In one color, for apps that support it")
                if (SRSettings.bool("ln_themed", false))
                    PrefChoice("ln_themed_color", "auto", "Themed icon color", THEMED_COLORS)
            }
        }
        SettingsSection("Gestures", "Swipe down, double tap to lock") {
            PrefSwitch("ln_swipe_down", true, "Swipe down for notifications")
            PrefSwitch("ln_double_tap", false, "Double tap to lock", "Needs Launcher turned on in Accessibility settings")
            if (SRSettings.bool("ln_double_tap", false) && !lockOn)
                ActionSetting("Turn on in Accessibility", "Launcher only uses it to lock the screen and open notifications") {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
        }
        SettingsSection("Layout", "Reset the home screen") {
            ActionSetting("Reset home screen", "Removes the icons, folders and widgets you placed") { reset = true }
        }
    }
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Reset home screen?") },
        text = { Text("Your icons, folders and widgets go back to the start. Apps aren't uninstalled.") },
        confirmButton = { TextButton(onClick = { Store.reset(); reset = false }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HiddenApps(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val hidden = Store.hidden
    val px = with(LocalDensity.current) { 40.dp.roundToPx() }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Hidden apps") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(MIcons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(Store.apps.toList(), key = { it.key }) { a ->
                val checked = a.key in hidden
                Row(Modifier.fillMaxWidth().clickable { Store.setHidden(a.key, !checked) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    rememberIcon(a.key, px) { Store.appIcon(a.key, false) }?.let { Image(it, null, Modifier.size(40.dp)) }
                    Text(a.label, Modifier.weight(1f).padding(start = 16.dp))
                    Checkbox(checked, onCheckedChange = { Store.setHidden(a.key, it) })
                }
            }
        }
    }
}
