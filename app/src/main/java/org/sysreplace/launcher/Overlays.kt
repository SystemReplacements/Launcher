package org.sysreplace.launcher

import android.app.SearchManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.UserManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons as MIcons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sysreplace.common.SRSettings
import kotlin.math.max
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------- app drawer

/**
 * All apps, A to Z, with search at the top. [progress] is 0 (closed) to 1 (open), read only where it's
 * drawn, so the drawer doesn't recompose on every frame of opening and closing; dragging down at the
 * top of the list closes it. [searchOnly] when the drawer is off: only search results show.
 */
@Composable
fun Drawer(progress: () -> Float, screenH: Float, searchOnly: Boolean, wantFocus: Boolean, onFocused: () -> Unit, env: Env, onDelta: (Float) -> Unit, onSettle: (Float) -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var query by rememberSaveable { mutableStateOf("") }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val notFull by remember { derivedStateOf { progress() < 1f } }
    val closed by remember { derivedStateOf { progress() == 0f } }
    LaunchedEffect(notFull) { if (notFull) focusManager.clearFocus(force = true) }
    LaunchedEffect(closed) { if (closed) query = "" }
    val focus = remember { FocusRequester() }
    LaunchedEffect(wantFocus) { if (wantFocus) { runCatching { focus.requestFocus() }; onFocused() } }
    val hidden = Store.hidden
    val results = remember(query, Store.apps.toList(), hidden) {
        val q = searchKey(query)
        Store.apps.filter { it.key !in hidden && matchesKey(it.label, q) }
    }
    val cols = SRSettings.string("ln_drawer_cols", Store.defCols).toIntOrNull() ?: 5
    val onSurface = MaterialTheme.colorScheme.onSurface

    val conn = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (progress() < 1f && available.y < 0 && source == NestedScrollSource.UserInput) { onDelta(available.y); Offset(0f, available.y) } else Offset.Zero
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y > 0 && source == NestedScrollSource.UserInput) { onDelta(available.y); Offset(0f, available.y) } else Offset.Zero
            override suspend fun onPreFling(available: Velocity): Velocity =
                if (progress() < 1f) { onSettle(available.y); available } else Velocity.Zero
        }
    }

    Surface(
        Modifier.fillMaxSize().graphicsLayer { val p = progress(); translationY = (1f - p) * screenH; alpha = if (p <= 0f) 0f else 1f },
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
        // The see-through color isn't one Compose knows, so it would fall back to black text in dark mode.
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.systemBarsPadding().imePadding()) {
            Box(Modifier.fillMaxWidth().draggable(rememberDraggableState { onDelta(it) }, Orientation.Vertical, onDragStopped = { onSettle(it) })
                .padding(horizontal = 16.dp, vertical = 10.dp)) {
                TextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search apps") },
                    leadingIcon = { Icon(MIcons.Outlined.Search, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(MIcons.Outlined.Close, "Clear") } },
                    shape = CircleShape,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { results.firstOrNull()?.let { Store.launch(view, null, it, null) } }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            if (searchOnly && query.isBlank()) {
                Text("Type to find an app", Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.weight(1f).fillMaxWidth().draggable(rememberDraggableState { onDelta(it) }, Orientation.Vertical, onDragStopped = { onSettle(it) }))
            } else {
                val grid = rememberLazyGridState()
                Box(Modifier.weight(1f)) {
                    LazyVerticalGrid(GridCells.Fixed(cols), state = grid, modifier = Modifier.fillMaxSize().nestedScroll(conn),
                        contentPadding = PaddingValues(start = 6.dp, end = if (query.isBlank()) 26.dp else 6.dp, bottom = 16.dp)) {
                        items(results, key = { it.key }) { a -> IconView(null, a, onSurface, env, Source.DRAWER, showLabel = true) }
                        if (query.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).clickable {
                                val web = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { ctx.startActivity(web) }
                            }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(MIcons.Outlined.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Search the web for \u201C$query\u201D", Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                    if (query.isBlank() && results.size > 20) FastScroller(results, grid, cols, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

/** Letters down the side of the drawer: touch or slide to jump. */
@Composable
private fun FastScroller(apps: List<AppInfo>, grid: androidx.compose.foundation.lazy.grid.LazyGridState, cols: Int, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val letters = remember(apps) {
        apps.mapIndexed { i, a -> (a.label.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() } ?: '#') to i }
            .distinctBy { it.first }
    }
    var active by remember { mutableStateOf<Char?>(null) }
    fun pick(y: Float, h: Float) {
        val i = ((y / h) * letters.size).toInt().coerceIn(0, letters.size - 1)
        val (c, idx) = letters[i]
        if (c != active) { active = c; scope.launch { grid.scrollToItem(idx / cols * cols) } }
    }
    Column(
        modifier.fillMaxHeight().width(24.dp).padding(vertical = 8.dp)
            .pointerInput(letters) {
                detectVerticalDragGestures(onDragStart = { pick(it.y, size.height.toFloat()) }, onDragEnd = { active = null },
                    onDragCancel = { active = null }) { c, _ -> pick(c.position.y, size.height.toFloat()) }
            }
            .pointerInput(letters) { detectTapGestures { pick(it.y, size.height.toFloat()); active = null } },
        verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        letters.forEach { (c, _) ->
            Text(c.toString(), fontSize = 11.sp, fontWeight = if (c == active) FontWeight.Bold else FontWeight.Medium,
                color = if (c == active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ------------------------------------------------------------------------------------------- folders

@Composable
fun FolderOverlay(folder: Item, env: Env, onClose: () -> Unit, onRename: () -> Unit) {
    val kids = Store.children(folder.id)
    val hiding = env.drag.active && env.drag.source == Source.FOLDER
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (hiding) 0f else 1f }.background(Color.Black.copy(alpha = 0.35f))
        .pointerInput(Unit) { detectTapGestures { onClose() } }, contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(0.88f).pointerInput(Unit) { detectTapGestures { } }) {
            Column(Modifier.padding(vertical = 16.dp, horizontal = 8.dp)) {
                Text(folder.title.ifEmpty { "Folder" }, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = !Store.locked) { onRename() }.padding(horizontal = 12.dp, vertical = 8.dp))
                Spacer(Modifier.height(8.dp))
                kids.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { k -> Box(Modifier.weight(1f)) { ItemView(k, MaterialTheme.colorScheme.onSurface, env, Source.FOLDER, showLabel = true) } }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

// --------------------------------------------------------------------------------------------- menus

/** Puts a popup above [r] (or below when there's no room), inside the screen. */
private class AnchorProvider(val r: Rect, val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (r.center.x - popupContentSize.width / 2f).roundToInt().coerceIn(0, max(0, windowSize.width - popupContentSize.width))
        val above = r.top - popupContentSize.height - gap
        val y = if (above > 0) above else r.bottom + gap
        return IntOffset(x, y.roundToInt().coerceIn(0, max(0, windowSize.height - popupContentSize.height)))
    }
}

@Composable
private fun MenuCard(anchor: Rect, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    Popup(popupPositionProvider = remember(anchor) { AnchorProvider(anchor, gap) }, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 8.dp, tonalElevation = 2.dp,
            modifier = Modifier.width(248.dp)) {
            Column(Modifier.padding(vertical = 6.dp)) { content() }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector?, text: String, bitmap: ImageBitmap? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 8.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                bitmap != null -> Image(bitmap, null, Modifier.fillMaxSize())
                icon != null -> Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(text, Modifier.weight(1f).padding(start = 14.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        trailing?.invoke()
    }
}

/** Long press on an icon or widget: the app's shortcuts, then what can be done with it. */
@Composable
fun ItemMenu(m: Menu, onDismiss: () -> Unit, onRename: (Item) -> Unit, onWidgets: (AppInfo) -> Unit) {
    val item = m.item
    val app = m.app ?: item?.takeIf { it.type == Item.APP }?.let { Store.app(it.key) }
    // Asking Android for these is slow (it talks to other processes): the menu shows at once and they fill in.
    val shortcuts by produceState(emptyList<ShortcutInfo>(), app?.key) {
        value = app?.let { a -> withContext(Dispatchers.IO) { Store.shortcutsFor(a) } } ?: emptyList()
    }
    val hasWidgets by produceState(false, app?.key) {
        value = app?.let { a -> withContext(Dispatchers.IO) { Store.hasWidgets(a) } } ?: false
    }
    val px = with(LocalDensity.current) { 24.dp.roundToPx() }
    val locked = Store.locked
    MenuCard(m.bounds, onDismiss) {
        shortcuts.forEach { s ->
            val bmp = rememberShortcutBitmap(s, px)
            MenuRow(null, s.shortLabel?.toString() ?: "", bitmap = bmp, trailing = if (locked) null else ({
                IconButton(onClick = { Store.pinShortcut(s); onDismiss() }) { Icon(MIcons.Outlined.PushPin, "Add to home screen", Modifier.size(20.dp)) }
            })) { Store.startShortcut(s); onDismiss() }
        }
        if (shortcuts.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 4.dp))
        if (app != null) MenuRow(MIcons.Outlined.Info, "App info") { Store.appInfo(app); onDismiss() }
        if (app != null && hasWidgets && !locked) MenuRow(MIcons.Outlined.Widgets, "Widgets") { onDismiss(); onWidgets(app) }
        if (m.source == Source.DRAWER && app != null && Store.drawer && !locked)
            MenuRow(MIcons.Outlined.AddToHomeScreen, "Add to home screen") { Store.placeFree(Item(Store.nextId(), Item.APP, HOME, key = app.key)); onDismiss() }
        if (item != null && item.type != Item.WIDGET && !locked) MenuRow(MIcons.Outlined.Edit, "Rename") { onDismiss(); onRename(item) }
        if (item != null && !locked && (item.type != Item.APP || Store.drawer))
            MenuRow(MIcons.Outlined.RemoveCircleOutline, "Remove") { Store.remove(item); onDismiss() }
        if (app != null && (m.source == Source.DRAWER || !Store.drawer))
            MenuRow(MIcons.Outlined.VisibilityOff, "Hide app") { Store.setHidden(app.key, true); onDismiss() }
        if (app != null && !Store.isSystem(app)) MenuRow(MIcons.Outlined.Delete, "Uninstall") { Store.uninstall(app); onDismiss() }
    }
}

@Composable
private fun rememberShortcutBitmap(s: ShortcutInfo, px: Int): ImageBitmap? =
    rememberIcon("${s.`package`}#${s.userHandle.hashCode()}:menu:${s.id}", px) { Store.shortcutIcon(s) }

/** Long press on an empty part of the home screen. */
@Composable
fun HomeMenu(at: Offset, onDismiss: () -> Unit, onWidgets: () -> Unit) {
    val ctx = LocalContext.current
    MenuCard(Rect(at, at), onDismiss) {
        MenuRow(MIcons.Outlined.Wallpaper, "Wallpaper") {
            onDismiss(); runCatching {
                // The phone's wallpaper apps, plus a picture from any file manager or gallery.
                val chooser = Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper")
                    .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(Intent(ctx, WallpaperPickActivity::class.java)))
                ctx.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        if (!Store.locked) MenuRow(MIcons.Outlined.Widgets, "Widgets") { onDismiss(); onWidgets() }
        MenuRow(MIcons.Outlined.Settings, "Home settings") { onDismiss(); ctx.startActivity(Intent(ctx, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

@Composable
fun RenameDialog(item: Item, onDone: () -> Unit) {
    val current = item.title.ifEmpty { if (item.type == Item.FOLDER) "" else Store.app(item.key)?.label ?: "" }
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (item.type == Item.FOLDER) "Folder name" else "Rename") },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { Store.update(item.copy(title = text.trim())); onDone() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------------------------ widget picker

/** All widgets (or one app's), grouped by app. */
@Composable
fun WidgetPicker(onlyPkg: String?, onPick: (AppWidgetProviderInfo) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val groups by produceState<List<Triple<String, String, List<AppWidgetProviderInfo>>>?>(null, onlyPkg) {
        value = withContext(Dispatchers.IO) {
            val awm = AppWidgetManager.getInstance(ctx); val pm = ctx.packageManager
            ctx.getSystemService(UserManager::class.java).userProfiles.flatMap { awm.getInstalledProvidersForProfile(it) }
                .filter { onlyPkg == null || it.provider.packageName == onlyPkg }
                .groupBy { it.provider.packageName }
                .map { (pkg, list) -> Triple(pkg, runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg), list) }
                .sortedBy { it.second.lowercase() }
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(MIcons.AutoMirrored.Outlined.ArrowBack, "Back") }
                Text("Widgets", style = MaterialTheme.typography.titleLarge)
            }
            val g = groups
            if (g != null && g.isEmpty()) Text("No widgets", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                g?.forEach { (pkg, label, list) ->
                    item(key = "h$pkg") {
                        Text(label, Modifier.padding(start = 20.dp, top = 20.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    items(list, key = { it.provider.flattenToString() + it.profile.hashCode() }) { info -> WidgetRow(info) { onPick(info) } }
                }
            }
        }
    }
}

@Composable
private fun WidgetRow(info: AppWidgetProviderInfo, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val maxPx = with(density) { 96.dp.roundToPx() }
    val preview by produceState<ImageBitmap?>(null, info) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val d = info.loadPreviewImage(ctx, 0) ?: info.loadIcon(ctx, 0) ?: return@runCatching null
                val w = d.intrinsicWidth.takeIf { it > 0 } ?: maxPx; val h = d.intrinsicHeight.takeIf { it > 0 } ?: maxPx
                val s = minOf(maxPx.toFloat() / w, maxPx.toFloat() / h, 1f)
                val bw = (w * s).toInt().coerceAtLeast(1); val bh = (h * s).toInt().coerceAtLeast(1)
                val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, bw, bh); d.draw(Canvas(b)); b.asImageBitmap()
            }.getOrNull()
        }
    }
    val (w, h) = remember(info) { Store.spanFor(info) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(96.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            preview?.let { Image(it, null) }
        }
        Column(Modifier.padding(start = 16.dp)) {
            Text(info.loadLabel(ctx.packageManager) ?: "", style = MaterialTheme.typography.bodyLarge)
            Text("$w × $h", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
