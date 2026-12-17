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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* --- warm graphite palette: amber = action, sage = connected/log, no gradients --- */

private val Amber = Color(0xFFE2A64E)   // interactive / active / primary
private val Sage = Color(0xFF8FB98C)    // connected / success
private val Term = Color(0xFFA4B79A)    // console text
private val Warn = Color(0xFFD98A4E)    // caution
private val Danger = Color(0xFFD9756B)  // destructive / error
private val Bg = Color(0xFF121113)       // app background
private val Panel = Color(0xFF1A181B)    // card surface
private val PanelHi = Color(0xFF232025)  // raised / hover
private val Line = Color(0xFF302C32)     // hairline border
private val Text1 = Color(0xFFECEAE6)    // primary text
private val Text2 = Color(0xFF9C978F)    // secondary text
private val Text3 = Color(0xFF635E5A)    // faint text
private val Mono = FontFamily.Monospace

private val Scheme = darkColorScheme(
    primary = Amber, onPrimary = Bg, secondary = Sage, onSecondary = Bg,
    background = Bg, onBackground = Text1, surface = Panel, onSurface = Text1,
    surfaceVariant = PanelHi, onSurfaceVariant = Text2, error = Danger, outline = Line,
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

private enum class Tab(val label: String) { RUN("Run"), SCRIPTS("Scripts"), APPS("Apps"), SETUP("Setup"), CREDITS("Credits") }

/* -------------------------------- shell -------------------------------- */

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(if (NFI.connected) Tab.RUN else Tab.SETUP) }
    LaunchedEffect(Unit) { runCatching { Updater.check(ctx) } }

    Row(Modifier.fillMaxSize().background(Bg)) {
        Rail(tab) { tab = it }
        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 24.dp)) {
            when (tab) {
                Tab.RUN -> RunScreen { tab = it }
                Tab.SCRIPTS -> ScriptsScreen()
                Tab.APPS -> AppsScreen()
                Tab.SETUP -> SetupScreen()
                Tab.CREDITS -> CreditsScreen()
            }
        }
    }
    Updater.pending?.let { rel ->
        UpdateDialog(rel, onUpdate = { Updater.pending = null; scope.launch { rel.apkUrl?.let { Updater.downloadAndInstall(ctx, it) } } }) { Updater.pending = null }
    }
}

@Composable
private fun Rail(current: Tab, onSelect: (Tab) -> Unit) {
    Column(
        Modifier.fillMaxHeight().width(124.dp).background(Panel).border(BorderStroke(1.dp, Line)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(20.dp))
        Image(painterResource(R.drawable.logo), "NFI", Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).border(BorderStroke(1.dp, Line), RoundedCornerShape(11.dp)))
        Spacer(Modifier.height(10.dp))
        Text("NFI", color = Text2, fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 4.sp)
        Spacer(Modifier.height(24.dp))
        Tab.entries.forEach { t ->
            val sel = current == t
            Row(
                Modifier.fillMaxWidth().height(42.dp)
                    .then(if (sel) Modifier.background(PanelHi) else Modifier)
                    .clickable { onSelect(t) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(if (sel) Amber else Color.Transparent))
                Spacer(Modifier.width(15.dp))
                Text(
                    t.label.uppercase(), fontFamily = Mono, fontSize = 11.sp, letterSpacing = 1.sp,
                    color = if (sel) Text1 else Text2, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (NFI.connected) Sage else Text3))
            Spacer(Modifier.width(6.dp))
            Text(if (NFI.connected) "LIVE" else "OFF", fontFamily = Mono, fontSize = 10.sp, letterSpacing = 1.sp, color = if (NFI.connected) Sage else Text3)
        }
        if (NFI.busy) { Spacer(Modifier.height(12.dp)); CircularProgressIndicator(Modifier.size(18.dp), color = Amber, strokeWidth = 2.dp) }
        Spacer(Modifier.height(18.dp))
    }
}

/* ----------------------------- shared bits ----------------------------- */

@Composable private fun Header(title: String, sub: String) {
    Column(Modifier.padding(bottom = 20.dp)) {
        Text(title, fontSize = 25.sp, fontWeight = FontWeight.Black, color = Text1, letterSpacing = (-0.5).sp)
        Spacer(Modifier.height(3.dp))
        Text(sub, fontSize = 13.sp, color = Text2, lineHeight = 18.sp)
    }
}

