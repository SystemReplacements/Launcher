package org.sysreplace.launcher

import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.graphics.Color.TRANSPARENT
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract
import android.text.format.DateFormat
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons as MIcons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SRSettings
import org.sysreplace.common.appScheme
import org.sysreplace.common.isAppDark
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** A press of Home: [full] when already on the home screen (then it also goes back to the first page). */
data class HomeEvent(val n: Int, val full: Boolean)

class HomeActivity : SRActivity() {
    var homeEvent by mutableStateOf(HomeEvent(0, false))
    private var stopped = false
    private var pendingId = -1
    private var pendingInfo: AppWidgetProviderInfo? = null
    private var pendingPage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        onBackPressedDispatcher.addCallback(this) { }   // Back never leaves the home screen
        setContent {
            val dark = isAppDark()
            val ctx = LocalContext.current
            MaterialTheme(colorScheme = remember(dark) { appScheme(ctx, dark) }) { HomeScreen(this) }
        }
    }

    override fun onStart() { super.onStart(); runCatching { Store.host.startListening() } }
    override fun onStop() { super.onStop(); stopped = true; runCatching { Store.host.stopListening() } }
    override fun onResume() { super.onResume(); stopped = false; fitWallpaper(this) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN) homeEvent = HomeEvent(homeEvent.n + 1, !stopped)
    }

    // Adding a widget: bind it (Android may ask the user), let it configure itself, then place it.
    fun addWidget(info: AppWidgetProviderInfo, page: Int) {
        val id = Store.host.allocateAppWidgetId()
        pendingId = id; pendingInfo = info; pendingPage = page
        val ok = runCatching { AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null) }.getOrDefault(false)
        if (ok) configureWidget() else runCatching {
            @Suppress("DEPRECATION") startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile), REQ_BIND)
        }.onFailure { cancelWidget() }
    }

    private fun configureWidget() {
        val info = pendingInfo ?: return
        if (info.configure != null) runCatching { Store.host.startAppWidgetConfigureActivityForResult(this, pendingId, 0, REQ_CONFIG, null) }
            .onFailure { placeWidget() }
        else placeWidget()
    }

    private fun placeWidget() { pendingInfo?.let { Store.addWidget(pendingId, it, pendingPage) }; pendingInfo = null; pendingId = -1 }
    private fun cancelWidget() { if (pendingId >= 0) runCatching { Store.host.deleteAppWidgetId(pendingId) }; pendingInfo = null; pendingId = -1 }

    @Deprecated("Widget binding and configuration still report here")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK) configureWidget() else cancelWidget()
            REQ_CONFIG -> if (resultCode == RESULT_OK) placeWidget() else cancelWidget()
        }
    }

    companion object { const val REQ_BIND = 11; const val REQ_CONFIG = 12 }
}

// ------------------------------------------------------------------------------------------- dragging

enum class Source { HOME, DRAWER, FOLDER }

/** An icon being dragged: where the finger is and where it would land. */
class DragState {
    var item by mutableStateOf<Item?>(null)
    var source by mutableStateOf(Source.HOME)
    var pos by mutableStateOf(Offset.Zero)
    var icon by mutableStateOf<ImageBitmap?>(null)
    var sizePx by mutableFloatStateOf(0f)
    var target by mutableStateOf<Target?>(null)
    var edge by mutableIntStateOf(0)
    var locate: (Offset) -> Target? = { null }
    var onEnd: (Source) -> Unit = {}
    val active get() = item != null

    fun start(i: Item, s: Source, p: Offset, ic: ImageBitmap?, px: Float) { source = s; icon = ic; sizePx = px; pos = p; item = i; target = locate(p) }
    fun move(p: Offset) { pos = p; target = locate(p) }
    fun end(drop: Boolean) {
        val i = item; val t = target; val s = source
        if (drop && i != null && t != null) Store.drop(i, t)
        item = null; target = null; edge = 0; icon = null; source = Source.HOME
        onEnd(s)
    }
}

