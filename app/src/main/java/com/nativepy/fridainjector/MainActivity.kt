package com.nativepy.fridainjector

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* ---------------------------- design tokens ---------------------------- */

private val Violet = Color(0xFF9D6BFF)
private val Cyan = Color(0xFF28E0C4)
private val Warn = Color(0xFFFFC46B)
private val Danger = Color(0xFFFF5C7A)
private val Ink = Color(0xFF07060D)        // app background base
private val Panel = Color(0xFF14121F)      // card surface
private val PanelHi = Color(0xFF1C1930)    // raised surface
private val Line = Color(0xFF2A2740)       // hairline border
private val Text1 = Color(0xFFECEAF6)      // primary text
private val Text2 = Color(0xFFA19CC0)      // secondary text
private val Text3 = Color(0xFF6E6992)      // faint text

private val Brand = Brush.linearGradient(listOf(Violet, Cyan))

private val Scheme = darkColorScheme(
    primary = Violet, onPrimary = Color.White,
    secondary = Cyan, onSecondary = Color.Black,
    background = Ink, onBackground = Text1,
    surface = Panel, onSurface = Text1,
    surfaceVariant = PanelHi, onSurfaceVariant = Text2,
    error = Danger, outline = Line,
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

private enum class Tab(val label: String, val glyph: String) {
    RUN("Run", "▶"), SCRIPTS("Scripts", "{ }"), APPS("Apps", "▦"),
    SETUP("Setup", "⚙"), CREDITS("Credits", "✦")
}

/* -------------------------------- shell -------------------------------- */

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(if (NFI.connected) Tab.RUN else Tab.SETUP) }
    LaunchedEffect(Unit) { runCatching { Updater.check(ctx) } }

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF120C22), Ink, Color(0xFF0A0710)))
        )
    ) {
        Row(Modifier.fillMaxSize()) {
            Rail(tab) { tab = it }
            Box(Modifier.weight(1f).fillMaxHeight().padding(20.dp)) {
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
}

@Composable
private fun UpdateDialog(rel: Updater.Release, onUpdate: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater, containerColor = Panel,
        icon = { Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Brand), contentAlignment = Alignment.Center) { Text("↑", color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp) } },
        title = { Text("Update available", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("${rel.tag} is ready to install.", color = Text1, fontSize = 14.sp)
                if (rel.notes.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(color = Color(0xFF060510), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
                        Text(rel.notes.take(600), modifier = Modifier.padding(12.dp).heightIn(max = 180.dp).verticalScroll(rememberScrollState()), color = Text2, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onUpdate) { Text("Update now", color = Cyan, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onLater) { Text("Later", color = Text2) } },
    )
}

@Composable
private fun Rail(current: Tab, onSelect: (Tab) -> Unit) {
    Column(
        Modifier.fillMaxHeight().width(96.dp).background(Color(0xFF0D0B16))
            .border(BorderStroke(1.dp, Line)).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Brand), contentAlignment = Alignment.Center) {
            Text("N", color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp)
        }
        Spacer(Modifier.height(4.dp))
        Text("NFI", style = TextStyle(brush = Brand), fontWeight = FontWeight.Black, fontSize = 13.sp)
        Spacer(Modifier.height(16.dp))
        Tab.entries.forEach { t ->
            val sel = current == t
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                    .clickable { onSelect(t) }
                    .then(if (sel) Modifier.background(Violet.copy(alpha = 0.16f)) else Modifier)
                    .padding(vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(t.glyph, fontSize = 17.sp, color = if (sel) Cyan else Text2, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(t.label, fontSize = 10.sp, color = if (sel) Text1 else Text3, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
            }
        }
        Spacer(Modifier.weight(1f))
        Dot(NFI.connected)
        if (NFI.busy) {
            Spacer(Modifier.height(10.dp))
            CircularProgressIndicator(Modifier.size(20.dp), color = Cyan, strokeWidth = 2.dp)
        }
    }
}

@Composable private fun Dot(ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Cyan else Danger))
        Spacer(Modifier.width(5.dp))
        Text(if (ok) "live" else "off", fontSize = 10.sp, color = if (ok) Cyan else Danger)
    }
}

/* ----------------------------- shared bits ----------------------------- */

@Composable private fun Header(title: String, sub: String) {
    Column(Modifier.padding(bottom = 16.dp)) {
        Text(title, fontSize = 27.sp, fontWeight = FontWeight.Black, color = Text1)
        Spacer(Modifier.height(2.dp))
        Text(sub, fontSize = 13.sp, color = Text2)
    }
}