@Composable private fun Section(title: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), fontFamily = Mono, fontSize = 11.sp, letterSpacing = 1.5.sp, color = Text3, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(12.dp))
        HorizontalDivider(Modifier.weight(1f), color = Line)
    }
}

@Composable private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, color = Panel, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable private fun FillButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(9.dp)).background(if (enabled) Amber else PanelHi)
            .clickable(enabled = enabled) { onClick() }.padding(horizontal = 20.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) Bg else Text3, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
}

@Composable private fun SoftButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Text1, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(9.dp)).border(BorderStroke(1.dp, Line), RoundedCornerShape(9.dp))
            .clickable(enabled = enabled) { onClick() }.padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) tint else Text3, fontWeight = FontWeight.Medium, fontSize = 13.sp) }
}

/** compact label/value stat with a leading dot — used for the status strip */
@Composable private fun Stat(label: String, value: String, dot: Color? = null) {
    Column {
        Text(label.uppercase(), fontFamily = Mono, fontSize = 9.sp, letterSpacing = 1.sp, color = Text3)
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dot != null) { Box(Modifier.size(6.dp).clip(CircleShape).background(dot)); Spacer(Modifier.width(5.dp)) }
            Text(value, fontSize = 13.sp, color = Text1, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable private fun StatStrip(stats: List<@Composable () -> Unit>) {
    Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            stats.forEachIndexed { i, s ->
                s()
                if (i < stats.size - 1) Box(Modifier.padding(horizontal = 18.dp).width(1.dp).height(26.dp).background(Line))
            }
        }
    }
}

@Composable private fun field(label: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, modifier = modifier, shape = RoundedCornerShape(9.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Amber, unfocusedBorderColor = Line, cursorColor = Amber,
            focusedLabelColor = Amber, unfocusedLabelColor = Text3,
        ),
    )
}

@Composable private fun Console(modifier: Modifier, label: String = "console") {
    val scroll = rememberScrollState()
    val text = NFI.log.joinToString("\n")
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    Surface(modifier.fillMaxWidth(), color = Color(0xFF0D0C0E), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label.uppercase(), color = Text3, fontSize = 10.sp, fontFamily = Mono, letterSpacing = 1.5.sp)
                Spacer(Modifier.weight(1f))
                Text("${NFI.log.size}", color = Text3, fontSize = 10.sp, fontFamily = Mono)
                Spacer(Modifier.width(14.dp))
                Text("clear", color = Text2, fontSize = 11.sp, modifier = Modifier.clickable { NFI.log.clear() })
            }
            HorizontalDivider(color = Line)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        text.ifEmpty { "// waiting for output" },
                        modifier = Modifier.padding(16.dp).verticalScroll(scroll).fillMaxSize(),
                        fontFamily = Mono, fontSize = 12.sp, color = Term, lineHeight = 18.sp,
                    )
                }
            }
        }
    }
}

/* -------------------------------- RUN ---------------------------------- */

@Composable
private fun RunScreen(goto: (Tab) -> Unit) {
    var editor by remember { mutableStateOf("") }
    val ready = NFI.connected && NFI.target.isNotBlank()

    Column(Modifier.fillMaxSize()) {
        Header("Run", "Launch the game with your scripts loaded, or inject while it's already running.")

        StatStrip(listOf(
            { Stat("status", if (NFI.connected) "live" else "offline", if (NFI.connected) Sage else Danger) },
            { Stat("mode", NFI.mode) },
            { Stat("scripts", "${NFI.scripts.count { it.enabled }}") },
            { Stat("il2cpp", if (NFI.il2cpp) "on" else "off", if (NFI.il2cpp) Amber else null) },
        ))
        Spacer(Modifier.height(14.dp))
        TargetCard { goto(Tab.APPS) }

        if (!ready) {
            Spacer(Modifier.height(14.dp))
            Banner(
                if (!NFI.connected) "Not connected to the headset." else "No target game selected.",
                if (!NFI.connected) "Setup" else "Apps",
            ) { goto(if (!NFI.connected) Tab.SETUP else Tab.APPS) }
        }

        Spacer(Modifier.height(22.dp))
        Section("Executor")
        Text("Runs after your enabled scripts, on every launch or inject.", fontSize = 12.sp, color = Text2, modifier = Modifier.padding(bottom = 8.dp))
        OutlinedTextField(
            editor, { editor = it }, modifier = Modifier.fillMaxWidth().height(116.dp), shape = RoundedCornerShape(10.dp),
            textStyle = TextStyle(fontFamily = Mono, fontSize = 13.sp),
            placeholder = { Text("// console.log('hello from frida');", fontFamily = Mono, color = Text3) },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Amber, unfocusedBorderColor = Line, cursorColor = Amber),
        )

        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            FillButton("Launch", enabled = !NFI.busy) { NFI.launch(editor) }
            SoftButton("Inject", enabled = !NFI.busy) { NFI.execute(editor) }
            SoftButton("Stop", tint = Danger) { NFI.kill() }
            Spacer(Modifier.weight(1f))
            Text("launch spawns · inject attaches", fontSize = 11.sp, color = Text3, fontFamily = Mono)
        }

        Spacer(Modifier.height(18.dp))
        Console(Modifier.weight(1f))
    }
}

