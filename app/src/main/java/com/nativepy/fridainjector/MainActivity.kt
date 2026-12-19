package com.nativepy.fridainjector

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/* Warm graphite. Surfaces are separated by tone, not outlines; the accent is user-settable. */

private val Amber: Color get() = Color(NFI.accent)
private val Sage = Color(0xFF93BC8F)
private val Danger = Color(0xFFE07A6F)
private val Warn = Color(0xFFE0975A)
private val RailBg = Color(0xFF0E0D0F)
private val Bg = Color(0xFF141315)
private val Surf = Color(0xFF1D1B1E)
private val Surf2 = Color(0xFF28252A)
private val Line = Color(0xFF2E2B30)
private val Sink = Color(0xFF0C0B0D)
private val Text1 = Color(0xFFEEEBE6)
private val Text2 = Color(0xFFADA79F)
private val Text3 = Color(0xFF79736D)
private val Code = Color(0xFFB4C7A9)
private val Mono = FontFamily.Monospace

// Quest panels are aimed at with a controller ray or a hand: keep every target at least this tall.
private val Hit = 52.dp

private val Scheme = darkColorScheme(
    primary = Amber, onPrimary = Bg, secondary = Sage, onSecondary = Bg,
    background = Bg, onBackground = Text1, surface = Surf, onSurface = Text1,
    surfaceVariant = Surf2, onSurfaceVariant = Text2, error = Danger, outline = Line,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // libadb-android's Android-11 pairing/connect runs over TLS via Conscrypt.
        runCatching { java.security.Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1) }
        NFI.init(this)
        setContent { MaterialTheme(colorScheme = Scheme) { App() } }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    RUN("Run", Icons.Filled.PlayArrow), SCRIPTS("Scripts", Icons.AutoMirrored.Filled.List),
    APPS("Apps", Icons.Filled.Home), PATCH("Patch", Icons.Filled.Create),
    FRIDA("Frida", Icons.Filled.Settings), SETUP("Setup", Icons.Filled.Build), ABOUT("About", Icons.Filled.Info),
    TERMINAL("Terminal", Icons.AutoMirrored.Filled.KeyboardArrowRight), SETTINGS("Settings", Icons.Filled.Settings),
}

/* -------------------------------- shell -------------------------------- */

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(if (NFI.connected) Tab.RUN else Tab.SETUP) }
    // Hoisted so the extra code survives a trip to Apps/Scripts and back.
    var editor by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { runCatching { Updater.check(ctx) } }

    Row(Modifier.fillMaxSize().background(Bg).safeDrawingPadding()) {
        Rail(tab) { tab = it }
        Box(Modifier.weight(1f).fillMaxHeight().padding(start = 32.dp, end = 24.dp, top = 18.dp, bottom = 24.dp)) {
            when (tab) {
                Tab.RUN -> RunScreen(editor, { editor = it }) { tab = it }
                Tab.SCRIPTS -> ScriptsScreen()
                Tab.APPS -> AppsScreen { tab = Tab.RUN }
                Tab.PATCH -> PatchScreen()
                Tab.FRIDA -> FridaScreen()
                Tab.SETUP -> SetupScreen { tab = Tab.RUN }
                Tab.ABOUT -> AboutScreen()
                Tab.TERMINAL -> TerminalScreen()
                Tab.SETTINGS -> SettingsScreen()
            }
        }
    }
    Updater.pending?.let { rel ->
        UpdateDialog(rel, onUpdate = { Updater.pending = null; scope.launch { rel.apkUrl?.let { Updater.downloadAndInstall(ctx, it) } } }) { Updater.pending = null }
    }
}

@Composable
private fun Rail(current: Tab, onSelect: (Tab) -> Unit) {
    Column(Modifier.fillMaxHeight().width(176.dp).background(RailBg).padding(horizontal = 12.dp)) {
        Spacer(Modifier.height(22.dp))
        Image(painterResource(R.drawable.logo), "NativeFridaInjector", Modifier.padding(start = 10.dp).size(40.dp).clip(RoundedCornerShape(11.dp)))
        Spacer(Modifier.height(26.dp))
        Tab.entries.filter { it != Tab.TERMINAL && it != Tab.SETTINGS }.forEach { t ->
            val sel = current == t
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp).height(Hit)
                    .clip(shape).background(if (sel) Surf2 else Color.Transparent)
                    .press(shape) { onSelect(t) }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(t.icon, null, tint = if (sel) Amber else Text3, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Text(t.label, fontSize = 16.sp, color = if (sel) Text1 else Text2, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.padding(start = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Terminal", true, if (current == Tab.TERMINAL) Amber else Text2) { onSelect(Tab.TERMINAL) }
            Spacer(Modifier.width(4.dp))
            IconBtn(Icons.Filled.Settings, "Settings", true, if (current == Tab.SETTINGS) Amber else Text2) { onSelect(Tab.SETTINGS) }
        }
        Column(Modifier.padding(start = 14.dp, end = 6.dp, bottom = 22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (NFI.connected) Sage else Text3))
                Spacer(Modifier.width(10.dp))
                Text(if (NFI.connected) "Connected" else "Offline", fontSize = 14.sp, color = if (NFI.connected) Sage else Text3)
            }
            if (NFI.busy) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Amber, trackColor = Surf2)
            }
        }
    }
}

/* ----------------------------- shared bits ----------------------------- */

/**
 * clickable + a visible hover state. Controller rays and hand pointers on Quest hover before they
 * click, so a ring under the pointer is the main "you're on it" cue.
 */
@Composable private fun Modifier.press(shape: Shape, enabled: Boolean = true, ring: Color = Amber, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    return this.clip(shape)
        .then(if (hovered && enabled) Modifier.border(BorderStroke(2.dp, ring.copy(alpha = 0.7f)), shape) else Modifier)
        .clickable(src, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
}

/** Every screen: title on the left, its actions and the update check on the right. */
@Composable private fun Page(title: String, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Text1, letterSpacing = (-0.3).sp, modifier = Modifier.weight(1f))
            actions()
            UpdateButton()
        }
        content()
    }
}