/** A long-pressed icon or widget: its menu shows next to [bounds]. */
data class Menu(val item: Item?, val app: AppInfo?, val bounds: Rect, val source: Source)

/** What icons need from the home screen. */
class Env(val drag: DragState, val showMenu: (Menu?) -> Unit, val openFolder: (Long) -> Unit)

/** Tap, long press, and drag after a long press (the menu shows on the long press; moving starts the drag). */
fun Modifier.iconGestures(
    canDrag: Boolean, onTap: () -> Unit, onLong: () -> Unit,
    onDragStart: (Offset) -> Unit, onDrag: (Offset) -> Unit, onDragEnd: (Boolean) -> Unit,
): Modifier = pointerInput(canDrag) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val slop = viewConfiguration.touchSlop
        when (withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitTap(down, slop) } ?: LONG) {
            TAP -> onTap()
            LONG -> {
                onLong()
                var dragging = false
                var start: Offset? = null
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (start == null) start = c.position
                    if (c.changedToUp()) { if (dragging) onDragEnd(true); return@awaitEachGesture }
                    if (!dragging && canDrag && (c.position - start).getDistance() > slop) { dragging = true; onDragStart(c.position) }
                    if (dragging) onDrag(c.position)
                    c.consume()
                }
                if (dragging) onDragEnd(false)
            }
        }
    }
}

private const val CANCEL = 0
private const val TAP = 1
private const val LONG = 2

private suspend fun AwaitPointerEventScope.waitTap(down: PointerInputChange, slop: Float): Int {
    while (true) {
        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return CANCEL
        if (c.changedToUp()) return if (c.isConsumed) CANCEL else TAP
        if (c.isConsumed || (c.position - down.position).getDistance() > slop) return CANCEL
    }
}