@Composable private fun Section(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
        Box(Modifier.width(3.dp).height(16.dp).clip(RoundedCornerShape(2.dp)).background(Brand))
        Spacer(Modifier.width(8.dp))
        Text(title, fontWeight = FontWeight.Bold, color = Text1, fontSize = 15.sp)
    }
}

@Composable private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, color = Panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable private fun GradientButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(13.dp))
            .background(if (enabled) Brand else Brush.linearGradient(listOf(Color(0xFF26243A), Color(0xFF26243A))))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 22.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) Color.White else Text3, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
}

@Composable private fun SoftButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Text1, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(13.dp)).background(PanelHi).border(BorderStroke(1.dp, Line), RoundedCornerShape(13.dp))
            .clickable(enabled = enabled) { onClick() }.padding(horizontal = 18.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) tint else Text3, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
}

@Composable private fun Pill(text: String, color: Color, filled: Boolean = false) {
    Surface(
        color = if (filled) color.copy(alpha = 0.18f) else Color(0xFF0C0A16),
        shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
    ) { Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)) }
}

@Composable private fun field(label: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, modifier = modifier, shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Violet, unfocusedBorderColor = Line, cursorColor = Cyan,
            focusedLabelColor = Cyan, unfocusedLabelColor = Text3,
        ),
    )
}

@Composable private fun Console(modifier: Modifier, label: String = "Console") {
    val scroll = rememberScrollState()
    val text = NFI.log.joinToString("\n")
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    Surface(modifier.fillMaxWidth(), color = Color(0xFF060510), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Line)) {
        Column {
            Row(Modifier.fillMaxWidth().background(Color(0xFF0C0A16)).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(Danger)); Spacer(Modifier.width(5.dp))
                Box(Modifier.size(7.dp).clip(CircleShape).background(Warn)); Spacer(Modifier.width(5.dp))
                Box(Modifier.size(7.dp).clip(CircleShape).background(Cyan))
                Spacer(Modifier.width(12.dp))
                Text(label, color = Text2, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.weight(1f))
                Text("${NFI.log.size} lines", color = Text3, fontSize = 11.sp)
                Spacer(Modifier.width(10.dp))
                Text("clear", color = Cyan, fontSize = 11.sp, modifier = Modifier.clickable { NFI.log.clear() })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        text.ifEmpty { "// output will appear here…" },
                        modifier = Modifier.padding(14.dp).verticalScroll(scroll).fillMaxSize(),
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Cyan, lineHeight = 17.sp,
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
        Header("Run", "Launch the game with your scripts, or inject while it's already running.")

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            Pill(if (NFI.connected) "● connected" else "○ not connected", if (NFI.connected) Cyan else Danger, true)
            Pill("mode · ${NFI.mode}", Violet, true)
            Pill("${NFI.scripts.count { it.enabled }} enabled", Text2)
            if (NFI.il2cpp) Pill("il2cpp", Warn, true)
        }

        TargetCard { goto(Tab.APPS) }
        Spacer(Modifier.height(14.dp))

        if (!ready) Banner(
            if (!NFI.connected) "Not connected to the headset yet." else "No target game selected.",
            if (!NFI.connected) "Open Setup" else "Pick an app",
        ) { goto(if (!NFI.connected) Tab.SETUP else Tab.APPS) }

        Spacer(Modifier.height(if (ready) 0.dp else 14.dp))
        Section("Executor")
        Text("Optional — code typed here runs after your enabled scripts, every Launch / Execute.", fontSize = 12.sp, color = Text2, modifier = Modifier.padding(bottom = 8.dp))
        OutlinedTextField(
            editor, { editor = it }, modifier = Modifier.fillMaxWidth().height(120.dp), shape = RoundedCornerShape(12.dp),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
            placeholder = { Text("// console.log('hello from frida');", fontFamily = FontFamily.Monospace, color = Text3) },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Violet, unfocusedBorderColor = Line, cursorColor = Cyan),
        )

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            GradientButton("▶  Launch", enabled = !NFI.busy) { NFI.launch(editor) }
            SoftButton("⟲  Execute", enabled = !NFI.busy) { NFI.execute(editor) }
            SoftButton("■  Stop", tint = Danger) { NFI.kill() }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("spawns a fresh game", fontSize = 11.sp, color = Text3, modifier = Modifier.widthIn(min = 90.dp))
            Text("injects the running one", fontSize = 11.sp, color = Text3)
        }

        Spacer(Modifier.height(16.dp))
        Console(Modifier.weight(1f))
    }
}