@Composable private fun UpdateButton() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "spin")

    Row(verticalAlignment = Alignment.CenterVertically) {
        note?.let { Text(it, fontSize = 14.sp, color = Text2, modifier = Modifier.padding(end = 10.dp)) }
        val shape = RoundedCornerShape(14.dp)
        Box(
            Modifier.size(Hit).clip(shape).background(Surf).press(shape, enabled = !checking) {
                checking = true; note = null
                scope.launch {
                    val found = runCatching { Updater.check(ctx) }.getOrNull()
                    checking = false
                    if (found != true) {
                        note = if (found == false) "Up to date" else "Couldn't check"
                        delay(3000); note = null
                    }
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Refresh, "Check for updates", tint = if (checking) Amber else Text2, modifier = Modifier.size(24.dp).rotate(if (checking) spin else 0f))
        }
    }
}

@Composable private fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Text1, modifier = modifier.padding(bottom = 10.dp))

@Composable private fun Card(modifier: Modifier = Modifier, pad: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(Surf).padding(pad), content = content)
}

@Composable private fun FillButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.heightIn(min = Hit).clip(shape).background(if (enabled) Amber else Surf2)
            .press(shape, enabled, ring = Text1) { onClick() }.padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { Icon(icon, null, tint = if (enabled) Bg else Text3, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, color = if (enabled) Bg else Text3, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable private fun SoftButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Text1, big: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = Hit).clip(shape).background(Surf2)
            .press(shape, enabled, ring = tint) { onClick() }.padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) tint else Text3, fontWeight = FontWeight.Medium, fontSize = if (big) 22.sp else 15.sp) }
}

/** text-only button for low-priority actions */
@Composable private fun QuietButton(text: String, tint: Color = Text2, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.heightIn(min = Hit).press(shape, enabled, ring = tint) { onClick() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) tint else Text3, fontWeight = FontWeight.Medium, fontSize = 15.sp)
    }
}

@Composable private fun IconBtn(icon: ImageVector, desc: String, enabled: Boolean, tint: Color = Text2, onClick: () -> Unit) {
    Box(Modifier.size(Hit).press(RoundedCornerShape(14.dp), enabled, ring = tint) { onClick() }, contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = if (enabled) tint else Surf2, modifier = Modifier.size(24.dp))
    }
}

@Composable private fun field(
    label: String, value: String, modifier: Modifier = Modifier, numeric: Boolean = false,
    leading: ImageVector? = null, onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value, onChange, placeholder = { Text(label, color = Text3) }, singleLine = true, modifier = modifier, shape = RoundedCornerShape(14.dp),
        textStyle = TextStyle(fontSize = 17.sp, fontFamily = if (numeric) Mono else FontFamily.Default),
        // number pad on the headset keyboard for ports / pairing codes
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        leadingIcon = if (leading != null) { { Icon(leading, null, tint = Text3) } } else null,
        colors = fieldColors(),
    )
}

@Composable private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Amber, unfocusedBorderColor = Color.Transparent, cursorColor = Amber,
    focusedContainerColor = Surf2, unfocusedContainerColor = Surf2,
)

@Composable private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Bg, checkedTrackColor = Amber, checkedBorderColor = Amber,
    uncheckedThumbColor = Text3, uncheckedTrackColor = Surf2, uncheckedBorderColor = Surf2,
)

@Composable private fun Console(modifier: Modifier, label: String = "Output") {
    val scroll = rememberScrollState()
    val text = NFI.log.joinToString("\n")
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Sink)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Text2, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            QuietButton("Clear", enabled = NFI.log.isNotEmpty()) { NFI.log.clear() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            SelectionContainer {
                Text(
                    text.ifEmpty { "Nothing yet." },
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 18.dp).verticalScroll(scroll).fillMaxSize(),
                    fontFamily = Mono, fontSize = 13.sp, color = if (text.isEmpty()) Text3 else Code, lineHeight = 20.sp,
                )
            }
        }
    }
}

@Composable private fun AppIcon(app: InstalledApp?, size: Dp) {
    val shape = RoundedCornerShape(size / 4)
    val icon = app?.icon
    if (icon != null) Image(icon, app?.label, Modifier.size(size).clip(shape))
    else Box(Modifier.size(size).clip(shape).background(Surf2))
}

/* -------------------------------- RUN ---------------------------------- */