// --------------------------------------------------------------------------------------- home screen

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(act: HomeActivity) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val cols = Store.cols; val rows = Store.rows
    val drawerOn = Store.drawer
    val showDock = SRSettings.bool("ln_dock", true)
    val dockSearch = SRSettings.bool("ln_dock_search", true)
    val dark = isAppDark()

    var resumes by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val darkText = remember(resumes) { wallpaperWantsDarkText(ctx) }
    val onWallpaper = if (darkText) Color(0xFF1B1B1F) else Color.White

    val drag = remember { DragState() }
    val pageCount = Store.pages + if (drag.active) 1 else 0
    val pager = rememberPagerState { pageCount }
    val drawer = remember { Animatable(0f) }
    var screenH by remember { mutableFloatStateOf(2000f) }
    var searchOnly by remember { mutableStateOf(false) }
    var wantFocus by remember { mutableStateOf(false) }
    var folderOpen by remember { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf<Menu?>(null) }
    var homeMenu by remember { mutableStateOf<Offset?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }   // "" = all widgets, else one app's package
    var rename by remember { mutableStateOf<Item?>(null) }
    var gridBounds by remember { mutableStateOf(Rect.Zero) }
    var dockBounds by remember { mutableStateOf(Rect.Zero) }

    LaunchedEffect(cols, rows, Store.glance) { Store.reflow() }
    LaunchedEffect(drawerOn) { if (!drawerOn) Store.ensureAll() }

    // Undispatched, so drag steps and the final animation run in order (a late step would cancel it).
    fun settle(v: Float) = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        val open = v < -500f || (v <= 500f && drawer.value > 0.2f)
        if (!open) keyboard?.hide()
        drawer.animateTo(if (open) 1f else 0f, spring(dampingRatio = 1f, stiffness = 500f))
    }
    fun moveDrawer(dy: Float) = scope.launch(start = CoroutineStart.UNDISPATCHED) { drawer.snapTo((drawer.value - dy / screenH).coerceIn(0f, 1f)) }
    fun openDrawer(search: Boolean) {
        searchOnly = !drawerOn; wantFocus = search
        scope.launch { drawer.animateTo(1f, spring(dampingRatio = 1f, stiffness = 500f)) }
    }
    fun closeAll() {
        menu = null; homeMenu = null; picker = null; folderOpen = null; keyboard?.hide()
        scope.launch { drawer.animateTo(0f, spring(dampingRatio = 1f, stiffness = 500f)) }
    }
    LaunchedEffect(act.homeEvent) {
        if (act.homeEvent.n == 0) return@LaunchedEffect
        val wasOpen = drawer.value > 0f || folderOpen != null || picker != null
        closeAll()
        if (act.homeEvent.full && !wasOpen && pager.currentPage != 0) pager.animateScrollToPage(0)
    }
    // Read through derivedStateOf: the home screen recomposes when these flip, not on every frame of the drawer.
    val drawerShown by remember { derivedStateOf { drawer.value > 0f } }
    val drawerMostly by remember { derivedStateOf { drawer.value > 0.5f } }
    BackHandler(drawerShown || folderOpen != null || picker != null || menu != null || homeMenu != null) { closeAll() }

    // Status bar icons: by the wallpaper on the home screen, by the theme over the drawer.
    val darkIcons = if (drawerMostly || picker != null) !dark else darkText
    LaunchedEffect(darkIcons) {
        val style = if (darkIcons) SystemBarStyle.light(TRANSPARENT, TRANSPARENT) else SystemBarStyle.dark(TRANSPARENT)
        act.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    drag.locate = { pos ->
        val edgePx = with(density) { 28.dp.toPx() }
        drag.edge = when {
            !gridBounds.contains(pos) -> 0
            pos.x < gridBounds.left + edgePx -> -1
            pos.x > gridBounds.right - edgePx -> 1
            else -> 0
        }
        when {
            showDock && dockBounds.contains(pos) -> Target.Dock(((pos.x - dockBounds.left) / (dockBounds.width / cols)).toInt().coerceIn(0, cols - 1))
            gridBounds.contains(pos) -> Target.Cell(pager.currentPage,
                ((pos.x - gridBounds.left) / (gridBounds.width / cols)).toInt().coerceIn(0, cols - 1),
                ((pos.y - gridBounds.top) / (gridBounds.height / rows)).toInt().coerceIn(0, rows - 1))
            else -> null
        }
    }
    drag.onEnd = { s -> if (s == Source.FOLDER) folderOpen = null }
    // Dragging from the drawer: it slides away so the icon can be dropped on the home screen.
    LaunchedEffect(drag.active) { if (drag.active && drag.source == Source.DRAWER) { keyboard?.hide(); drawer.animateTo(0f) } }
    // Holding a dragged icon at the screen edge turns the page.
    LaunchedEffect(drag.edge, drag.active) {
        if (!drag.active || drag.edge == 0) return@LaunchedEffect
        while (true) {
            delay(650)
            val t = (pager.currentPage + drag.edge).coerceIn(0, pager.pageCount - 1)
            if (t != pager.currentPage) pager.animateScrollToPage(t)
        }
    }

    val env = remember { Env(drag, showMenu = { menu = it }, openFolder = { folderOpen = it }) }
    var swipe by remember { mutableFloatStateOf(0f) }
    val swipeState = rememberDraggableState { dy ->
        swipe += dy
        if (drawer.value > 0f || (swipe < 0f && Store.drawer)) moveDrawer(dy)
    }

    Box(Modifier.fillMaxSize().onSizeChanged { screenH = it.height.toFloat() }) {
        Column(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = 1f - drawer.value; val s = 1f - drawer.value * 0.06f; scaleX = s; scaleY = s }
                .systemBarsPadding()
                .draggable(swipeState, Orientation.Vertical, enabled = !drag.active,
                    onDragStarted = { swipe = 0f; searchOnly = !drawerOn },
                    onDragStopped = { v ->
                        if (drawer.value > 0f || (swipe < 0f && drawerOn)) settle(v)
                        else if (swipe > with(density) { 56.dp.toPx() } && SRSettings.bool("ln_swipe_down", true)) LockService.notifications(ctx)
                    })
        ) {
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { gridBounds = it.boundsInRoot() },
                userScrollEnabled = !drag.active, beyondViewportPageCount = 1, key = { it }) { page ->
                PageGrid(page, cols, rows, onWallpaper, env,
                    onDoubleTap = { if (SRSettings.bool("ln_double_tap", false)) LockService.lock(ctx) },
                    onLongPress = { homeMenu = gridBounds.topLeft + it })
            }
            PageDots(pageCount, pager.currentPage, onWallpaper)
            if (showDock) Row(Modifier.fillMaxWidth().onGloballyPositioned { dockBounds = it.boundsInRoot() }) {
                for (i in 0 until cols) Box(Modifier.weight(1f).height(iconSize() + 20.dp), contentAlignment = Alignment.Center) {
                    val t = drag.target
                    if (drag.active && t is Target.Dock && t.index == i) DropOutline(onWallpaper)
                    Store.dockAt(i)?.let { key(it.id) { ItemView(it, onWallpaper, env, Source.HOME, showLabel = false) } }
                }
            }
            if (showDock && dockSearch) { if (pixelStyle()) PixelSearchBar { openDrawer(true) } else SearchPill { openDrawer(true) } }
            Spacer(Modifier.height(6.dp))
        }

        // Always there (off screen when closed), so opening it doesn't have to build it first.
        Drawer({ drawer.value }, screenH, searchOnly, wantFocus, { wantFocus = false }, env, onDelta = ::moveDrawer, onSettle = { settle(it) })

        folderOpen?.let { id ->
            val f = Store.items.firstOrNull { it.id == id }
            if (f == null) LaunchedEffect(id) { folderOpen = null }
            else FolderOverlay(f, env, onClose = { folderOpen = null }, onRename = { rename = f })
        }

        picker?.let { only ->
            WidgetPicker(only.ifEmpty { null }, onPick = { info -> picker = null; act.addWidget(info, pager.currentPage) }, onClose = { picker = null })
        }

        menu?.let { m ->
            ItemMenu(m, onDismiss = { menu = null }, onRename = { rename = it }, onWidgets = { picker = it.pkg })
        }
        homeMenu?.let { p ->
            HomeMenu(p, onDismiss = { homeMenu = null }, onWidgets = { picker = "" })
        }
        rename?.let { item -> RenameDialog(item) { rename = null } }

        // The dragged icon follows the finger.
        if (drag.active) {
            val px = drag.sizePx
            Box(Modifier.offset { IntOffset((drag.pos.x - px / 2).roundToInt(), (drag.pos.y - px * 0.75f).roundToInt()) }
                .size(with(density) { px.toDp() }).graphicsLayer { scaleX = 1.12f; scaleY = 1.12f; alpha = 0.95f }) {
                drag.icon?.let { Image(it, null, Modifier.fillMaxSize()) }
                    ?: Box(Modifier.fillMaxSize().clip(RoundedCornerShape(30)).background(MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        }
    }
}

@Composable
private fun PageGrid(page: Int, cols: Int, rows: Int, color: Color, env: Env, onDoubleTap: () -> Unit, onLongPress: (Offset) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cw = maxWidth / cols; val ch = maxHeight / rows
        SideEffect { Store.cellDp = cw.value to ch.value }
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleTap() }, onLongPress = { onLongPress(it) }) })
        if (page == 0 && Store.glance) Glance(Modifier.width(maxWidth).height(ch), color)
        val t = env.drag.target
        if (env.drag.active && t is Target.Cell && t.page == page)
            Box(Modifier.offset(cw * t.x, ch * t.y).size(cw, ch)) { DropOutline(color) }
        Store.items.filter { it.container == HOME && it.page == page }.forEach { item ->
            key(item.id) {
                Box(Modifier.offset(cw * item.x, ch * item.y).size(cw * item.w, ch * item.h), contentAlignment = Alignment.Center) {
                    ItemView(item, color, env, Source.HOME, fill = true)
                }
            }
        }
    }
}

