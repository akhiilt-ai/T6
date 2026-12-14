@file:OptIn(ExperimentalFoundationApi::class)

package com.metro.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import kotlinx.coroutines.*
import kotlin.math.absoluteValue

class MainActivity : ComponentActivity() {
    private var home by mutableIntStateOf(0)
    private var resumed by mutableIntStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MetroApp(home, resumed) }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) home++
    }
    override fun onResume() { super.onResume(); resumed++ }
}

// ---------- model ----------
class Th(val accent: Color, val bg: Color, val fg: Color, val dim: Color)
val LocalTh = compositionLocalOf { Th(Color.Blue, Color.Black, Color.White, Color.Gray) }
class App(val label: String, val pkg: String, val icon: ImageBitmap, val mono: Boolean)
data class Pin(val pkg: String, val size: Char)
sealed class Half {
    class W(val p: Pin) : Half()
    class M(val p: Pin) : Half()
    class S(val l: MutableList<Pin>) : Half()
}

val Light = FontFamily(Typeface.create("sans-serif-light", Typeface.NORMAL))
val Thin = FontFamily(Typeface.create("sans-serif-thin", Typeface.NORMAL))
val Swatches = listOf(
    0xFFA4C400, 0xFF60A917, 0xFF008A00, 0xFF00ABA9, 0xFF1BA1E2, 0xFF0050EF, 0xFF6A00FF, 0xFFAA00FF, 0xFFF472D0, 0xFFD80073,
    0xFFA20025, 0xFFE51400, 0xFFFA6800, 0xFFF0A30A, 0xFFE3C800, 0xFF825A2C, 0xFF6D8764, 0xFF647687, 0xFF76608A, 0xFF87794E
).map { Color(it) }