@Composable
private fun RunScreen(editor: String, onEditor: (String) -> Unit, goto: (Tab) -> Unit) {
    var gadgetNotice by remember { mutableStateOf(false) }

    Page("Run") {
        // controls on the left, live output always visible on the right
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.15f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                TargetHero { goto(Tab.APPS) }

                if (!NFI.connected) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Not connected to the headset.", color = Warn, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    QuietButton("Set up", tint = Amber) { goto(Tab.SETUP) }
                }

                Spacer(Modifier.height(16.dp))
                FillButton("Launch with scripts", Modifier.fillMaxWidth(), icon = Icons.Filled.PlayArrow) {
                    if (NFI.mode == "root") NFI.launch(editor) else gadgetNotice = true
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton("Inject", Modifier.weight(1f)) { NFI.execute(editor) }
                    SoftButton("Stop", Modifier.weight(1f), tint = Danger) { NFI.kill() }
                }
                Text(
                    "Inject attaches to the game while it's already running.",
                    fontSize = 14.sp, color = Text3, modifier = Modifier.padding(top = 8.dp),
                )

                Spacer(Modifier.height(26.dp))
                DelayedLaunch { NFI.launchDelayed(editor, NFI.injectDelay) }

                Spacer(Modifier.height(26.dp))
                Heading("Extra code")
                OutlinedTextField(
                    editor, onEditor, modifier = Modifier.fillMaxWidth().heightIn(min = 130.dp), shape = RoundedCornerShape(14.dp),
                    textStyle = TextStyle(fontFamily = Mono, fontSize = 14.sp, lineHeight = 21.sp, color = Text1),
                    placeholder = { Text("Runs after your scripts. console.log('hi');", fontFamily = Mono, fontSize = 14.sp, color = Text3) },
                    colors = fieldColors(),
                )
                Spacer(Modifier.height(8.dp))
            }
            Console(Modifier.weight(0.85f).fillMaxHeight())
        }
    }

    if (gadgetNotice) AlertDialog(
        onDismissRequest = { gadgetNotice = false }, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("Launch with gadget", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "Since you're not using frida-server, the game will launch and then try to inject immediately.\n\n" +
                    "If the game needs time to load first, use the delayed inject below instead.",
                color = Text2, fontSize = 15.sp, lineHeight = 22.sp,
            )
        },
        confirmButton = { FillButton("Launch") { gadgetNotice = false; NFI.launch(editor) } },
        dismissButton = { QuietButton("Cancel") { gadgetNotice = false } },
    )
}

/** The chosen game, big: it's what every action on this screen acts on. */
@Composable private fun TargetHero(goto: () -> Unit) {
    val ctx = LocalContext.current
    val info = remember(NFI.target) { if (NFI.target.isBlank()) null else appInfo(ctx, NFI.target) }
    val on = NFI.scripts.count { it.enabled }
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Surf).press(shape) { goto() }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(info, 64.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(info?.label ?: "Choose a game", color = Text1, fontWeight = FontWeight.Bold, fontSize = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (info != null) Text(NFI.target, color = Text3, fontSize = 13.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${if (on == 1) "1 script" else "$on scripts"} on, ${if (NFI.mode == "root") "frida-server" else "gadget"} mode" +
                    if (NFI.il2cpp) ", IL2CPP" else "",
                color = Text2, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
        Text(if (info == null) "Pick" else "Change", color = Amber, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Third run option: start the game clean, wait N seconds, then inject. */
@Composable private fun DelayedLaunch(onGo: () -> Unit) {
    Row(verticalAlignment = Alignment.Bottom) {
        Heading("Launch, then inject later", Modifier.weight(1f))
        Text("${NFI.injectDelay}s", color = Amber, fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.padding(bottom = 8.dp))
    }
    Text("For games that crash when scripts load at startup.", color = Text3, fontSize = 14.sp)
    // +/- give exact control; fine slider drags are hard with a controller ray
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        SoftButton("−", enabled = NFI.injectDelay > 0, big = true) { NFI.injectDelay -= 1 }
        Slider(
            value = NFI.injectDelay.toFloat(), onValueChange = { NFI.injectDelay = it.roundToInt() },
            valueRange = 0f..100f, modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = Amber, activeTrackColor = Amber, inactiveTrackColor = Surf2),
        )
        SoftButton("+", enabled = NFI.injectDelay < 100, big = true) { NFI.injectDelay += 1 }
    }
    if (NFI.countdown > 0)
        SoftButton("Injecting in ${NFI.countdown}s. Tap to cancel.", Modifier.fillMaxWidth(), tint = Danger) { NFI.cancelDelayed() }
    else
        SoftButton("Launch, inject after ${NFI.injectDelay}s", Modifier.fillMaxWidth(), tint = Amber) { onGo() }
}

/* ------------------------------ SCRIPTS -------------------------------- */

@Composable
private fun ScriptsScreen() {
    val ctx = LocalContext.current
    var showUrl by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Int?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var folderName by remember { mutableStateOf("") }

    val pickScript = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val name = queryName(ctx, uri)
        val raw = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        NFI.addScriptFile(name, raw)
    }
    val pickBridge = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val raw = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        NFI.setBridgeFile(queryName(ctx, uri), raw)
    }

    Page("Scripts", actions = {
        SoftButton("New folder") { folderName = ""; newFolder = true }
        SoftButton("Add from link") { showUrl = true }
        FillButton("Add file") { pickScript.launch(arrayOf("*/*")) }
    }) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.3f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Text("They load top to bottom. TypeScript is converted for you.", color = Text3, fontSize = 14.sp, modifier = Modifier.padding(bottom = 12.dp))
                if (NFI.scripts.isEmpty()) Card(Modifier.fillMaxWidth(), pad = 24.dp) {
                    Text("No scripts yet", color = Text1, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text("Add a .js or .ts file, or a Pastebin or GitHub link.", color = Text2, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                } else {
                    // "" is the ungrouped bucket; show headers only once there's at least one real folder.
                    val groups = listOf("") + (NFI.folders + NFI.scripts.map { it.folder }).distinct().filter { it.isNotEmpty() }
                    val grouped = groups.size > 1
                    groups.forEach { folder ->
                        val rows = NFI.scripts.withIndex().filter { it.value.folder == folder }
                        if (folder.isEmpty() && rows.isEmpty()) return@forEach
                        if (grouped) Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (folder.isEmpty()) "Ungrouped" else folder, color = Text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (folder.isNotEmpty()) IconBtn(Icons.Filled.Delete, "Delete folder", true, Text3) { NFI.removeFolder(folder) }
                        }
                        if (rows.isEmpty()) Text("Empty — use a script's folder button to move scripts here.", color = Text3, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp, bottom = 8.dp))
                        else Card(Modifier.fillMaxWidth(), pad = 6.dp) {
                            rows.forEachIndexed { idx, iv ->
                                if (idx > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Line)
                                ScriptRow(iv.index, iv.value, NFI.scripts.size) { confirmDelete = iv.index }
                            }
                        }
                        if (grouped) Spacer(Modifier.height(10.dp))
                    }
                }
            }

            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Heading("Unity games (IL2CPP)")
                Card(Modifier.fillMaxWidth(), pad = 6.dp) {
                    val shape = RoundedCornerShape(14.dp)
                    Row(Modifier.fillMaxWidth().press(shape) { NFI.il2cpp = !NFI.il2cpp }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Load frida-il2cpp-bridge first", color = Text1, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Switch(checked = NFI.il2cpp, onCheckedChange = { NFI.il2cpp = it }, colors = switchColors())
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Line)
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Bridge file", color = Text1, fontSize = 16.sp)
                            Text(
                                if (NFI.customBridge) "Your own file" else "Built-in, version ${NFI.BRIDGE_VERSION}",
                                color = Sage, fontSize = 14.sp,
                            )
                        }
                        if (NFI.customBridge) QuietButton("Reset") { NFI.resetIl2cppBridge() }
                        SoftButton("Upload") { pickBridge.launch(arrayOf("*/*")) }
                    }
                }
                Text(
                    "Only works when the game's IL2CPP symbols match the bridge build. Stripped or obfuscated games won't resolve.\n\n" +
                        "The built-in bridge works for most games. Upload your own build to replace it, and Reset to go back.",
                    color = Text3, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 12.dp, start = 4.dp),
                )
            }
        }
    }

    if (showUrl) AddUrlDialog { showUrl = false }
    val del = confirmDelete
    val delScript = del?.let { NFI.scripts.getOrNull(it) }
    if (del != null && delScript != null) AlertDialog(
        onDismissRequest = { confirmDelete = null }, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("Delete ${delScript.name}?", color = Text1, fontWeight = FontWeight.Bold) },
        text = { Text("It's removed from the app for good.", color = Text2, fontSize = 15.sp) },
        confirmButton = { SoftButton("Delete", tint = Danger) { NFI.delete(del); confirmDelete = null } },
        dismissButton = { QuietButton("Cancel") { confirmDelete = null } },
    )

    if (newFolder) AlertDialog(
        onDismissRequest = { newFolder = false }, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("New folder", color = Text1, fontWeight = FontWeight.Bold) },
        text = { field("Folder name", folderName) { folderName = it } },
        confirmButton = { FillButton("Create") { NFI.addFolder(folderName); newFolder = false } },
        dismissButton = { QuietButton("Cancel") { newFolder = false } },
    )
}