/** Where a dragged icon will land: the size of an icon with its name, centred in the cell. */
@Composable
private fun DropOutline(color: Color) = BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    val s = iconSize()
    Box(Modifier.size(minOf(maxWidth, s + 36.dp), minOf(maxHeight, s + if (SRSettings.bool("ln_labels", true)) 40.dp else 20.dp))
        .padding(4.dp).border(2.dp, color.copy(alpha = 0.7f), RoundedCornerShape(18.dp)))
}

@Composable
private fun PageDots(count: Int, current: Int, color: Color) {
    Row(Modifier.fillMaxWidth().height(20.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (count > 1) repeat(count) { i ->
            Box(Modifier.padding(horizontal = 3.dp).size(if (i == current) 7.dp else 6.dp).clip(CircleShape)
                .background(color.copy(alpha = if (i == current) 0.95f else 0.4f)))
        }
    }
}

@Composable
private fun SearchPill(onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp).height(50.dp)) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MIcons.Outlined.Search, null, tint = MaterialTheme.colorScheme.primary)
            Text("Search apps", Modifier.padding(start = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/**
 * The Pixel 8 style search bar: a rounder, taller pill in the wallpaper's tint, a search mark on the left and a voice
 * button on the right (when the phone has a voice assistant). No hint text, like the Pixel's.
 */
@Composable
private fun PixelSearchBar(onClick: () -> Unit) {
    val ctx = LocalContext.current
    val voice = remember { Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    val hasVoice = remember { ctx.packageManager.resolveActivity(voice, 0) != null }
    val c = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = c.surfaceContainerHighest.copy(alpha = 0.96f),
        modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 8.dp).height(54.dp)) {
        Row(Modifier.padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MIcons.Outlined.Search, "Search", Modifier.size(26.dp), tint = c.primary)
            Spacer(Modifier.weight(1f))
            if (hasVoice) IconButton(onClick = { runCatching { ctx.startActivity(voice) } }) {
                Icon(MIcons.Outlined.Mic, "Voice search", tint = c.onSurfaceVariant)
            }
        }
    }
}