fun loadApps(ctx: Context): List<App> {
    val pm = ctx.packageManager
    val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(q, 0)
        .filter { it.activityInfo.packageName != ctx.packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { ri ->
            val d = ri.loadIcon(pm)
            val mono = if (Build.VERSION.SDK_INT >= 33) (d as? AdaptiveIconDrawable)?.monochrome else null
            App(ri.loadLabel(pm).toString(), ri.activityInfo.packageName, (mono ?: d).toBitmap(192, 192).asImageBitmap(), mono != null)
        }.sortedBy { it.label.lowercase() }
}

fun defaultPins(ctx: Context, apps: List<App>): List<String> {
    val pm = ctx.packageManager
    val probes = listOf(
        Intent(Intent.ACTION_DIAL), Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
        Intent(MediaStore.ACTION_IMAGE_CAPTURE), Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
        Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")), Intent(Settings.ACTION_SETTINGS),
        Intent(Intent.ACTION_VIEW).setType("image/*"), Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")),
        Intent(Intent.ACTION_VIEW).setType("audio/*"), Intent(Intent.ACTION_VIEW).setType("video/*")
    )
    val hits = probes.mapNotNull { pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }
    val have = apps.map { it.pkg }.toSet()
    return (hits + apps.map { it.pkg }).distinct().filter { it in have }.take(14)
}

fun layout(pins: List<Pin>): List<List<Half>> {
    val halves = mutableListOf<Half>()
    for (p in pins) when (p.size) {
        'w' -> halves.add(Half.W(p))
        'm' -> halves.add(Half.M(p))
        else -> {
            val last = halves.lastOrNull()
            if (last is Half.S && last.l.size < 4) last.l.add(p) else halves.add(Half.S(mutableListOf(p)))
        }
    }
    val rows = mutableListOf<List<Half>>()
    val buf = mutableListOf<Half>()
    fun flush() { if (buf.isNotEmpty()) { rows.add(buf.toList()); buf.clear() } }
    for (h in halves) {
        if (h is Half.W) { flush(); rows.add(listOf(h)) } else { buf.add(h); if (buf.size == 2) flush() }
    }
    flush()
    return rows
}

fun cycle(p: Pin, all: List<Pin>): List<Pin> = when (p.size) {
    's' -> all.map { if (it == p) it.copy(size = 'm') else it }
    'm' -> all.map { if (it == p) it.copy(size = 'w') else it }
    else -> all.filter { it != p }
}

fun buildRows(apps: List<App>): List<Any> {
    val g = apps.groupBy { a ->
        val c = a.label.firstOrNull()?.uppercaseChar() ?: '#'
        if (c in 'A'..'Z') c else '#'
    }.toSortedMap()
    return buildList { g.forEach { (k, v) -> add(k); addAll(v) } }
}

// ---------- helpers ----------
@Composable
fun T(s: String, size: Int, mod: Modifier = Modifier, color: Color = LocalTh.current.fg, fam: FontFamily = Light, bold: Boolean = false) =
    BasicText(
        s, mod, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = size.sp, fontFamily = fam, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    )

@Composable
fun Ico(a: App, sz: Dp) = Image(
    a.icon, null, Modifier.size(if (a.mono) sz * 1.45f else sz),
    colorFilter = if (a.mono) ColorFilter.tint(Color.White) else null
)

/** Windows Phone style press: the element tilts away from the finger. */
fun Modifier.press(onTap: () -> Unit, onLong: () -> Unit = {}): Modifier = composed {
    var down by remember { mutableStateOf<Offset?>(null) }
    var sz by remember { mutableStateOf(IntSize.Zero) }
    val tap by rememberUpdatedState(onTap)
    val long by rememberUpdatedState(onLong)
    val t by animateFloatAsState(if (down != null) 1f else 0f, label = "press")
    val o = down ?: Offset(sz.width / 2f, sz.height / 2f)
    val nx = if (sz.width > 0) o.x / sz.width - .5f else 0f
    val ny = if (sz.height > 0) o.y / sz.height - .5f else 0f
    this.onSizeChanged { sz = it }
        .graphicsLayer {
            rotationY = nx * 14f * t; rotationX = -ny * 14f * t
            scaleX = 1f - .04f * t; scaleY = 1f - .04f * t
            cameraDistance = 12f * density
        }
        .pointerInput(Unit) {
            detectTapGestures(onPress = { down = it; tryAwaitRelease(); down = null }, onTap = { tap() }, onLongPress = { long() })
        }
}

// ---------- root ----------
@Composable
fun MetroApp(homeSignal: Int, resumeSignal: Int) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("metro", Context.MODE_PRIVATE) }
    var accent by remember { mutableStateOf(Color(prefs.getInt("accent", 0xFF1BA1E2.toInt()))) }
    var dark by remember { mutableStateOf(prefs.getBoolean("dark", true)) }
    var apps by remember { mutableStateOf<List<App>>(emptyList()) }
    var pins by remember { mutableStateOf<List<Pin>?>(null) }
    LaunchedEffect(resumeSignal) { apps = withContext(Dispatchers.Default) { loadApps(ctx) } }
    LaunchedEffect(apps) {
        if (apps.isNotEmpty()) {
            val saved = prefs.getString("pins", null)
            val base = if (saved == null) defaultPins(ctx, apps).mapIndexed { i, p -> Pin(p, "wmmssssmssss".getOrElse(i) { 's' }) }
            else saved.split(",").filter { it.contains(":") }.map { Pin(it.substringBefore(":"), it.substringAfter(":")[0]) }
            val have = apps.map { it.pkg }.toSet()
            pins = base.filter { it.pkg in have }
        }
    }
    fun setPins(n: List<Pin>) {
        pins = n
        prefs.edit().putString("pins", n.joinToString(",") { "${it.pkg}:${it.size}" }).apply()
    }
    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    val open: (App) -> Unit = { a -> ctx.packageManager.getLaunchIntentForPackage(a.pkg)?.let { ctx.startActivity(it) } }
    val toggle: (App) -> Unit = { a ->
        val cur = pins ?: emptyList()
        if (cur.any { it.pkg == a.pkg }) { setPins(cur.filter { it.pkg != a.pkg }); toast("Unpinned from start") }
        else { setPins(cur + Pin(a.pkg, 's')); toast("Pinned to start") }
    }

    val th = Th(accent, if (dark) Color.Black else Color.White, if (dark) Color.White else Color.Black, Color(0xFF8A8A8A))
    CompositionLocalProvider(LocalTh provides th) {
        val view = LocalView.current
        SideEffect {
            val c = WindowCompat.getInsetsController((view.context as Activity).window, view)
            c.isAppearanceLightStatusBars = !dark
            c.isAppearanceLightNavigationBars = !dark
        }
        val pager = rememberPagerState { 2 }
        val scope = rememberCoroutineScope()
        val listState = rememberLazyListState()
        var jump by remember { mutableStateOf(false) }
        var bar by remember { mutableStateOf(false) }
        val rows = remember(apps) { buildRows(apps) }
        val letterIndex = remember(rows) { rows.withIndex().filter { it.value is Char }.associate { (it.value as Char) to it.index + 1 } }
        LaunchedEffect(homeSignal) { if (homeSignal > 0) { jump = false; bar = false; pager.animateScrollToPage(0) } }
        BackHandler(jump || bar || pager.currentPage != 0) {
            when { jump -> jump = false; bar -> bar = false; else -> scope.launch { pager.animateScrollToPage(0) } }
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().background(th.bg)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        ) {
            val u = (maxWidth - 24.dp - 18.dp) / 4
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                if (page == 0) StartPage(apps, pins ?: emptyList(), u, open, ::setPins) { scope.launch { pager.animateScrollToPage(1) } }
                else AppsPage(rows, (pins ?: emptyList()).map { it.pkg }.toSet(), open, toggle, { jump = true }, listState)
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(th.bg.copy(alpha = .96f)).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 2.dp)) {
                Box(Modifier.fillMaxWidth().height(40.dp).clickable { bar = !bar }, Alignment.Center) { T("···", 30, bold = true) }
                if (bar) {
                    Swatches.chunked(10).forEach { r ->
                        Row { r.forEach { c ->
                            Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp).border(2.dp, if (c == accent) th.fg else Color.Transparent)
                                .padding(2.dp).background(c).clickable { accent = c; prefs.edit().putInt("accent", c.toArgb()).apply() })
                        } }
                    }
                    T(if (dark) "switch to light theme" else "switch to dark theme", 18,
                        Modifier.padding(vertical = 12.dp).clickable { dark = !dark; prefs.edit().putBoolean("dark", dark).apply() })
                }
            }
            if (jump) {
                Box(Modifier.fillMaxSize().background(th.bg.copy(alpha = .96f)).clickable { jump = false }) {
                    LazyVerticalGrid(GridCells.Fixed(4), Modifier.align(Alignment.Center).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items("#ABCDEFGHIJKLMNOPQRSTUVWXYZ".toList()) { c ->
                            val idx = letterIndex[c]
                            Box(Modifier.aspectRatio(1f).then(
                                if (idx != null) Modifier.background(th.accent).clickable { scope.launch { listState.scrollToItem(idx); jump = false } }
                                else Modifier.border(2.dp, th.dim.copy(alpha = .4f))
                            ), Alignment.Center) { T(c.lowercase(), 36, color = if (idx != null) Color.White else th.dim) }
                        }
                    }
                }
            }
        }
    }
}