@Composable private fun ScriptRow(i: Int, s: Script, total: Int, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // the whole name area toggles: a much bigger target than the switch alone
        Row(
            Modifier.weight(1f).heightIn(min = Hit).press(RoundedCornerShape(14.dp)) { NFI.toggle(i) }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = s.enabled, onCheckedChange = { NFI.toggle(i) }, colors = switchColors())
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, color = if (s.enabled) Text1 else Text3, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (s.file.endsWith(".ts", true)) Text("TypeScript", color = Text3, fontSize = 13.sp)
            }
        }
        Box {
            var menu by remember { mutableStateOf(false) }
            IconBtn(Icons.AutoMirrored.Filled.List, "Move to folder", true) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.background(Surf)) {
                DropdownMenuItem(text = { Text("Ungrouped", color = Text1) }, onClick = { NFI.setFolder(i, ""); menu = false })
                NFI.folders.forEach { f ->
                    DropdownMenuItem(text = { Text(f, color = Text1) }, onClick = { NFI.setFolder(i, f); menu = false })
                }
            }
        }
        IconBtn(Icons.Filled.KeyboardArrowUp, "Move up", i > 0) { NFI.move(i, -1) }
        IconBtn(Icons.Filled.KeyboardArrowDown, "Move down", i < total - 1) { NFI.move(i, 1) }
        IconBtn(Icons.Filled.Delete, "Delete", true, Danger.copy(alpha = 0.85f)) { onDelete() }
    }
}

@Composable private fun AddUrlDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text(if (preview == null) "Add from link" else "Trust this script?", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            if (preview == null) Column {
                Text("Pastebin, GitHub and gist links work.", fontSize = 15.sp, color = Text2)
                Spacer(Modifier.height(14.dp))
                field("Link", url, Modifier.fillMaxWidth()) { url = it; status = "" }
                Spacer(Modifier.height(10.dp))
                field("Name (optional)", name, Modifier.fillMaxWidth()) { name = it }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 14.dp), color = Amber, trackColor = Surf2)
                if (status.isNotEmpty()) Text(status, color = Danger, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
            } else Column {
                Text(NFI.rawUrl(url), fontSize = 13.sp, color = Text3, fontFamily = Mono)
                Spacer(Modifier.height(8.dp))
                Text("It will run inside the game with your other scripts. Only add code you trust.", fontSize = 15.sp, color = Text2, lineHeight = 21.sp)
                Spacer(Modifier.height(12.dp))
                Text(
                    preview!!.take(1500),
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Sink).padding(14.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    fontFamily = Mono, fontSize = 13.sp, color = Code, lineHeight = 19.sp,
                )
            }
        },
        confirmButton = {
            if (preview == null) FillButton("Download", enabled = url.isNotBlank() && !loading) {
                loading = true; status = ""
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { NFI.download(url) } }
                        .onSuccess { preview = it }.onFailure { status = it.message ?: "Download failed" }
                    loading = false
                }
            }
            else FillButton("Add it") {
                val nm = name.ifBlank { NFI.rawUrl(url).substringAfterLast('/') }
                NFI.addScriptFile(nm, preview!!)
                onDismiss()
            }
        },
        dismissButton = { QuietButton("Cancel") { onDismiss() } },
    )
}

/* -------------------------------- APPS --------------------------------- */