@Composable private fun TargetCard(goto: () -> Unit) {
    val ctx = LocalContext.current
    val info = remember(NFI.target) { if (NFI.target.isBlank()) null else appInfo(ctx, NFI.target) }
    Surface(
        Modifier.fillMaxWidth().clickable { goto() }, color = Panel, shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (NFI.target.isBlank()) Line else Amber.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            val icon = info?.icon
            if (icon != null) Image(icon, info.label, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
            else Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(PanelHi).border(BorderStroke(1.dp, Line), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Text("?", color = Text3, fontSize = 20.sp) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("TARGET", color = Text3, fontSize = 9.sp, fontFamily = Mono, letterSpacing = 1.5.sp)
                Spacer(Modifier.height(2.dp))
                Text(info?.label ?: "No app selected", color = Text1, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(NFI.target.ifBlank { "tap to choose a game" }, color = Text2, fontSize = 12.sp, fontFamily = Mono)
            }
            Text("change", color = Amber, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable private fun Banner(text: String, action: String, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = PanelHi, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
        Row(Modifier.padding(start = 16.dp, end = 10.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Warn)); Spacer(Modifier.width(12.dp))
            Text(text, color = Text1, fontSize = 13.sp, modifier = Modifier.weight(1f))
            SoftButton(action, tint = Amber) { onClick() }
        }
    }
}

/* ------------------------------ SCRIPTS -------------------------------- */

@Composable
private fun ScriptsScreen() {
    val ctx = LocalContext.current
    var showUrl by remember { mutableStateOf(false) }

    val pickScript = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val name = queryName(ctx, uri)
        val raw = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        NFI.addScript(name, maybeTranspile(name, raw))
    }
    val pickBridge = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val raw = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        NFI.setIl2cppBridge(if (queryName(ctx, uri).endsWith(".ts", true)) TsStripper.strip(raw) else raw)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Scripts", "Loaded top to bottom. Toggle any on or off. .ts is transpiled automatically.")

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 18.dp)) {
            FillButton("Add file") { pickScript.launch(arrayOf("*/*")) }
            SoftButton("Add from URL") { showUrl = true }
        }

        Section("Library")
        if (NFI.scripts.isEmpty())
            Panel { Text("No scripts yet. Add a .js / .ts file, or paste a Pastebin / GitHub raw link.", color = Text2, fontSize = 13.sp) }
        NFI.scripts.forEachIndexed { i, s -> ScriptRow(i, s, NFI.scripts.size) }

        Spacer(Modifier.height(24.dp))
        Section("Unity · IL2CPP")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = NFI.il2cpp, onCheckedChange = { NFI.il2cpp = it }, colors = switchColors())
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Include frida-il2cpp-bridge", color = Text1, fontWeight = FontWeight.SemiBold)
                    Text("Prepended before every script.", color = Text2, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Callout("Only works when the game's IL2CPP symbols match the bridge build. If the app ships different, stripped or obfuscated symbols, resolution fails — that's expected, not a bug.")
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SoftButton("Set bridge .js") { pickBridge.launch(arrayOf("*/*")) }
                StatusText(if (NFI.il2cppReady) "bridge set" else "no bridge file", if (NFI.il2cppReady) Sage else Text3)
            }
            Text("Supply the compiled bridge: npm i frida-il2cpp-bridge, then frida-compile.", color = Text3, fontSize = 11.sp, fontFamily = Mono, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showUrl) AddUrlDialog { showUrl = false }
}