/** Date (opens the calendar) and the next alarm (opens the clock), at the top of the first page. */
@Composable
private fun Glance(modifier: Modifier, color: Color) {
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(60_000 - now % 60_000 + 50) } }
    val pixel = pixelStyle()
    // Pixel style: the short "Thu, Dec 31" date, a little smaller, further in from the edge.
    val date = remember(now, pixel) { DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), if (pixel) "EEEMMMd" else "EEEEMMMMd"), now).toString() }
    val alarm = remember(now) { ctx.getSystemService(AlarmManager::class.java).nextAlarmClock }
    val style = textOn(color)
    Column(modifier.padding(horizontal = if (pixel) 28.dp else 22.dp), verticalArrangement = Arrangement.Center) {
        Text(date.replaceFirstChar { it.titlecase() }, color = color, style = style.copy(fontSize = if (pixel) 22.sp else 26.sp),
            modifier = Modifier.clickable {
                runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(now.toString()).build())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            })
        alarm?.let { a ->
            val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), if (DateFormat.is24HourFormat(ctx)) "EEEHm" else "EEEhma")
            Row(Modifier.padding(top = 4.dp).clickable { runCatching { a.showIntent?.send() } }, verticalAlignment = Alignment.CenterVertically) {
                Icon(MIcons.Outlined.Alarm, null, Modifier.size(16.dp), tint = color)
                Text(DateFormat.format(pattern, Date(a.triggerTime)).toString(), Modifier.padding(start = 6.dp), color = color, style = style.copy(fontSize = 14.sp))
            }
        }
    }
}