@Composable
private fun AppsScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var launchableOnly by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(launchableOnly) {
        loading = true
        apps = withContext(Dispatchers.IO) { loadApps(ctx, launchableOnly) }
        loading = false
    }

    Page("Apps", actions = { if (NFI.target.isNotBlank()) SoftButton("Back to Run", tint = Amber) { onDone() } }) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 16.dp)) {
            field("Search", query, Modifier.weight(1f), leading = Icons.Filled.Search) { query = it }
            Spacer(Modifier.width(12.dp))
            Row(Modifier.clip(RoundedCornerShape(14.dp)).background(Surf).padding(4.dp)) {
                Seg("Games & apps", launchableOnly) { launchableOnly = true }
                Seg("Everything", !launchableOnly) { launchableOnly = false }
            }
        }
        if (loading) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber, trackColor = Surf2); return@Page }
        val filtered = apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }
        if (filtered.isEmpty()) { Text("Nothing matches \"$query\".", color = Text2, fontSize = 15.sp); return@Page }
        LazyVerticalGrid(
            GridCells.Adaptive(280.dp), Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(filtered, key = { it.packageName }) { app ->
                val sel = app.packageName == NFI.target
                val shape = RoundedCornerShape(16.dp)
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(if (sel) Amber.copy(alpha = 0.13f) else Surf)
                        .then(if (sel) Modifier.border(BorderStroke(2.dp, Amber), shape) else Modifier)
                        .press(shape) { runCatching { NFI.target = app.packageName } }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(app, 48.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, color = Text1, fontWeight = FontWeight.Medium, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(app.packageName, color = Text3, fontSize = 12.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (sel) Icon(Icons.Filled.Check, "Selected", tint = Amber, modifier = Modifier.padding(start = 8.dp).size(24.dp))
                }
            }
        }
    }
}

/** Pick an installed app and bake frida-gadget into it, for games you can't run frida-server on. */
@Composable
private fun PatchScreen() {
    val ctx = LocalContext.current
    var launchableOnly by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selected by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var customLibs by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
    var gadget by remember { mutableStateOf(false) }
    var rootConfirm by remember { mutableStateOf(false) }

    val pickLibs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val dir = java.io.File(ctx.filesDir, "customlibs").apply { mkdirs() }
        val added = uris.mapNotNull { uri ->
            val name = queryName(ctx, uri)
            if (!name.endsWith(".so", true)) return@mapNotNull null
            java.io.File(dir, name).also { f -> ctx.contentResolver.openInputStream(uri)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } } }
        }
        customLibs = (customLibs + added).distinctBy { it.name }
    }

    LaunchedEffect(launchableOnly) {
        loading = true
        apps = withContext(Dispatchers.IO) { loadApps(ctx, launchableOnly) }
        loading = false
    }
    val chosen = apps.firstOrNull { it.packageName == selected }

    Page("Patch") {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.3f).fillMaxHeight()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp)) {
                    field("Search", query, Modifier.weight(1f), leading = Icons.Filled.Search) { query = it }
                    Spacer(Modifier.width(12.dp))
                    Row(Modifier.clip(RoundedCornerShape(14.dp)).background(Surf).padding(4.dp)) {
                        Seg("Games & apps", launchableOnly) { launchableOnly = true }
                        Seg("Everything", !launchableOnly) { launchableOnly = false }
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber, trackColor = Surf2)
                else {
                    val filtered = apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }
                    LazyVerticalGrid(
                        GridCells.Adaptive(280.dp), Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            val sel = app.packageName == selected
                            val shape = RoundedCornerShape(16.dp)
                            Row(
                                Modifier.fillMaxWidth().clip(shape).background(if (sel) Amber.copy(alpha = 0.13f) else Surf)
                                    .then(if (sel) Modifier.border(BorderStroke(2.dp, Amber), shape) else Modifier)
                                    .press(shape) { selected = app.packageName }.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppIcon(app, 48.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, color = Text1, fontWeight = FontWeight.Medium, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, color = Text3, fontSize = 12.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (sel) Icon(Icons.Filled.Check, "Selected", tint = Amber, modifier = Modifier.padding(start = 8.dp).size(24.dp))
                            }
                        }
                    }
                }
            }

            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Heading("Patch with root (no re-sign)")
                Text(
                    "Injects libraries straight into the installed app with su — no uninstall, keeps save data, " +
                        "same signature. Add your own .so files and/or frida-gadget.",
                    color = Text2, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(bottom = 10.dp),
                )
                Card(Modifier.fillMaxWidth(), pad = 6.dp) {
                    val shape = RoundedCornerShape(14.dp)
                    Row(Modifier.fillMaxWidth().press(shape) { gadget = !gadget }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Include frida-gadget", color = Text1, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Switch(checked = gadget, onCheckedChange = { gadget = it }, colors = switchColors())
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Line)
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Custom .so files", color = Text1, fontSize = 16.sp)
                            Text(if (customLibs.isEmpty()) "None added" else "${customLibs.size} added", color = Sage, fontSize = 14.sp)
                        }
                        SoftButton("Add .so") { pickLibs.launch(arrayOf("*/*")) }
                    }
                    customLibs.forEach { lib ->
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Line)
                        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(lib.name, color = Text2, fontSize = 14.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            QuietButton("Remove", tint = Warn) { lib.delete(); customLibs = customLibs.filter { it.name != lib.name } }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FillButton(
                        if (chosen != null) "Root patch ${chosen.label}" else "Pick an app first",
                        Modifier.weight(1f), enabled = chosen != null && NFI.connected && NFI.rootGranted && (gadget || customLibs.isNotEmpty()),
                        icon = Icons.Filled.Create,
                    ) { rootConfirm = true }
                    Spacer(Modifier.width(10.dp))
                    SoftButton(if (NFI.rootGranted) "Root ✓" else "Check root", enabled = NFI.connected) { NFI.requestRoot() }
                }
                if (!NFI.connected) Text("Connect in Setup first.", color = Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                else if (!NFI.rootGranted) Text("Tap \"Check root\" to enable — needs superuser.", color = Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))

                Spacer(Modifier.height(18.dp))
                Heading("Bake in frida-gadget (re-sign)")
                Text(
                    "No root? This adds frida-gadget and re-signs the app instead, so scripts load with no root and no frida-server. " +
                        "Pick it as your target afterwards, set mode to Gadget, and Launch.",
                    color = Text2, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(bottom = 12.dp),
                )
                FillButton(
                    if (chosen != null) "Patch & install ${chosen.label}" else "Pick an app first",
                    Modifier.fillMaxWidth(), enabled = chosen != null && NFI.connected, icon = Icons.Filled.Create,
                ) { confirm = true }

                Spacer(Modifier.height(16.dp))
                Heading("Before the re-sign patch")
                Card(Modifier.fillMaxWidth()) {
                    listOf(
                        "Installing uninstalls the current copy and its save data — back up first.",
                        "Store games may stop opening (Meta licence check) and won't get store updates; sideloaded apps are safest.",
                        "Unity, Unreal and Godot apps only — it needs a known startup library.",
                        "Single-file apps only. Split or OBB store installs aren't supported.",
                        "The patched app is re-signed with a local key, so Android treats it as a different app.",
                        "If the install fails, the original is put back automatically.",
                    ).forEach { Text("•  $it", color = Text2, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(vertical = 3.dp)) }
                }

                Spacer(Modifier.height(16.dp))
                Console(Modifier.fillMaxWidth().height(220.dp))
            }
        }
    }

    if (rootConfirm && chosen != null) AlertDialog(
        onDismissRequest = { rootConfirm = false }, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("Root patch ${chosen.label}?", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This uses su to copy " +
                    (if (gadget) "frida-gadget" else "") +
                    (if (gadget && customLibs.isNotEmpty()) " and " else "") +
                    (if (customLibs.isNotEmpty()) "${customLibs.size} custom .so file(s)" else "") +
                    " into ${chosen.label}'s library folder.\n\nNo uninstall, your save data stays. Approve the superuser prompt on the headset if it appears.",
                color = Text2, fontSize = 15.sp, lineHeight = 22.sp,
            )
        },
        confirmButton = { FillButton("Patch with root") { rootConfirm = false; NFI.rootPatch(chosen.packageName, customLibs, gadget) } },
        dismissButton = { QuietButton("Cancel") { rootConfirm = false } },
    )

    if (confirm && chosen != null) AlertDialog(
        onDismissRequest = { confirm = false }, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("Patch ${chosen.label}?", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This uninstalls ${chosen.label} and its save data, then installs a re-signed copy with " +
                    "frida-gadget built in.\n\nIf it's a store game it may stop opening afterwards. Continue?",
                color = Text2, fontSize = 15.sp, lineHeight = 22.sp,
            )
        },
        confirmButton = { FillButton("Uninstall & patch") { confirm = false; NFI.patchAndInstall(chosen.packageName) } },
        dismissButton = { QuietButton("Cancel") { confirm = false } },
    )
}