@Composable private fun Callout(text: String) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(Warn.copy(alpha = 0.08f)).border(BorderStroke(1.dp, Warn.copy(alpha = 0.3f)), RoundedCornerShape(9.dp)).padding(12.dp)) {
        Text("!", color = Warn, fontWeight = FontWeight.Black, fontSize = 13.sp, fontFamily = Mono)
        Spacer(Modifier.width(10.dp))
        Text(text, color = Text2, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable private fun StatusText(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color)); Spacer(Modifier.width(6.dp))
        Text(text, color = color, fontSize = 12.sp, fontFamily = Mono)
    }
}

@Composable private fun ScriptRow(i: Int, s: Script, total: Int) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), color = Panel, shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, Line)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("%02d".format(i + 1), color = if (s.enabled) Amber else Text3, fontFamily = Mono, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, color = if (s.enabled) Text1 else Text2, fontWeight = FontWeight.Medium)
                if (s.file.endsWith(".ts", true)) Text("typescript · transpiled", color = Text3, fontSize = 11.sp, fontFamily = Mono)
            }
            Switch(checked = s.enabled, onCheckedChange = { NFI.toggle(i) }, colors = switchColors())
            Spacer(Modifier.width(4.dp))
            Glyph("↑", i > 0) { NFI.move(i, -1) }
            Glyph("↓", i < total - 1) { NFI.move(i, 1) }
            Glyph("✕", true, Danger) { NFI.delete(i) }
        }
    }
}

@Composable private fun Glyph(g: String, enabled: Boolean, tint: Color = Text2, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled) { onClick() }, contentAlignment = Alignment.Center) {
        Text(g, color = if (enabled) tint else Text3, fontSize = 15.sp)
    }
}

@Composable private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Bg, checkedTrackColor = Amber, checkedBorderColor = Amber,
    uncheckedThumbColor = Text3, uncheckedTrackColor = PanelHi, uncheckedBorderColor = Line,
)

@Composable private fun AddUrlDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel, shape = RoundedCornerShape(14.dp),
        title = { Text(if (preview == null) "Add from URL" else "Trust this script?", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            if (preview == null) Column {
                Text("Pastebin, GitHub blob/raw and gist links are converted to raw automatically.", fontSize = 12.sp, color = Text2)
                Spacer(Modifier.height(12.dp))
                field("URL", url, Modifier.fillMaxWidth()) { url = it }
                Spacer(Modifier.height(8.dp))
                field("Name (optional)", name, Modifier.fillMaxWidth()) { name = it }
                if (status.isNotEmpty()) Text(status, color = Danger, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            } else Column {
                Text(NFI.rawUrl(url), fontSize = 12.sp, color = Amber, fontFamily = Mono)
                Spacer(Modifier.height(8.dp))
                Text("This runs inside the target game with your other scripts. Only add code you trust.", fontSize = 12.sp, color = Text2, lineHeight = 17.sp)
                Spacer(Modifier.height(10.dp))
                Surface(color = Color(0xFF0D0C0E), shape = RoundedCornerShape(9.dp), border = BorderStroke(1.dp, Line)) {
                    Text(preview!!.take(1500), modifier = Modifier.padding(12.dp).heightIn(max = 200.dp).verticalScroll(rememberScrollState()), fontFamily = Mono, fontSize = 11.sp, color = Text2, lineHeight = 16.sp)
                }
            }
        },
        confirmButton = {
            if (preview == null) TextButton(enabled = url.isNotBlank(), onClick = {
                status = "Downloading…"
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { NFI.download(url) } }
                        .onSuccess { preview = it }.onFailure { status = "✗ ${it.message}" }
                }
            }) { Text("Download", color = Amber) }
            else TextButton(onClick = {
                val nm = name.ifBlank { NFI.rawUrl(url).substringAfterLast('/') }
                NFI.addScript(nm, maybeTranspile(nm.ifBlank { NFI.rawUrl(url) }, preview!!))
                onDismiss()
            }) { Text("Add & trust", color = Amber, fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Text2) } },
    )
}

/* -------------------------------- APPS --------------------------------- */