/** Text on the wallpaper gets a soft shadow when it's white. */
@Composable
fun textOn(color: Color): TextStyle = MaterialTheme.typography.bodySmall.copy(
    shadow = if (color == Color.White) Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 1.5f), 6f) else null)

@Composable
fun iconSize(): Dp {
    // 52 dp on phones; the bigger cells of a tablet get bigger icons, with room left for the name.
    val (cw, ch) = Store.cellDp
    val base = minOf(cw * 0.55f, ch - 30f).coerceIn(52f, 96f)
    return base.dp * (SRSettings.string("ln_icon_size", "1.0").toFloatOrNull() ?: 1f)
}

/** (symbol, background) colors for themed icons, or null when they're off. */
@Composable
fun themedColors(): Pair<Int, Int>? =
    if (Build.VERSION.SDK_INT >= 33 && SRSettings.bool("ln_themed", false))
        MaterialTheme.colorScheme.onPrimaryContainer.toArgb() to MaterialTheme.colorScheme.primaryContainer.toArgb()
    else null

/** The home screen's look: "sr" (System Replacements) or "pixel" (Pixel 8 style). */
fun pixelStyle() = SRSettings.string("ln_style", "sr") == "pixel"

@Composable
fun rememberIcon(key: String, px: Int, make: () -> android.graphics.drawable.Drawable?): ImageBitmap? {
    val themed = themedColors()
    val round = pixelStyle()
    val k = "$key|$px|${themed?.first}|$round"
    return produceState(Icons.cached(k), k, Store.version) {
        // Null while the app is being updated: the old picture stays until the new one loads.
        value = withContext(Dispatchers.IO) { runCatching { Icons.load(k, px, themed, round, make) }.getOrNull() } ?: value
    }.value
}

// ------------------------------------------------------------------------------------------- items

@Composable
fun ItemView(item: Item, labelColor: Color, env: Env, source: Source, showLabel: Boolean = SRSettings.bool("ln_labels", true), fill: Boolean = false) {
    if (item.type == Item.WIDGET) WidgetCell(item, env)
    else IconView(item, if (item.type == Item.APP) Store.app(item.key) else null, labelColor, env, source, showLabel, fill)
}