/** one half of a two-way toggle */
@Composable private fun Seg(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(11.dp)
    Box(
        Modifier.height(Hit - 8.dp).clip(shape).background(if (selected) Surf2 else Color.Transparent)
            .press(shape) { onClick() }.padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (selected) Text1 else Text3, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
}

/* -------------------------------- SETUP -------------------------------- */

@Composable
private fun SetupScreen(onReady: () -> Unit) {
    val ctx = LocalContext.current
    var pairCode by rememberSaveable { mutableStateOf("") }
    // once connected the pairing walkthrough is noise; keep it one tap away
    var showSteps by rememberSaveable { mutableStateOf(!NFI.connected) }

    Page("Setup") {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Card(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (NFI.connected) "Connected" else "Not connected", color = if (NFI.connected) Sage else Text1, fontWeight = FontWeight.Bold, fontSize = 21.sp)
                            Text(
                                if (NFI.connected) "You're ready to run scripts."
                                else "Pair once with a code. After that it reconnects on its own.",
                                color = Text2, fontSize = 15.sp, modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        if (NFI.connected) {
                            QuietButton(if (showSteps) "Hide" else "Pair again") { showSteps = !showSteps }
                            FillButton("Go to Run") { onReady() }
                        } else {
                            SoftButton("Retry", tint = Amber) { NFI.task("Connect") { NFI.connect() } }
                        }
                    }
                }

                if (NFI.connected) {
                    Spacer(Modifier.height(16.dp))
                    Card(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Other Quest accounts", color = Text1, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                                Text(
                                    "Other accounts can't show the allow prompt. Share this connection so the app there can connect too.",
                                    color = Text2, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            SoftButton("Share with other accounts", tint = Amber) { NFI.shareKey() }
                        }
                    }
                }

                if (showSteps) {
                    Spacer(Modifier.height(26.dp))
                    Heading("First time? Pair with a code")
                    Step(1, "Turn on developer mode", "In the Meta Horizon phone app, open your headset's settings and switch on Developer Mode. Skip this if it's already on.")
                    Step(2, "Turn on wireless debugging", "On the headset, go to Settings, System, Developer and switch on Wireless debugging.") {
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            SoftButton("Open Android settings", tint = Amber) { openAndroidSettings(ctx) }
                            Text("Then Launch app, System, Developer.", color = Text3, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                    Step(3, "Enter the code", "Tap \"Pair device with pairing code\". Type the 6-digit code it shows into the box and press Pair. That's it — no port, no extra steps.") {
                        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            field("6-digit code", pairCode, Modifier.weight(1f), numeric = true) { pairCode = it.filter(Char::isDigit).take(6) }
                            FillButton("Pair", enabled = pairCode.length == 6) { NFI.pairWithCode(pairCode) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            Column(Modifier.weight(1f).fillMaxHeight()) {
                Heading("Log")
                Text("Pick how to inject — Gadget or a frida-server — in the Frida tab.", color = Text3, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 12.dp))
                Console(Modifier.weight(1f), "Log")
            }
        }
    }
}

/* -------------------------------- FRIDA -------------------------------- */

@Composable
private fun FridaScreen() {
    val ctx = LocalContext.current
    // Server presets. Normal = stock frida-server; Tiramisu = its tmsvc on 29817; else Custom.
    val presets = listOf(Triple("Normal", 27042, "frida-server"), Triple("Tiramisu", 29817, "tmsvc"))
    var custom by rememberSaveable { mutableStateOf(presets.none { it.second == NFI.serverPort && it.third == NFI.serverName }) }
    val preset = if (custom) "Custom" else presets.first { it.second == NFI.serverPort && it.third == NFI.serverName }.first
    var port by rememberSaveable { mutableStateOf(NFI.serverPort.toString()) }
    var name by rememberSaveable { mutableStateOf(NFI.serverName) }
    LaunchedEffect(Unit) { NFI.autoDetectServer() }
    LaunchedEffect(NFI.serverName, NFI.serverPort) {
        custom = presets.none { it.second == NFI.serverPort && it.third == NFI.serverName }
        port = NFI.serverPort.toString(); name = NFI.serverName
    }

    val pickInject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        NFI.installInject(bytes)
    }

    Page("Frida") {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Heading("How to inject")
                ModeRow("Gadget", "No root. The game APK is repacked with frida-gadget (Patch tab).", NFI.mode == "gadget") { NFI.mode = "gadget" }
                Spacer(Modifier.height(8.dp))
                ModeRow("Server", "Injects with root (su) — KernelSU, Magisk or Tiramisu. No APK repack.", NFI.mode == "root") { NFI.mode = "root" }

                if (NFI.mode == "root") {
                    Spacer(Modifier.height(20.dp))
                    Heading("frida-server")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (presets.map { it.first } + "Custom").forEach { p ->
                            Seg(p, preset == p) {
                                if (p == "Custom") custom = true
                                else presets.first { it.first == p }.let { (_, pr, nm) ->
                                    custom = false; NFI.serverPort = pr; NFI.serverName = nm; port = pr.toString(); name = nm
                                }
                            }
                        }
                    }
                    if (preset == "Custom") {
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            field("Port", port, Modifier.weight(1f), numeric = true) {
                                port = it.filter(Char::isDigit).take(5); port.toIntOrNull()?.let { p -> NFI.serverPort = p }
                            }
                            field("Process name", name, Modifier.weight(1.4f)) { name = it.trim(); if (name.isNotBlank()) NFI.serverName = name }
                        }
                    }
                    Text(
                        "With root (su), injection is local and works with any frida-server — renamed or on any port, like Tiramisu's tmsvc on 29817. Without su, only a stock frida-server on port 27042 can be reached.",
                        color = Text3, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 12.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SoftButton("Install frida-inject") { NFI.downloadInject() }
                        QuietButton("From file") { pickInject.launch(arrayOf("*/*")) }
                    }
                    Text(NFI.INJECT_BIN, color = Text3, fontSize = 12.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
                Spacer(Modifier.height(18.dp))
                SoftButton("Check my setup", Modifier.fillMaxWidth()) { NFI.checks() }
                Spacer(Modifier.height(8.dp))
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Heading("Log")
                Console(Modifier.weight(1f), "Log")
            }
        }
    }
}