@Composable
private fun AppsScreen() {
    val ctx = LocalContext.current
    var launchableOnly by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(launchableOnly) {
        loading = true
        apps = withContext(Dispatchers.IO) { loadApps(ctx, launchableOnly) }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        Header("Apps", "Pick the target game for Launch and Inject.")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp)) {
            field("Search", query, Modifier.weight(1f)) { query = it }
            Spacer(Modifier.width(12.dp))
            FilterChip(
                selected = launchableOnly, onClick = { launchableOnly = !launchableOnly },
                label = { Text(if (launchableOnly) "Launchable" else "All") },
                shape = RoundedCornerShape(9.dp),
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Amber.copy(alpha = 0.18f), selectedLabelColor = Amber),
            )
        }
        if (loading) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber, trackColor = Line); return@Column }
        val filtered = apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            filtered.forEach { app ->
                val sel = app.packageName == NFI.target
                Surface(
                    Modifier.fillMaxWidth().padding(bottom = 7.dp).clickable { runCatching { NFI.target = app.packageName } },
                    color = if (sel) Amber.copy(alpha = 0.10f) else Panel, shape = RoundedCornerShape(11.dp),
                    border = BorderStroke(1.dp, if (sel) Amber.copy(alpha = 0.6f) else Line),
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (app.icon != null) Image(app.icon, app.label, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
                        else Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(PanelHi))
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, color = Text1, fontWeight = FontWeight.Medium)
                            Text(app.packageName, color = Text2, fontSize = 11.sp, fontFamily = Mono)
                        }
                        if (sel) StatusText("selected", Amber) else Text("select", color = Text3, fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/* -------------------------------- SETUP -------------------------------- */

@Composable
private fun SetupScreen() {
    val ctx = LocalContext.current
    var pairPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var connPort by remember { mutableStateOf("") }

    val pickInject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        NFI.installInject(bytes)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Setup", "Pairs with the headset's own debug bridge — no PC needed. One-time pairing.")

        Surface(
            Modifier.fillMaxWidth().padding(bottom = 20.dp),
            color = if (NFI.connected) Sage.copy(alpha = 0.08f) else Panel,
            shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, if (NFI.connected) Sage.copy(alpha = 0.5f) else Line),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (NFI.connected) Sage else Text3))
                Spacer(Modifier.width(12.dp))
                Text(if (NFI.connected) "Connected — ready to run." else "Not connected. Follow the steps below.", color = Text1, fontWeight = FontWeight.SemiBold)
            }
        }

        Step(1, "Enable developer mode", "In the Meta Quest phone app: Menu → Devices → your headset → Developer Mode → On. (Skip if already on.)")
        Step(2, "Open Wireless debugging", "On the headset: Settings → System → Developer → turn on Wireless debugging.")
        Step(3, "Open the pairing dialog", "Tap \"Pair device with pairing code\". Note the port and the 6-digit code.")

        Row(Modifier.padding(start = 40.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton("Open Android Settings", tint = Amber) { openAndroidSettings(ctx) }
            Text("tap \"Launch app\" there, then System → Developer", color = Text3, fontSize = 12.sp)
        }

        StepCard(4, "Pair", "One time only. Enter the pairing port + code from step 3.") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                field("Pair port", pairPort, Modifier.weight(1f)) { pairPort = it }
                field("Code", pairCode, Modifier.weight(1f)) { pairCode = it }
                FillButton("Pair", enabled = !NFI.busy && pairPort.isNotBlank() && pairCode.isNotBlank()) {
                    pairPort.toIntOrNull()?.let { p -> NFI.task("Pair") { NFI.pair(p, pairCode) } }
                }
            }
        }

        StepCard(5, "Connect", "Back on Wireless debugging, read the device's port (a different number) and connect.") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                field("Connect port", connPort, Modifier.weight(1f)) { connPort = it }
                FillButton("Connect", enabled = !NFI.busy) { NFI.task("Connect") { NFI.connect(connPort.toIntOrNull()) } }
                SoftButton("Auto", enabled = !NFI.busy) { NFI.task("Auto-connect") { NFI.connect(null) } }
            }
        }

        Spacer(Modifier.height(10.dp))
        Section("Injection mode")
        Panel {
            ModeRow("frida-gadget", "No root. Use an APK repacked with frida-gadget.", NFI.mode == "gadget") { NFI.mode = "gadget" }
            Spacer(Modifier.height(8.dp))
            ModeRow("root", "frida-inject via su — the frida-server / rooted path.", NFI.mode == "root") { NFI.mode = "root" }
            if (NFI.mode == "root") {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SoftButton("Install frida-inject", enabled = !NFI.busy) { pickInject.launch(arrayOf("*/*")) }
                    Text(NFI.INJECT_BIN, color = Text3, fontSize = 11.sp, fontFamily = Mono)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        SoftButton("Run environment checks", enabled = !NFI.busy && NFI.connected) { NFI.checks() }
        Spacer(Modifier.height(14.dp))
        Console(Modifier.height(170.dp), "setup log")
        Spacer(Modifier.height(8.dp))
    }
}