// ---------- start screen ----------
@Composable
fun StartPage(apps: List<App>, pins: List<Pin>, u: Dp, open: (App) -> Unit, setPins: (List<Pin>) -> Unit, next: () -> Unit) {
    val th = LocalTh.current
    val rows = remember(pins) { layout(pins) }
    val byPkg = remember(apps) { apps.associateBy { it.pkg } }
    val hs = u * 2 + 6.dp
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item { T("start", 56, Modifier.padding(top = 18.dp, bottom = 8.dp, start = 2.dp), fam = Thin) }
        items(rows) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { h ->
                    when (h) {
                        is Half.W -> byPkg[h.p.pkg]?.let { a ->
                            Tile(a, 'w', pins.indexOf(h.p), Modifier.fillMaxWidth().height(hs), u, { open(a) }, { setPins(cycle(h.p, pins)) })
                        }
                        is Half.M -> byPkg[h.p.pkg]?.let { a ->
                            Tile(a, 'm', pins.indexOf(h.p), Modifier.size(hs), u, { open(a) }, { setPins(cycle(h.p, pins)) })
                        }
                        is Half.S -> Column(Modifier.size(hs), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            h.l.chunked(2).forEach { r ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    r.forEach { p ->
                                        byPkg[p.pkg]?.let { a ->
                                            Tile(a, 's', pins.indexOf(p), Modifier.size(u), u, { open(a) }, { setPins(cycle(p, pins)) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp), Alignment.CenterEnd) {
                Box(Modifier.size(46.dp).border(2.dp, th.fg, CircleShape).press(next), Alignment.Center) { T("→", 22) }
            }
        }
    }
}

@Composable
fun Tile(a: App, size: Char, idx: Int, mod: Modifier, u: Dp, onTap: () -> Unit, onLong: () -> Unit) {
    val th = LocalTh.current
    val e = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(idx.coerceAtLeast(0) * 35L); e.animateTo(1f, tween(500)) }
    Box(
        mod.graphicsLayer {
            rotationY = -70f * (1f - e.value); alpha = e.value
            transformOrigin = TransformOrigin(0f, .5f); cameraDistance = 12f * density
        }.press(onTap, onLong).clip(RectangleShape).background(th.accent)
    ) { Face(a, size, u) }
}

@Composable
fun Face(a: App, size: Char, u: Dp) {
    val live = size != 's'
    var flip by remember { mutableStateOf(false) }
    if (live) LaunchedEffect(a.pkg) {
        delay(2500L + a.pkg.hashCode().absoluteValue % 4000)
        while (true) { flip = !flip; delay(6500) }
    }
    AnimatedContent(
        targetState = flip, modifier = Modifier.fillMaxSize(),
        transitionSpec = { slideInVertically { it } togetherWith slideOutVertically { -it } }, label = "flip"
    ) { f ->
        Box(Modifier.fillMaxSize()) {
            if (!f) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { Ico(a, if (live) u * 0.85f else u * 0.46f) }
                if (live) T(a.label, 14, Modifier.align(Alignment.BottomStart).padding(8.dp, 5.dp), Color.White)
            } else {
                T(a.label, 26, Modifier.align(Alignment.BottomStart).padding(12.dp), Color.White)
            }
        }
    }
}

// ---------- all apps ----------
@Composable
fun AppsPage(rows: List<Any>, pinned: Set<String>, open: (App) -> Unit, toggle: (App) -> Unit, showJump: () -> Unit, state: LazyListState) {
    val th = LocalTh.current
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 120.dp)) {
        item { T("apps", 56, Modifier.padding(top = 18.dp, bottom = 8.dp, start = 2.dp), fam = Thin) }
        items(rows) { r ->
            when (r) {
                is Char -> Box(Modifier.padding(top = 12.dp, bottom = 4.dp).size(48.dp).border(2.dp, th.accent).press(showJump), Alignment.Center) {
                    T(r.lowercase(), 30)
                }
                is App -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).press({ open(r) }, { toggle(r) }), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).clip(RectangleShape).background(th.accent), Alignment.Center) { Ico(r, 30.dp) }
                    Spacer(Modifier.width(14.dp))
                    T(r.label, 24, Modifier.weight(1f))
                    if (r.pkg in pinned) T("pinned", 13, color = th.dim)
                }
            }
        }
    }
}