/** An app, shortcut or folder icon with its name. [item] is null for apps in the drawer. */
@Composable
fun IconView(item: Item?, app: AppInfo?, labelColor: Color, env: Env, source: Source, showLabel: Boolean, fill: Boolean = false) {
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val size = iconSize()
    val density = LocalDensity.current
    val px = with(density) { size.roundToPx() }
    val isFolder = item?.type == Item.FOLDER
    val icon = when {
        isFolder -> null
        item?.type == Item.SHORTCUT -> rememberIcon("${item.key}:${item.shortcutId}", px) { Store.pinnedShortcut(item)?.let { Store.shortcutIcon(it) } }
        app != null -> {
            val themed = themedColors() != null
            rememberIcon(app.key, px) { Store.appIcon(app.key, themed) }
        }
        else -> null
    }
    val label = item?.title?.takeIf { it.isNotEmpty() } ?: when {
        isFolder -> "Folder"
        else -> app?.label ?: ""
    }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun root(p: Offset) = coords?.takeIf { it.isAttached }?.localToRoot(p) ?: p
    var iconCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // The icon and its name (the menu shows next to it, the app opens from it), not the whole cell.
    fun bounds(): Rect {
        val c = coords?.takeIf { it.isAttached } ?: return Rect.Zero
        val i = iconCoords?.takeIf { it.isAttached }?.boundsInRoot() ?: return c.boundsInRoot()
        val all = c.boundsInRoot()
        return Rect(all.left, i.top - with(density) { 4.dp.toPx() }, all.right, if (showLabel) i.bottom + with(density) { 22.dp.toPx() } else i.bottom)
    }
    val dragged = item != null && env.drag.item?.id == item.id
    val missing = item?.type == Item.APP && app == null

    Column(
        // On the home screen the whole cell picks the icon up, not just the icon and its name.
        (if (fill) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).alpha(if (dragged) 0f else 1f).onGloballyPositioned { coords = it }
            .iconGestures(
                canDrag = !Store.locked && (item != null || Store.drawer),
                onTap = {
                    if (isFolder) env.openFolder(item!!.id)
                    else if (!missing) {
                        val b = bounds()
                        Store.launch(view, item, app, android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
                    }
                },
                onLong = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); env.showMenu(Menu(item, app, bounds(), source)) },
                onDragStart = { p ->
                    env.showMenu(null)
                    val i = item ?: Item(Store.nextId(), Item.APP, 0L, key = app!!.key)
                    env.drag.start(i, source, root(p), icon, px.toFloat())
                },
                onDrag = { env.drag.move(root(it)) },
                onDragEnd = { env.drag.end(it) },
            )
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(size).onGloballyPositioned { iconCoords = it }, contentAlignment = Alignment.Center) {
            when {
                isFolder -> FolderIcon(Store.children(item!!.id), size)
                icon != null -> Image(icon, label, Modifier.fillMaxSize().alpha(if (missing) 0.4f else 1f))
            }
        }
        if (showLabel) Text(label, color = labelColor, style = textOn(labelColor).copy(fontSize = 12.sp), maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 3.dp, end = 3.dp))
    }
}

/** A folder: a rounded tile with its first four apps. */
@Composable
private fun FolderIcon(kids: List<Item>, size: Dp) {
    val mini = size * 0.36f
    val px = with(LocalDensity.current) { mini.roundToPx() }
    Box(Modifier.size(size).clip(if (pixelStyle()) CircleShape else RoundedCornerShape(30)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f)),
        contentAlignment = Alignment.Center) {
        Column(verticalArrangement = Arrangement.spacedBy(size * 0.06f)) {
            kids.take(4).chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(size * 0.06f)) {
                    row.forEach { k ->
                        val bmp = when (k.type) {
                            Item.APP -> Store.app(k.key)?.let { a -> val th = themedColors() != null; rememberIcon(a.key, px) { Store.appIcon(a.key, th) } }
                            else -> rememberIcon("${k.key}:${k.shortcutId}", px) { Store.pinnedShortcut(k)?.let { Store.shortcutIcon(it) } }
                        }
                        Box(Modifier.size(mini)) { bmp?.let { Image(it, null, Modifier.fillMaxSize()) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetCell(item: Item, env: Env) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val info = remember(item.widgetId) { Store.widgetInfo(item.widgetId) }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val showMenu = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        env.showMenu(Menu(item, null, coords?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero, Source.HOME))
    }
    if (info == null) {
        Box(Modifier.fillMaxSize().padding(6.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f))
            .onGloballyPositioned { coords = it }
            .iconGestures(false, onTap = {}, onLong = showMenu, onDragStart = {}, onDrag = {}, onDragEnd = {}),
            contentAlignment = Alignment.Center) {
            Text("Widget not available", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    var hostView by remember { mutableStateOf<WidgetHostView?>(null) }
    AndroidView(
        factory = { c -> (Store.host.createView(c, item.widgetId, info) as WidgetHostView).also { hostView = it } },
        modifier = Modifier.fillMaxSize().padding(4.dp).onGloballyPositioned { coords = it }.onSizeChanged { s ->
            val w = with(density) { s.width.toDp().value.toInt() }; val h = with(density) { s.height.toDp().value.toInt() }
            @Suppress("DEPRECATION") hostView?.updateAppWidgetSize(null, w, h, w, h)
        },
        update = { v -> v.onLong = showMenu },
    )
}