@Composable private fun Step(n: Int, title: String, body: String, extra: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        Text("$n", color = Amber, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.width(30.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Text1, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Text(body, color = Text2, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 2.dp))
            extra()
        }
    }
}

@Composable private fun ModeRow(title: String, body: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (selected) Amber.copy(alpha = 0.10f) else Surf)
            .then(if (selected) Modifier.border(BorderStroke(2.dp, Amber.copy(alpha = 0.8f)), shape) else Modifier)
            .press(shape) { onClick() }.padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick, colors = RadioButtonDefaults.colors(selectedColor = Amber, unselectedColor = Text3))
        Column(Modifier.padding(start = 4.dp, end = 10.dp)) {
            Text(title, color = Text1, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(body, color = Text2, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}

/* -------------------------------- ABOUT -------------------------------- */

@Composable
private fun AboutScreen() {
    val ctx = LocalContext.current
    Page("About") {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Image(painterResource(R.drawable.logo), "NativeFridaInjector", Modifier.size(88.dp).clip(RoundedCornerShape(24.dp)))
            Spacer(Modifier.height(18.dp))
            Text("NativeFridaInjector", color = Text1, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("Version ${Updater.currentVersion(ctx)}", color = Text3, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(28.dp))
            Text("Made by ${NFI.DISCORD_NAME}", color = Text1, fontSize = 18.sp)
            Spacer(Modifier.height(10.dp))
            SelectionContainer {
                Text(
                    "Discord  ${NFI.DISCORD_NAME}  ${NFI.DISCORD_ID}", fontFamily = Mono, fontSize = 14.sp, color = Text2,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Surf).padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            Spacer(Modifier.height(36.dp))
            Text("Only use this on apps and devices you own or are allowed to test.", fontSize = 14.sp, color = Text3, textAlign = TextAlign.Center)
        }
    }
}

/* ------------------------------- terminal ------------------------------ */

@Composable
private fun TerminalScreen() {
    var input by rememberSaveable { mutableStateOf("") }
    var asRoot by rememberSaveable { mutableStateOf(false) }
    var confirmSu by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(NFI.termLog.size) { scroll.animateScrollTo(scroll.maxValue) }

    fun run() { val c = input.trim(); if (c.isNotEmpty() && NFI.connected) { NFI.term(c, asRoot && NFI.rootGranted); input = "" } }

    Page("Terminal", actions = {
        if (NFI.rootGranted) {
            Text("root", color = Amber, fontSize = 14.sp)
            Switch(checked = asRoot, onCheckedChange = { asRoot = it }, colors = switchColors())
        }
        SoftButton(if (NFI.rootGranted) "SU ✓" else "SU", tint = if (NFI.rootGranted) Sage else Warn) { confirmSu = true }
        QuietButton("Clear") { NFI.clearTerm() }
    }) {
        Column(
            Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Sink)
                .padding(14.dp).verticalScroll(scroll),
        ) {
            if (NFI.termLog.isEmpty()) Text(
                "Runs shell commands on the headset over adb. Tap SU to grant root, then flip \"root\" to run as superuser.",
                color = Text3, fontSize = 14.sp, fontFamily = Mono, lineHeight = 20.sp,
            )
            NFI.termLog.forEach { line ->
                Text(
                    line, fontSize = 13.sp, fontFamily = Mono, lineHeight = 18.sp,
                    color = when {
                        line.startsWith("[!]") -> Danger
                        line.startsWith("$ ") || line.startsWith("# ") -> Amber
                        else -> Text2
                    },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            field(if (asRoot && NFI.rootGranted) "# command" else "$ command", input, Modifier.weight(1f), leading = Icons.AutoMirrored.Filled.KeyboardArrowRight) { input = it }
            Spacer(Modifier.width(10.dp))
            FillButton("Run", enabled = NFI.connected && input.isNotBlank(), icon = Icons.Filled.PlayArrow) { run() }
        }
        if (!NFI.connected) Text("Connect in Setup first.", color = Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    }

    if (confirmSu) AlertDialog(
        onDismissRequest = { confirmSu = false }, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("Grant superuser?", color = Danger, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This asks the headset to give the injector's adb session root (su). Root can read, change or brick " +
                    "anything on the device — only grant it if you understand the risk. You'll still approve the prompt in your root manager.",
                color = Text2, fontSize = 15.sp, lineHeight = 22.sp,
            )
        },
        confirmButton = { FillButton("Grant root") { confirmSu = false; NFI.requestRoot() } },
        dismissButton = { QuietButton("Cancel") { confirmSu = false } },
    )
}

/* ------------------------------- settings ------------------------------ */

@Composable
private fun SettingsScreen() {
    val ctx = LocalContext.current
    fun open(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    val swatches = listOf(0xFFE8A951, 0xFF93BC8F, 0xFF6FA8E0, 0xFFC98FE0, 0xFFE07A6F, 0xFF5FC9B0, 0xFFE0C15A, 0xFFB0B4BC).map { it.toInt() }

    Page("Settings") {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Heading("Accent colour")
            Card(Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    swatches.forEach { argb ->
                        val sel = NFI.accent == argb
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(Color(argb))
                                .then(if (sel) Modifier.border(BorderStroke(3.dp, Text1), CircleShape) else Modifier)
                                .press(CircleShape) { NFI.accent = argb },
                        )
                    }
                }
                if (NFI.accent != NFI.DEFAULT_ACCENT) {
                    Spacer(Modifier.height(12.dp))
                    QuietButton("Reset to default") { NFI.accent = NFI.DEFAULT_ACCENT }
                }
            }

            Spacer(Modifier.height(18.dp))
            Heading("Links")
            Card(Modifier.fillMaxWidth(), pad = 6.dp) {
                SettingRow("GitHub repo", "Source, releases and issues") { open(NFI.REPO_URL) }
                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Line)
                SettingRow("Discord — ${NFI.DISCORD_NAME}", "Help, scripts and updates") { open("https://discord.com/users/${NFI.DISCORD_ID}") }
            }

            Spacer(Modifier.height(18.dp))
            Heading("Console")
            Card(Modifier.fillMaxWidth(), pad = 6.dp) {
                SettingRow("Clear console output", "Wipes the Output log") { NFI.clearLog() }
            }

            Spacer(Modifier.height(18.dp))
            Text("NativeFridaInjector ${Updater.currentVersion(ctx)} · by ${NFI.DISCORD_NAME}", color = Text3, fontSize = 13.sp)
        }
    }
}

@Composable private fun SettingRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().press(RoundedCornerShape(12.dp)) { onClick() }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Text1, fontSize = 16.sp)
            Text(subtitle, color = Text3, fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Text3, modifier = Modifier.size(22.dp))
    }
}