@Composable private fun TargetCard(goto: () -> Unit) {
    val ctx = LocalContext.current
    val info = remember(NFI.target) { if (NFI.target.isBlank()) null else appInfo(ctx, NFI.target) }
    Surface(
        Modifier.fillMaxWidth().clickable { goto() }, color = Panel, shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (NFI.target.isBlank()) Line else Violet.copy(alpha = 0.45f)),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val icon = info?.icon
            if (icon != null) Image(icon, info.label, Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)))
            else Box(Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(PanelHi), contentAlignment = Alignment.Center) { Text("?", color = Text3, fontSize = 20.sp) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("TARGET", color = Text3, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(info?.label ?: "No app selected", color = Text1, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(NFI.target.ifBlank { "tap to choose a game" }, color = Text2, fontSize = 12.sp)
            }
            Text("Change ›", color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable private fun Banner(text: String, action: String, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = Warn.copy(alpha = 0.10f), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Warn.copy(alpha = 0.4f))) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("⚠", fontSize = 16.sp); Spacer(Modifier.width(10.dp))
            Text(text, color = Text1, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(action, color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onClick() })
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
        Header("Scripts", "Loaded top → bottom. Toggle any on or off. .ts is transpiled automatically.")

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            GradientButton("+  File (.js / .ts)") { pickScript.launch(arrayOf("*/*")) }
            SoftButton("+  From URL") { showUrl = true }
        }

        if (NFI.scripts.isEmpty())
            Panel { Text("No scripts yet. Add a .js/.ts file or paste a Pastebin / GitHub raw link.", color = Text2, fontSize = 13.sp) }
        NFI.scripts.forEachIndexed { i, s -> ScriptRow(i, s, NFI.scripts.size) }

        Spacer(Modifier.height(18.dp))
        Section("Unity · IL2CPP")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = NFI.il2cpp, onCheckedChange = { NFI.il2cpp = it }, colors = switchColors())
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Include frida-il2cpp-bridge", color = Text1, fontWeight = FontWeight.SemiBold)
                    Text("Prepended before every script.", color = Text2, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Surface(color = Warn.copy(alpha = 0.09f), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Warn.copy(alpha = 0.35f))) {
                Text(
                    "⚠  Only works when the game's IL2CPP symbols match the bridge build. If the app ships different, " +
                        "stripped or obfuscated symbols, resolution fails — that's expected, not a bug.",
                    color = Warn, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(12.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SoftButton("Set bridge .js") { pickBridge.launch(arrayOf("*/*")) }
                Pill(if (NFI.il2cppReady) "✓ bridge set" else "no bridge file", if (NFI.il2cppReady) Cyan else Danger)
            }
            Text("Supply the compiled bridge: npm i frida-il2cpp-bridge, then frida-compile.", color = Text3, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showUrl) AddUrlDialog { showUrl = false }
}

@Composable private fun ScriptRow(i: Int, s: Script, total: Int) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), color = Panel, shape = RoundedCornerShape(13.dp), border = BorderStroke(1.dp, if (s.enabled) Violet.copy(alpha = 0.4f) else Line)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(if (s.enabled) Violet.copy(alpha = 0.22f) else PanelHi), contentAlignment = Alignment.Center) {
                Text("${i + 1}", color = if (s.enabled) Cyan else Text3, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, color = Text1, fontWeight = FontWeight.Medium)
                if (s.file.endsWith(".ts", true)) Text("TypeScript (transpiled)", color = Warn, fontSize = 11.sp)
            }
            Switch(checked = s.enabled, onCheckedChange = { NFI.toggle(i) }, colors = switchColors())
            Glyph("↑", i > 0) { NFI.move(i, -1) }
            Glyph("↓", i < total - 1) { NFI.move(i, 1) }
            Glyph("✕", true, Danger) { NFI.delete(i) }
        }
    }
}

@Composable private fun Glyph(g: String, enabled: Boolean, tint: Color = Text2, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).clickable(enabled = enabled) { onClick() }, contentAlignment = Alignment.Center) {
        Text(g, color = if (enabled) tint else Text3, fontSize = 16.sp)
    }
}