@Composable private fun Step(n: Int, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        NumberDot(n, false)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = Text1, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(2.dp))
            Text(body, color = Text2, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable private fun StepCard(n: Int, title: String, body: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        NumberDot(n, true)
        Spacer(Modifier.width(14.dp))
        Panel(Modifier.weight(1f)) {
            Text(title, color = Text1, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(body, color = Text2, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp))
            content()
        }
    }
}

@Composable private fun NumberDot(n: Int, strong: Boolean) {
    Box(
        Modifier.size(28.dp).clip(CircleShape).then(if (strong) Modifier.background(Amber) else Modifier.border(BorderStroke(1.dp, Line), CircleShape)),
        contentAlignment = Alignment.Center,
    ) { Text("$n", color = if (strong) Bg else Text2, fontWeight = FontWeight.Bold, fontSize = 13.sp, fontFamily = Mono) }
}

@Composable private fun ModeRow(title: String, body: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clickable { onClick() },
        color = if (selected) Amber.copy(alpha = 0.08f) else Color.Transparent,
        shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, if (selected) Amber.copy(alpha = 0.55f) else Line),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, onClick, colors = RadioButtonDefaults.colors(selectedColor = Amber, unselectedColor = Text3))
            Spacer(Modifier.width(8.dp))
            Column {
                Text(title, color = Text1, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                Text(body, color = Text2, fontSize = 12.sp)
            }
        }
    }
}

/* ------------------------------- CREDITS ------------------------------- */

@Composable
private fun CreditsScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.logo), "NativeFridaInjector", Modifier.size(80.dp).clip(RoundedCornerShape(22.dp)).border(BorderStroke(1.dp, Line), RoundedCornerShape(22.dp)))
        Spacer(Modifier.height(18.dp))
        Text("NativeFridaInjector", color = Text1, fontSize = 26.sp, fontWeight = FontWeight.Black)
        Text("a frida executor for quest 3", color = Text2, fontSize = 13.sp, fontFamily = Mono)
        Spacer(Modifier.height(30.dp))
        Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Line)) {
            Column(Modifier.padding(horizontal = 44.dp, vertical = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("MADE BY", color = Text3, fontSize = 10.sp, fontFamily = Mono, letterSpacing = 2.sp)
                Spacer(Modifier.height(6.dp))
                Text(NFI.DISCORD_NAME, fontSize = 24.sp, fontWeight = FontWeight.Black, color = Amber)
                Spacer(Modifier.height(18.dp))
                Text("DISCORD", color = Text3, fontSize = 10.sp, fontFamily = Mono, letterSpacing = 2.sp)
                Spacer(Modifier.height(6.dp))
                Surface(color = Color(0xFF0D0C0E), shape = RoundedCornerShape(9.dp), border = BorderStroke(1.dp, Line)) {
                    SelectionContainer { Text("${NFI.DISCORD_NAME}  ·  ${NFI.DISCORD_ID}", fontFamily = Mono, fontSize = 13.sp, color = Text1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)) }
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("v${Updater.currentVersion(ctx)}", color = Text3, fontSize = 12.sp, fontFamily = Mono)
            SoftButton("Check for updates") { scope.launch { runCatching { Updater.check(ctx) } } }
        }
        Spacer(Modifier.height(20.dp))
        Text("For use only on apps & devices you own or are authorised to test.", fontSize = 11.sp, color = Text3, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 40.dp))
    }
}

/* -------------------------------- update ------------------------------- */

@Composable
private fun UpdateDialog(rel: Updater.Release, onUpdate: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater, containerColor = Panel, shape = RoundedCornerShape(14.dp),
        title = { Text("Update available", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("${rel.tag} is ready to install.", color = Text1, fontSize = 14.sp)
                if (rel.notes.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Surface(color = Color(0xFF0D0C0E), shape = RoundedCornerShape(9.dp), border = BorderStroke(1.dp, Line)) {
                        Text(rel.notes.take(600), modifier = Modifier.padding(12.dp).heightIn(max = 180.dp).verticalScroll(rememberScrollState()), color = Text2, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onUpdate) { Text("Update now", color = Amber, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onLater) { Text("Later", color = Text2) } },
    )
}

/* -------------------------------- util --------------------------------- */

private fun maybeTranspile(name: String, code: String): String =
    if (name.endsWith(".ts", true)) TsStripper.strip(code) else code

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