/* -------------------------------- update ------------------------------- */

@Composable
private fun UpdateDialog(rel: Updater.Release, onUpdate: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater, containerColor = Surf, shape = RoundedCornerShape(22.dp),
        title = { Text("${rel.tag} is out", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            if (rel.notes.isNotBlank()) Text(
                rel.notes.take(600), color = Text2, fontSize = 14.sp, lineHeight = 20.sp,
                modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { FillButton("Update") { onUpdate() } },
        dismissButton = { QuietButton("Later") { onLater() } },
    )
}

/* -------------------------------- util --------------------------------- */


private fun queryName(ctx: android.content.Context, uri: Uri): String {
    var name = uri.lastPathSegment ?: "script.js"
    runCatching {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
        }
    }
    return name
}

/**
 * Quest routes settings intents (ACTION_SETTINGS and even the app-details action) to
 * Meta's Horizon settings. So resolve the app-details handlers and pin the one in the
 * AOSP com.android.settings package (Singularity's pre-root method): that opens real
 * Android's App-info page, where "Launch app" enters AOSP Settings -> Developer options.
 */
private fun openAndroidSettings(ctx: android.content.Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:com.android.settings"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ctx.packageManager.queryIntentActivities(intent, 0)
        .firstOrNull { it.activityInfo.packageName == "com.android.settings" }
        ?.let { intent.setClassName(it.activityInfo.packageName, it.activityInfo.name) }
    runCatching { ctx.startActivity(intent) }
        .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}