@Composable private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White, checkedTrackColor = Violet, checkedBorderColor = Violet,
    uncheckedThumbColor = Text3, uncheckedTrackColor = PanelHi, uncheckedBorderColor = Line,
)

@Composable private fun AddUrlDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text(if (preview == null) "Add script from URL" else "⚠  Are you sure?", color = Text1, fontWeight = FontWeight.Bold) },
        text = {
            if (preview == null) Column {
                Text("Pastebin, GitHub blob/raw and gist links are converted to raw automatically.", fontSize = 12.sp, color = Text2)
                Spacer(Modifier.height(10.dp))
                field("URL", url, Modifier.fillMaxWidth()) { url = it }
                Spacer(Modifier.height(6.dp))
                field("Name (optional)", name, Modifier.fillMaxWidth()) { name = it }
                if (status.isNotEmpty()) Text(status, color = Danger, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            } else Column {
                Text("This is remote code from:", fontSize = 12.sp, color = Text2)
                Text(NFI.rawUrl(url), fontSize = 12.sp, color = Cyan)
                Text("It runs inside the target game with your other scripts. Only add code you trust.", fontSize = 12.sp, color = Warn, modifier = Modifier.padding(vertical = 8.dp))
                Surface(color = Color(0xFF060510), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
                    Text(preview!!.take(1500), modifier = Modifier.padding(12.dp).heightIn(max = 200.dp).verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Text2)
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
            }) { Text("Download", color = Cyan) }
            else TextButton(onClick = {
                val nm = name.ifBlank { NFI.rawUrl(url).substringAfterLast('/') }
                NFI.addScript(nm, maybeTranspile(nm.ifBlank { NFI.rawUrl(url) }, preview!!))
                onDismiss()
            }) { Text("Add & trust", color = Danger, fontWeight = FontWeight.Bold) }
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
        Header("Apps", "Pick the target game for Launch and Execute.")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
            field("Search apps", query, Modifier.weight(1f)) { query = it }
            Spacer(Modifier.width(12.dp))
            FilterChip(
                selected = launchableOnly, onClick = { launchableOnly = !launchableOnly },
                label = { Text(if (launchableOnly) "Launchable" else "All") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Violet.copy(alpha = 0.25f), selectedLabelColor = Cyan),
            )
        }
        NFI.target.takeIf { it.isNotBlank() }?.let {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                Text("Target:", color = Text2, fontSize = 12.sp); Spacer(Modifier.width(6.dp)); Pill(it, Cyan, true)
            }
        }
        if (loading) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Violet); return@Column }
        val filtered = apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            filtered.forEach { app ->
                val sel = app.packageName == NFI.target
                Surface(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { runCatching { NFI.target = app.packageName } },
                    color = if (sel) Violet.copy(alpha = 0.16f) else Panel, shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(1.dp, if (sel) Violet else Line),
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (app.icon != null) Image(app.icon, app.label, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
                        else Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(PanelHi))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, color = Text1, fontWeight = FontWeight.Medium)
                            Text(app.packageName, color = Text2, fontSize = 11.sp)
                        }
                        if (sel) Pill("✓ selected", Cyan, true) else Text("tap to select", color = Text3, fontSize = 11.sp)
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
        Header("Setup", "Three minutes, once. The headset pairs with its own debug bridge — no PC needed.")

        // connection status hero
        Surface(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            color = if (NFI.connected) Cyan.copy(alpha = 0.10f) else Panel,
            shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, if (NFI.connected) Cyan.copy(alpha = 0.5f) else Line),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(if (NFI.connected) Cyan else Danger))
                Spacer(Modifier.width(12.dp))
                Text(if (NFI.connected) "Connected — you're ready to run." else "Not connected yet. Follow the steps below.", color = Text1, fontWeight = FontWeight.SemiBold)
            }
        }

        Step(1, "Enable developer mode", "In the Meta Quest phone app: Menu → Devices → your headset → Developer Mode → On. (Skip if it's already on.)")
        Step(2, "Open Wireless debugging", "On the headset: Settings → System → Developer → turn on Wireless debugging.")
        Step(3, "Open the pairing dialog", "Tap \"Pair device with pairing code\". Note the port and the 6-digit code it shows.")

        StepCard(4, "Pair", "One time only. Enter the pairing port + code from step 3.") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                field("Pair port", pairPort, Modifier.weight(1f)) { pairPort = it }
                field("Code", pairCode, Modifier.weight(1f)) { pairCode = it }
                GradientButton("Pair", enabled = !NFI.busy && pairPort.isNotBlank() && pairCode.isNotBlank()) {
                    pairPort.toIntOrNull()?.let { p -> NFI.task("Pair") { NFI.pair(p, pairCode) } }
                }
            }
        }

        StepCard(5, "Connect", "Back on the Wireless debugging screen, read the device's port (a different number) and connect.") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                field("Connect port", connPort, Modifier.weight(1f)) { connPort = it }
                GradientButton("Connect", enabled = !NFI.busy) { NFI.task("Connect") { NFI.connect(connPort.toIntOrNull()) } }
                SoftButton("Auto (mDNS)", enabled = !NFI.busy) { NFI.task("Auto-connect") { NFI.connect(null) } }
            }
        }

        Spacer(Modifier.height(6.dp))
        Section("Injection mode")
        Panel {
            ModeRow("frida-gadget", "No root. Use an APK repacked with frida-gadget.", NFI.mode == "gadget") { NFI.mode = "gadget" }
            Spacer(Modifier.height(8.dp))
            ModeRow("root", "frida-inject via su — the frida-server / rooted path.", NFI.mode == "root") { NFI.mode = "root" }
            if (NFI.mode == "root") {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SoftButton("Install frida-inject", enabled = !NFI.busy) { pickInject.launch(arrayOf("*/*")) }
                    Text("→ ${NFI.INJECT_BIN}", color = Text3, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        SoftButton("Run environment checks", enabled = !NFI.busy && NFI.connected) { NFI.checks() }
        Spacer(Modifier.height(12.dp))
        Console(Modifier.height(170.dp), "Setup log")
        Spacer(Modifier.height(8.dp))
    }
}

@Composable private fun Step(n: Int, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        NumberDot(n, false)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Text1, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(body, color = Text2, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable private fun StepCard(n: Int, title: String, body: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        NumberDot(n, true)
        Spacer(Modifier.width(12.dp))
        Panel(Modifier.weight(1f)) {
            Text(title, color = Text1, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(body, color = Text2, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 12.dp))
            content()
        }
    }
}

@Composable private fun NumberDot(n: Int, strong: Boolean) {
    Box(
        Modifier.size(30.dp).clip(CircleShape).then(if (strong) Modifier.background(Brand) else Modifier.background(PanelHi).border(BorderStroke(1.dp, Line), CircleShape)),
        contentAlignment = Alignment.Center,
    ) { Text("$n", color = if (strong) Color.White else Text2, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
}

@Composable private fun ModeRow(title: String, body: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clickable { onClick() },
        color = if (selected) Violet.copy(alpha = 0.14f) else Color.Transparent,
        shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, if (selected) Violet else Line),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, onClick, colors = RadioButtonDefaults.colors(selectedColor = Cyan, unselectedColor = Text3))
            Spacer(Modifier.width(6.dp))
            Column {
                Text(title, color = Text1, fontWeight = FontWeight.SemiBold)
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
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(Brand), contentAlignment = Alignment.Center) {
            Text("N", color = Color.White, fontWeight = FontWeight.Black, fontSize = 40.sp)
        }
        Spacer(Modifier.height(16.dp))
        Text("NativeFridaInjector", style = TextStyle(brush = Brand), fontSize = 30.sp, fontWeight = FontWeight.Black)
        Text("a frida executor for Quest 3", color = Text2)
        Spacer(Modifier.height(28.dp))
        Surface(color = Panel, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.dp, Line)) {
            Column(Modifier.padding(horizontal = 40.dp, vertical = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("MADE BY", color = Text3, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(NFI.DISCORD_NAME, fontSize = 26.sp, fontWeight = FontWeight.Black, color = Cyan)
                Spacer(Modifier.height(16.dp))
                Text("DISCORD", color = Text3, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                SelectionContainer { Text(NFI.DISCORD_NAME, fontSize = 15.sp, color = Text1) }
                Spacer(Modifier.height(4.dp))
                Surface(color = Color(0xFF0C0A16), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
                    SelectionContainer { Text(NFI.DISCORD_ID, fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Violet, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("v${Updater.currentVersion(ctx)}", color = Text3, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(8.dp))
        SoftButton("Check for updates") { scope.launch { runCatching { Updater.check(ctx) } } }
        Spacer(Modifier.height(20.dp))
        Text("For use only on apps & devices you own or are authorised to test.", fontSize = 11.sp, color = Text3, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 40.dp))
    }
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
