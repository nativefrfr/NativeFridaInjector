package com.nativepy.fridainjector

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.sun.security.x509.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.*
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random

/** ADB client that talks to the headset's own adbd over Wireless debugging. */
private class AdbMgr(ctx: Context) : AbsAdbConnectionManager() {
    private val key: PrivateKey
    private val cert: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        // the library waits forever by default; 60s leaves time to answer the headset's "Allow debugging?" prompt
        setTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        val kf = File(ctx.filesDir, "adb.key")
        val cf = File(ctx.filesDir, "adb.crt")
        if (kf.exists() && cf.exists()) {
            key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
            cert = cf.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        } else {
            val gen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
            val pair = gen.generateKeyPair()
            key = pair.private
            val name = X500Name("CN=NativeFridaInjector")
            val from = Date()
            val to = Date(from.time + 3650L * 86_400_000L)
            val ext = CertificateExtensions().apply {
                set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(pair.public).identifier))
                set("PrivateKeyUsage", PrivateKeyUsageExtension(from, to))
            }
            val info = X509CertInfo().apply {
                set("version", CertificateVersion(2))
                set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
                set("algorithmID", CertificateAlgorithmId(AlgorithmId.get("SHA512withRSA")))
                set("subject", CertificateSubjectName(name))
                set("key", CertificateX509Key(pair.public))
                set("validity", CertificateValidity(from, to))
                set("issuer", CertificateIssuerName(name))
                set("extensions", ext)
            }
            cert = X509CertImpl(info).apply { sign(key, "SHA512withRSA") }
            kf.writeBytes(key.encoded)
            cf.writeBytes(cert.encoded)
        }
    }

    override fun getPrivateKey() = key
    override fun getCertificate() = cert
    override fun getDeviceName() = "NativeFridaInjector"
}

data class Script(val file: String, val enabled: Boolean, val folder: String = "") {
    val name get() = file.removeSuffix(".js")
}

@SuppressLint("StaticFieldLeak") // holds the application context only
object NFI {
    const val TMP = "/data/local/tmp/nfi"
    const val BUNDLE = "$TMP/bundle.js"
    // The gadget runs inside the game (an untrusted app) and can't read /data/local/tmp (shell-owned).
    // Its own external dir needs no root and no storage permission, so the bundle goes there instead.
    fun gadgetBundle(pkg: String) = "/sdcard/Android/data/$pkg/files/nfi/bundle.js"
    const val BRIDGE_VERSION = "0.14.0" // assets/frida-il2cpp-bridge.js
    const val TMP_ROOT = "/data/local/tmp"
    const val INJECT_BIN = "$TMP_ROOT/frida-inject"
    const val ESBUILD_BIN = "$TMP_ROOT/esbuild"
    const val DISCORD_NAME = "Native.py"
    const val DISCORD_ID = "1340057337251237948"
    const val REPO_URL = "https://github.com/nativefrfr/NativeFridaInjector"
    val DEFAULT_ACCENT = 0xFFE8A951.toInt()
    val GADGET_CONFIG = """
        {
          "interaction": {
            "type": "script",
            "path": "$BUNDLE",
            "on_change": "reload"
          }
        }
    """.trimIndent()

    private lateinit var ctx: Context
    private lateinit var adb: AdbMgr
    private val prefs get() = ctx.getSharedPreferences("nfi", 0)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val streams = mutableListOf<AdbStream>()

    val log = mutableStateListOf<String>()
    val scripts = mutableStateListOf<Script>()
    /** User-created script folders (display grouping only; load order stays the scripts list order). */
    val folders = mutableStateListOf<String>()
    /** In-app terminal output, newest last. */
    val termLog = mutableStateListOf<String>()
    var connected by mutableStateOf(false)
    var busy by mutableStateOf(false)
    /** Whether su has been granted over the adb session (for the no-resign root patch). */
    var rootGranted by mutableStateOf(false)
    private val accentState = mutableStateOf(DEFAULT_ACCENT)
    /** Accent colour as an ARGB int; themed everywhere the UI used amber. */
    var accent: Int
        get() = accentState.value
        set(v) { accentState.value = v; prefs.edit().putInt("accent", v).apply() }
    private val modeState = mutableStateOf("gadget")
    var mode: String
        get() = modeState.value
        set(v) { modeState.value = v; prefs.edit().putString("mode", v).apply() }
    // frida-server connection for Server mode. 27042/frida-server is a stock build; roots like
    // Tiramisu run it on a custom port under another process name (e.g. 29817 / tmsvc).
    private val serverPortState = mutableStateOf(27042)
    var serverPort: Int
        get() = serverPortState.value
        set(v) { serverPortState.value = v; prefs.edit().putInt("srvport", v).apply() }
    private val serverNameState = mutableStateOf("frida-server")
    var serverName: String
        get() = serverNameState.value
        set(v) { serverNameState.value = v; prefs.edit().putString("srvname", v).apply() }

    private val targetState = mutableStateOf("")
    var target: String
        get() = targetState.value
        set(v) { require(v.isEmpty() || PKG.matches(v)) { "Invalid package name" }; targetState.value = v; prefs.edit().putString("target", v).apply() }

    private val il2cppState = mutableStateOf(false)
    var il2cpp: Boolean
        get() = il2cppState.value
        set(v) { il2cppState.value = v; prefs.edit().putBoolean("il2cpp", v).apply() }

    private val delayState = mutableStateOf(5)
    /** Seconds "Launch + delay" waits after starting the game before injecting (0..100). */
    var injectDelay: Int
        get() = delayState.value
        set(v) { delayState.value = v.coerceIn(0, 100); prefs.edit().putInt("delay", delayState.value).apply() }

    /** Seconds left before a delayed inject fires; 0 when none is pending. */
    var countdown by mutableStateOf(0)
    private var delayed: Job? = null

    /** The user's own bridge; without it the one built into the app (assets/) is used. */
    private val il2cppFile get() = File(ctx.filesDir, "il2cpp-bridge.js")
    private val customBridgeState = mutableStateOf(false)
    val customBridge get() = customBridgeState.value
    private fun bridgeCode() =
        if (il2cppFile.exists()) il2cppFile.readText() else ctx.assets.open("frida-il2cpp-bridge.js").bufferedReader().use { it.readText() }
    /** Restores the global `Java` object that Frida 17 dropped from its runtime; prepended to every bundle. */
    private fun javaBridgeCode() = ctx.assets.open("frida-java-bridge.js").bufferedReader().use { it.readText() }

    val scriptDir get() = File(ctx.filesDir, "scripts").apply { mkdirs() }
    private val ext get() = ctx.getExternalFilesDir(null)!!.apply { mkdirs() }

    fun init(c: Context) {
        if (::ctx.isInitialized) return
        ctx = c.applicationContext
        mode = prefs.getString("mode", "gadget")!!
        serverPort = prefs.getInt("srvport", 27042)
        serverName = prefs.getString("srvname", "frida-server")!!
        target = prefs.getString("target", "")!!
        il2cpp = prefs.getBoolean("il2cpp", false)
        customBridgeState.value = il2cppFile.exists()
        injectDelay = prefs.getInt("delay", 5)
        accentState.value = prefs.getInt("accent", DEFAULT_ACCENT)
        JSONArray(prefs.getString("folders", "[]")).let { for (i in 0 until it.length()) folders += it.getString(i) }
        val arr = JSONArray(prefs.getString("scripts", "[]"))
        for (i in 0 until arr.length()) arr.getJSONObject(i).let {
            if (File(scriptDir, it.getString("f")).exists()) scripts += Script(it.getString("f"), it.getBoolean("on"), it.optString("dir", ""))
        }
        print("NativeFridaInjector ready. Made by $DISCORD_NAME")
        // Silent reconnect if this headset was paired before.
        if (File(ctx.filesDir, "adb.key").exists()) task("Auto-connect", quiet = true) { connect() }
    }

    // ---------- console / tasks ----------

    fun print(line: String) = main.post {
        log += line
        if (log.size > 800) log.removeRange(0, log.size - 800)
    }

    // a count, not a flag: with several tasks at once, the first to finish mustn't clear "working"
    private val running = java.util.concurrent.atomic.AtomicInteger()

    fun task(label: String, quiet: Boolean = false, block: suspend () -> Unit) = scope.launch {
        running.incrementAndGet(); main.post { busy = running.get() > 0 }
        try { block() } catch (e: CancellationException) {
            print("[*] $label cancelled.")
        } catch (e: Throwable) {
            if (!quiet) print("[!] $label failed: ${e.message ?: e.javaClass.simpleName}")
        } finally { running.decrementAndGet(); main.post { busy = running.get() > 0 } }
    }

    // ---------- settings ----------

    /** Store the compiled frida-il2cpp-bridge, prepended to every bundle when enabled. */
    fun setIl2cppBridge(code: String) {
        il2cppFile.writeText(code)
        customBridgeState.value = true
        print("[+] Using your IL2CPP bridge (${code.length} bytes).")
    }

    fun resetIl2cppBridge() {
        il2cppFile.delete()
        customBridgeState.value = false
        print("[+] Back to the built-in IL2CPP bridge ($BRIDGE_VERSION).")
    }

    // ---------- TypeScript transpiling ----------

    /** Push the bundled esbuild (frida-compile's engine) to the headset. False if we can't. */
    private fun ensureEsbuild(): Boolean {
        if (shell("[ -x $ESBUILD_BIN ] && echo OK").contains("OK")) return true
        return runCatching {
            val bin = org.tukaani.xz.XZInputStream(ctx.assets.open("esbuild-arm64.xz")).use { it.readBytes() }
            synchronized(uploadLock) { upload(File(ext, "esbuild").apply { writeBytes(bin) }, ESBUILD_BIN) }
            shell("chmod 755 $ESBUILD_BIN")
            shell("[ -x $ESBUILD_BIN ] && echo OK").contains("OK")
        }.getOrDefault(false)
    }

    /**
     * Transpile TypeScript to JS with esbuild on the headset (what frida-compile uses). Returns null
     * if esbuild isn't available or it rejected the source, so the caller can fall back. Blocking I/O.
     */
    private fun esbuildTranspile(code: String): String? {
        if (!connected || !ensureEsbuild()) return null
        return runCatching {
            val inTs = "$TMP_ROOT/nfi_in.ts"
            synchronized(uploadLock) { upload(File(ext, "nfi_in.ts").apply { writeText(code) }, inTs) }
            // .ts extension picks the TS loader; tsconfig-raw enables legacy decorators.
            val cfg = "{\"compilerOptions\":{\"experimentalDecorators\":true}}"
            val rc = shell("$ESBUILD_BIN '$inTs' --tsconfig-raw='$cfg' --log-level=error " +
                "> $TMP_ROOT/nfi_out.js 2> $TMP_ROOT/nfi.err; echo RC=$?")
            if (!rc.contains("RC=0")) {
                print("[!] esbuild couldn't transpile: " +
                    shell("cat $TMP_ROOT/nfi.err").lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(200))
                shell("rm -f $inTs $TMP_ROOT/nfi_out.js $TMP_ROOT/nfi.err")
                return@runCatching null
            }
            val local = File(ext, "nfi_out.js")
            pullFile("$TMP_ROOT/nfi_out.js", local)
            shell("rm -f $inTs $TMP_ROOT/nfi_out.js $TMP_ROOT/nfi.err")
            local.readText().also { local.delete() }
        }.getOrNull()
    }

    /** .ts -> JS via esbuild, else the heuristic stripper; null = don't add (reason already logged). */
    private fun transpile(name: String, code: String): String? {
        if (!name.endsWith(".ts", true)) return code
        esbuildTranspile(code)?.let { return it }
        val js = runCatching { TsStripper.strip(code) }.getOrElse {
            print("[!] Couldn't convert $name (${it.message ?: "parse error"}). Compile it with frida-compile and add the .js."); return null
        }
        TsStripper.leftoverTs(js)?.let {
            print("[!] $name uses $it the built-in converter can't handle — compile it with frida-compile and add the .js."); return null
        }
        return js
    }

    fun addScriptFile(name: String, code: String) = task("Add script", quiet = true) { transpile(name, code)?.let { addScript(name, it) } }
    fun setBridgeFile(name: String, code: String) = task("Load bridge", quiet = true) { transpile(name, code)?.let { setIl2cppBridge(it) } }

    private val PKG = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    // ---------- ADB ----------

    private var keyStamp = 0L
    private fun mgr(): AdbMgr {
        val key = File(ctx.filesDir, "adb.key")
        // shareKey() on another Quest account may have replaced our key file: load the new one
        if (!::adb.isInitialized || key.lastModified() != keyStamp) {
            if (::adb.isInitialized) { runCatching { adb.close() }; connected = false }
            adb = AdbMgr(ctx)
            keyStamp = key.lastModified()
        }
        return adb
    }

    /**
     * Pairs using only the 6-digit code: the "Pair device with pairing code" dialog advertises its
     * port over mDNS while it's open, so we discover host+port ourselves, pair, then connect.
     */
    fun pairWithCode(code: String) = task("Pair") {
        val c = code.trim()
        check(c.length == 6 && c.all(Char::isDigit)) { "Enter the 6-digit pairing code from the headset." }
        val m = mgr()
        print("[*] Looking for the pairing dialog on your headset...")
        val host = java.util.concurrent.atomic.AtomicReference<java.net.InetAddress?>(null)
        val port = java.util.concurrent.atomic.AtomicInteger(-1)
        val latch = java.util.concurrent.CountDownLatch(1)
        val mdns = AdbMdns(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { addr, p ->
            if (p > 0) { host.set(addr); port.set(p); latch.countDown() }
        }
        mdns.start()
        val found = try { latch.await(25, java.util.concurrent.TimeUnit.SECONDS) } finally { mdns.stop() }
        check(found && port.get() > 0 && host.get() != null) {
            "Couldn't find the pairing dialog. On the headset: Wireless debugging, then \"Pair device with pairing code\", and enter that code here while it's open."
        }
        check(m.pair(host.get()!!.hostAddress, port.get(), c)) { "Pairing was rejected. Double-check the 6-digit code." }
        print("[+] Paired. Connecting...")
        connect()
    }

    /** Connects over Wireless debugging via mDNS. Once paired the key is trusted, so no prompt. */
    fun connect() {
        val m = mgr()
        try {
            if (!m.isConnected) m.autoConnect(ctx, 8000)
        } catch (_: io.github.muntashirakon.adb.AdbPairingRequiredException) {
            connected = false; print("[!] Not paired yet. Pair with a code in Setup first."); return
        }
        connected = m.isConnected
        print(if (connected) "[+] Connected." else "[!] Couldn't connect. Turn on Wireless debugging, then pair with a code.")
        if (connected) autoDetectServer()
    }

    /**
     * If Tiramisu's frida-server (tmsvc) is running, switch to Server mode and point the server
     * setting at it. Tiramisu roots inject locally, so this mainly makes the UI + status match
     * what's actually running. No-op when tmsvc isn't up or the setting already matches.
     */
    fun autoDetectServer() = scope.launch {
        runCatching {
            if (!connected || shell("pidof tmsvc").isBlank()) return@launch
            if (serverName != "tmsvc" || mode != "root") {
                mode = "root"; serverName = "tmsvc"; serverPort = 29817
                print("[+] Detected Tiramisu frida-server (tmsvc) — set Server mode to it.")
            }
        }
    }

    private val connLock = Any()
    /**
     * A live adb connection, silently re-dialing over mDNS if the wireless link dropped under us
     * (the port cycles and libadb closes the socket, leaving our [connected] flag stale — otherwise
     * the next openStream throws "connect() must be called first").
     */
    private fun ensureConnected(): AdbMgr {
        val m = mgr()
        if (!m.isConnected) synchronized(connLock) {
            if (!m.isConnected) { runCatching { m.autoConnect(ctx, 8000) }; connected = m.isConnected }
        }
        check(connected && m.isConnected) { "Lost the headset connection — open Setup and reconnect." }
        return m
    }

    /**
     * Runs [cmd] and returns its output. Reads up to our own end marker instead of EOF: libadb 3.1.1
     * loses a CLSE that arrives while output is still queued (AdbStream "pending close") and then
     * blocks forever, which fast loopback `adb tcpip` connections hit almost every time.
     */
    fun shell(cmd: String): String {
        val s = ensureConnected().openStream("shell:$cmd; echo $SHELL_END")
        // registered so Stop can close it: a command stuck after a game crash then fails instead of hanging forever
        synchronized(streams) { streams += s }
        try { return s.use { readToMarker(it.openInputStream().bufferedReader()) } }
        finally { synchronized(streams) { streams -= s } }
    }

    /** Runs a long-lived command and pipes its output into the console. */
    private fun stream(cmd: String, tag: String) {
        check(connected) { "ADB not connected (see Setup)" }
        val s = mgr().openStream("shell:$cmd")
        synchronized(streams) { streams += s }
        scope.launch {
            try { s.openInputStream().bufferedReader().forEachLine { print("[$tag] $it") } } catch (_: Exception) {}
            synchronized(streams) { streams -= s }
            print("[$tag] ended")
        }
    }

    // ---------- scripts ----------

    private fun saveScripts() {
        val arr = JSONArray()
        scripts.forEach { arr.put(JSONObject().put("f", it.file).put("on", it.enabled).put("dir", it.folder)) }
        prefs.edit().putString("scripts", arr.toString()).apply()
    }

    private fun saveFolders() =
        prefs.edit().putString("folders", JSONArray().apply { folders.forEach { put(it) } }.toString()).apply()

    fun addFolder(name: String) {
        val n = name.trim().take(40)
        if (n.isNotEmpty() && n !in folders) { folders += n; saveFolders() }
    }

    /** Removes a folder and moves its scripts back to ungrouped. */
    fun removeFolder(name: String) {
        for (i in scripts.indices) if (scripts[i].folder == name) scripts[i] = scripts[i].copy(folder = "")
        folders.remove(name); saveFolders(); saveScripts()
    }

    fun setFolder(i: Int, folder: String) {
        if (i in scripts.indices) { scripts[i] = scripts[i].copy(folder = folder); saveScripts() }
    }

    // ---------- in-app terminal ----------

    private fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"

    // One long-lived shell stream so the terminal keeps its working directory and environment between
    // commands (plain shell() is one-shot). Root commands still go through `su -c` per line, so `cd`
    // persists in the normal shell but not inside a root command.
    private val termLock = Any()
    private var termStream: AdbStream? = null
    private var termWriter: java.io.Writer? = null
    private var termReader: java.io.BufferedReader? = null

    private fun termSession(): Pair<java.io.Writer, java.io.BufferedReader> {
        val st = termStream; val w0 = termWriter; val r0 = termReader
        if (st != null && w0 != null && r0 != null) return w0 to r0
        val s = ensureConnected().openStream("shell:")
        synchronized(streams) { streams += s }
        val w = java.io.OutputStreamWriter(s.openOutputStream(), Charsets.UTF_8)
        val r = s.openInputStream().bufferedReader()
        termStream = s; termWriter = w; termReader = r
        // swallow any shell banner/prompt before the first real command
        w.write("echo $SHELL_END\n"); w.flush()
        while (true) { val l = r.readLine() ?: break; if (l.endsWith(SHELL_END)) break }
        return w to r
    }

    private fun closeTermSession() {
        termStream?.let { st -> synchronized(streams) { streams -= st }; runCatching { st.close() } }
        termStream = null; termWriter = null; termReader = null
    }

    /** Runs [cmd] in the persistent terminal shell, as root via `su -c` when [asRoot]. */
    fun term(cmd: String, asRoot: Boolean) = scope.launch {
        val c = cmd.trim(); if (c.isEmpty()) return@launch
        main.post { termLog += (if (asRoot) "# " else "$ ") + c }
        synchronized(termLock) {
            try {
                val (w, r) = termSession()
                w.write((if (asRoot) "su -c ${shq(c)}" else c) + "\n")
                w.write("echo $SHELL_END\n"); w.flush()
                val out = ArrayList<String>()
                while (true) {
                    val line = r.readLine() ?: throw java.io.IOException("terminal shell closed")
                    if (line.endsWith(SHELL_END)) { line.removeSuffix(SHELL_END).takeIf { it.isNotEmpty() }?.let { out += it }; break }
                    out += line
                }
                if (out.isNotEmpty()) main.post { termLog += out }
            } catch (e: Throwable) {
                closeTermSession()
                main.post { termLog += "[!] ${e.message ?: e.javaClass.simpleName}" }
            }
        }
        main.post { if (termLog.size > 500) termLog.removeRange(0, termLog.size - 500) }
    }

    fun clearTerm() { termLog.clear() }
    fun clearLog() { log.clear() }

    fun addScript(rawName: String, code: String): Script {
        val base = rawName.substringAfterLast('/').removeSuffix(".js")
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "script" }.take(60)
        var file = "$base.js"
        var n = 2
        while (File(scriptDir, file).exists()) file = "$base (${n++}).js"
        File(scriptDir, file).writeText(code)
        val s = Script(file, true)
        main.post { scripts += s; saveScripts() }
        print("[+] Added script: ${s.name}")
        return s
    }

    fun readScript(s: Script) = File(scriptDir, s.file).readText()

    fun toggle(i: Int) { scripts[i] = scripts[i].copy(enabled = !scripts[i].enabled); saveScripts() }
    fun move(i: Int, d: Int) {
        val j = i + d
        if (j !in scripts.indices) return
        val s = scripts.removeAt(i); scripts.add(j, s); saveScripts()
    }
    fun delete(i: Int) { File(scriptDir, scripts[i].file).delete(); scripts.removeAt(i); saveScripts() }

    /** Turns pastebin / github page links into their raw-file URL. */
    fun rawUrl(input: String): String {
        val u = input.trim()
        Regex("^https?://(?:www\\.)?pastebin\\.com/(?:raw/)?([A-Za-z0-9]+)/?$").find(u)?.let {
            return "https://pastebin.com/raw/${it.groupValues[1]}"
        }
        Regex("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$").find(u)?.let {
            val (o, r, p) = it.destructured
            return "https://raw.githubusercontent.com/$o/$r/$p"
        }
        return u
    }

    /** Downloads a remote script. Nothing runs until the user confirms the preview. */
    fun download(input: String): String {
        val url = rawUrl(input)
        require(url.startsWith("https://")) { "Only https:// links are allowed" }
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "NativeFridaInjector")
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            val bytes = c.inputStream.use { it.readNBytesCompat(2 shl 20) }
            val text = bytes.decodeToString()
            check(!text.trimStart().startsWith("<")) { "That link returned a web page, not a raw script" }
            return text
        } finally { c.disconnect() }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = read(buf); if (n < 0) break
            out.write(buf, 0, n)
            check(out.size() <= max) { "Script is bigger than 2 MB" }
        }
        return out.toByteArray()
    }

    // ---------- injection ----------

    /** Enabled library scripts in order, then the editor text; each isolated so one crash doesn't stop the rest. */
    // Mirror console.* to Android logcat (tag 'frida', which ensureLogcat tails) so gadget mode — where
    // nothing is attached to stream output back — still shows script logs. Native, so no Java bridge needed.
    private val LOGCAT_SHIM = """
        (function () { try {
          var p = null;
          try { p = Module.getGlobalExportByName('__android_log_write'); } catch (e) {}
          if (!p) { try { p = Module.getExportByName('liblog.so', '__android_log_write'); } catch (e) {} }
          if (!p) return;
          var w = new NativeFunction(p, 'int', ['int', 'pointer', 'pointer']);
          var tag = Memory.allocUtf8String('frida');
          ['log', 'info', 'warn', 'error'].forEach(function (k) {
            var orig = typeof console[k] === 'function' ? console[k].bind(console) : function () {};
            console[k] = function () {
              var s = Array.prototype.join.call(arguments, ' ');
              try { w(k === 'error' ? 6 : (k === 'warn' ? 5 : 4), tag, Memory.allocUtf8String(s)); } catch (e) {}
              orig(s);
            };
          });
        } catch (e) {} })();
    """.trimIndent() + "\n"

    /**
     * Each script is wrapped in a `(function(){ ... })()` below, where a top-level ESM `import` is a
     * SyntaxError that breaks the whole bundle. The frida-il2cpp / frida-java bridges are prepended as
     * globals, so a transpiled .ts script's leading `import "frida-il2cpp-bridge"` (and the like) is dead
     * weight: drop the leading run of import lines and let the globals resolve.
     * shortcut: single-line leading imports only; a script with mid-file or multi-line imports still needs
     * frida-compile (and the UI already points there).
     */
    private fun dropLeadingImports(code: String): String {
        val lines = code.lines()
        var i = 0; var sawImport = false
        while (i < lines.size) {
            val t = lines[i].trim()
            when {
                t.startsWith("import ") && !t.startsWith("import(") -> { sawImport = true; i++ }
                t.isEmpty() || t.startsWith("//") -> i++
                else -> break
            }
        }
        return if (sawImport) lines.drop(i).joinToString("\n") else code
    }

    fun bundle(extra: String?): String = buildString {
        append("// NativeFridaInjector bundle - by $DISCORD_NAME\n")
        append(LOGCAT_SHIM)
        // Java global (Frida 17 no longer provides it); harmless for IL2CPP/native scripts, and every target is an ART app.
        append("// ===== frida-java-bridge =====\n").append(javaBridgeCode()).append("\n")
        // IL2CPP bridge must load first and NOT be wrapped (it publishes the global Il2Cpp).
        if (il2cpp) append("// ===== frida-il2cpp-bridge =====\n").append(bridgeCode()).append("\n")
        val parts = scripts.filter { it.enabled }.map { it.name to readScript(it) } +
            listOfNotNull(extra?.takeIf { it.isNotBlank() }?.let { "Executor" to it })
        for ((name, code) in parts) {
            val q = JSONObject.quote(name)
            append("\n// ===== $name =====\n(function () {\ntry {\n${dropLeadingImports(code)}\n} catch (e) { console.error('[NFI] ' + $q + ' failed: ' + (e.stack || e)); }\n})();\n")
            append("console.log('[NFI] loaded ' + $q);\n")
        }
    }

    /** Copies the bundle to /data/local/tmp where both su and the gadget can read it. */
    private fun stage(js: String) = synchronized(uploadLock) { // also guards the local bundle.js
        // Gadget mode: into the game's own external dir so the in-game gadget can read it. Server: /data/local/tmp.
        val dest = if (mode == "gadget" && target.isNotEmpty()) gadgetBundle(target) else BUNDLE
        val dir = dest.substringBeforeLast('/')
        shell("mkdir -p '$dir' && chmod 755 '$dir' 2>/dev/null")
        upload(File(ext, "bundle.js").apply { writeText(js) }, dest)
        shell("chmod 644 '$dest' 2>/dev/null")
    }

    /**
     * Puts [f] at [dest] on the headset. The adb shell can only read the main Quest account's
     * storage, so on any other account cp fails with "Permission denied"; then the bytes go
     * through the adb connection itself. Written to .part and renamed, so the gadget's
     * on_change reload never sees half a bundle.
     */
    private val uploadLock = Any()

    // one at a time: buttons never lock, so two presses would interleave chunks in the same .part file
    private fun upload(f: File, dest: String) = synchronized(uploadLock) {
        val part = "$dest.part"
        if (!shell("cp '${f.absolutePath}' '$part' 2>/dev/null && echo OK").contains("OK")) {
            shell(": > '$part'")
            for (cmd in pushCommands(f.readBytes(), part)) shell(cmd)
        }
        val size = shell("mv '$part' '$dest' && wc -c < '$dest'").trim()
        check(size == f.length().toString()) { "Could not copy ${f.name} to the headset (got ${size.take(80)})" }
    }

    private fun needTarget() = check(target.isNotEmpty()) { "Pick a target game first" }

    /** Inject into the running game (root) or hot-reload the gadget script (gadget). */
    fun execute(editor: String?) = task("Execute") {
        needTarget()
        val js = bundle(editor)
        stage(js)
        if (mode == "root") {
            needServer()
            val pid = shell("pidof $target").trim().split(" ").firstOrNull().orEmpty()
            check(pid.isNotEmpty()) { "$target is not running. Use Launch instead." }
            inject(pid)
        } else {
            print("[*] Bundle updated, gadget will hot-reload it (${js.length} bytes).")
            ensureLogcat()
        }
    }

    /** Kill + relaunch the game with every enabled script loaded from the first frame. */
    fun launch(editor: String?) = task("Launch") {
        needTarget()
        if (mode == "root") needServer()
        stage(bundle(editor))
        shell("am force-stop $target")
        if (mode == "root") {
            // start it ourselves, not frida's -f spawn: that can open the game on the main Quest account
            startApp()
            print("[*] Launched $target; injecting as soon as it starts...")
            val pid = shell("i=0; until pidof $target >/dev/null || [ \$i -ge 150 ]; do sleep 0.1; i=\$((i+1)); done; pidof $target")
                .trim().split(" ").firstOrNull().orEmpty()
            check(pid.isNotEmpty()) { "$target didn't start within 15s" }
            inject(pid)
        } else {
            ensureLogcat()
            startApp()
            print("[*] Launched $target; the gadget loads the bundle on start.")
        }
    }

    /** Start the game clean, wait [seconds], then inject (root) or hand the gadget the real bundle. */
    fun launchDelayed(editor: String?, seconds: Int) {
        delayed?.cancel()
        delayed = task("Delayed inject") {
            needTarget()
            if (mode == "root") needServer()
            val js = bundle(editor)
            // gadget loads whatever is staged at start: give it a no-op, then swap the real bundle in (on_change reload)
            if (mode != "root") stage("// NFI: waiting for delayed inject\n")
            shell("am force-stop $target")
            if (mode != "root") ensureLogcat()
            startApp()
            print("[*] Launched $target; injecting in ${seconds}s...")
            try {
                for (left in seconds downTo 1) { main.post { countdown = left }; delay(1000) }
            } finally { main.post { countdown = 0 } }
            stage(js)
            if (mode == "root") {
                val pid = shell("pidof $target").trim().split(" ").firstOrNull().orEmpty()
                check(pid.isNotEmpty()) { "$target is not running (did it close?)" }
                inject(pid)
            } else print("[*] Bundle handed to the gadget (${js.length} bytes).")
        }
    }

    private fun startApp() {
        val intent = ctx.packageManager.getLaunchIntentForPackage(target)
        if (intent != null) main.post { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        else shell("monkey -p $target 1")
    }

    private fun hasRoot() = shell("su -c id 2>/dev/null").contains("uid=0")

    /**
     * With root we inject locally (su), so any frida-server works regardless of its port or name -
     * renamed/relocated ones like Tiramisu's tmsvc included. frida-inject can't be pointed at a
     * custom port itself (no -H), so without root only a stock frida-server on 27042 is reachable.
     */
    private fun needServer() {
        if (!hasRoot()) {
            check(serverPort == 27042) {
                "A frida-server on port $serverPort needs root (su) to inject into. Your device has no su - " +
                    "use a stock frida-server on 27042, or Gadget mode."
            }
            check(shell("pidof $serverName").isNotBlank()) { "$serverName isn't running on 27042. Start it as root, then try again." }
        }
        if (!shell("[ -x $INJECT_BIN ] && echo OK").contains("OK")) autoInstallInject()
    }

    private fun inject(pid: String) {
        print("[*] Injecting into $target (pid $pid)...")
        // Stay attached (no -e): detaching tears down the script's timers, so the animation stops.
        stream(
            if (hasRoot()) "su -c '$INJECT_BIN -p $pid -s $BUNDLE'" // local injection, no server needed
            else "$INJECT_BIN -D socket -p $pid -s $BUNDLE",        // stock frida-server on 27042
            "inject",
        )
    }

    fun cancelDelayed() { delayed?.cancel() }

    fun kill() = task("Stop") {
        delayed?.cancel()
        synchronized(streams) { streams.toList() }.forEach { runCatching { it.close() } }
        // frida-inject launched via su runs as root, so kill it as root too; plain pkill for the rest.
        if (mode == "root") shell("su -c 'pkill -f frida-inject' 2>/dev/null; pkill -f frida-inject")
        if (target.isNotEmpty()) shell("am force-stop $target")
        logcatOn = false
        print("[*] Stopped injector and closed $target.")
    }

    private var logcatOn = false
    private fun ensureLogcat() {
        if (logcatOn) return
        logcatOn = true
        stream("logcat -T 1 -v brief -s Frida:V frida:V frida-gadget:V", "game")
    }

    // ---------- setup helpers ----------

    /**
     * Downloads frida-inject from Frida's GitHub releases: the same version as the headset's
     * frida-server so scripts behave the same, else the latest release.
     */
    private fun autoInstallInject() {
        val server = Regex("\\d+\\.\\d+\\.\\d+").find(shell("$TMP_ROOT/frida-server --version 2>/dev/null"))?.value
        val version = server ?: latestFridaVersion()
        val url = fridaInjectUrl(version, android.os.Build.SUPPORTED_ABIS[0])
        print("[*] Downloading frida-inject $version...")
        val xz = File(ext, "frida-inject.xz")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "NativeFridaInjector")
        try {
            check(c.responseCode == 200) { "Couldn't download frida-inject $version (HTTP ${c.responseCode})" }
            c.inputStream.use { inp -> xz.outputStream().use { inp.copyTo(it) } }
        } finally { c.disconnect() }
        print("[*] Copying it to the headset (${xz.length() / 1_000_000} MB; can take a minute on a second Quest account)...")
        synchronized(uploadLock) { upload(xz, "$INJECT_BIN.xz") }
        xz.delete()
        val out = shell("xzcat $INJECT_BIN.xz > $INJECT_BIN.new && chmod 755 $INJECT_BIN.new && mv $INJECT_BIN.new $INJECT_BIN; " +
            "rm -f $INJECT_BIN.xz $INJECT_BIN.new; $INJECT_BIN --version 2>&1")
        check(out.contains(version)) { "frida-inject didn't install: ${out.trim().take(120)}" }
        print("[+] frida-inject $version installed.")
    }

    private fun latestFridaVersion(): String {
        val c = URL("https://api.github.com/repos/frida/frida/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "NativeFridaInjector")
        try {
            check(c.responseCode == 200) { "Couldn't look up the latest Frida (HTTP ${c.responseCode})" }
            return org.json.JSONObject(c.inputStream.bufferedReader().readText()).getString("tag_name")
        } finally { c.disconnect() }
    }

    fun downloadInject() = task("Install frida-inject") { autoInstallInject() }

    fun installInject(bin: ByteArray) = task("Install frida-inject") {
        synchronized(uploadLock) { upload(File(ext, "frida-inject").apply { writeBytes(bin) }, INJECT_BIN) }
        print(shell("chmod 755 $INJECT_BIN && $INJECT_BIN --version 2>&1").trim()
            .let { "[+] frida-inject installed: $it" })
    }

    // ---------- gadget patching (no root needed to run the patched app) ----------

    /** Downloads frida-gadget for arm64 and caches the decompressed .so. */
    private fun gadgetSo(): ByteArray {
        val cached = File(ctx.filesDir, "libgadget-arm64.so")
        if (cached.exists()) return cached.readBytes()
        val server = Regex("\\d+\\.\\d+\\.\\d+").find(shell("$TMP_ROOT/frida-server --version 2>/dev/null"))?.value
        val version = server ?: latestFridaVersion()
        print("[*] Downloading frida-gadget $version...")
        val url = "https://github.com/frida/frida/releases/download/$version/frida-gadget-$version-android-arm64.so.xz"
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("User-Agent", "NativeFridaInjector")
        try {
            check(c.responseCode == 200) { "Couldn't download frida-gadget $version (HTTP ${c.responseCode})" }
            val bytes = org.tukaani.xz.XZInputStream(c.inputStream).use { it.readBytes() }
            cached.writeBytes(bytes)
            return bytes
        } finally { c.disconnect() }
    }

    /** Reads a remote file into [dest] over the adb connection (shell can read app APKs; we can't). */
    private fun pullFile(remote: String, dest: File) {
        val size = shell("stat -c %s '$remote' 2>/dev/null").trim().toLongOrNull()
            ?: error("Can't read $remote")
        val s = mgr().openStream("shell:cat '$remote'")
        try {
            s.openInputStream().use { inp ->
                dest.outputStream().buffered().use { out ->
                    val buf = ByteArray(1 shl 16); var got = 0L
                    while (got < size) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n); got += n }
                }
            }
        } finally { runCatching { s.close() } } // stop at the known size; don't wait for EOF (libadb close bug)
        check(dest.length() == size) { "Pulled ${dest.length()} of $size bytes" }
    }

    /** A persistent self-signed key to resign patched apps, so re-patches stay update-compatible. */
    private fun signingKey(): Pair<PrivateKey, java.security.cert.X509Certificate> {
        val kf = File(ctx.filesDir, "resign.key"); val cf = File(ctx.filesDir, "resign.crt")
        if (kf.exists() && cf.exists()) {
            val k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
            val c = cf.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            return k to c as java.security.cert.X509Certificate
        }
        val (k, c) = GadgetPatcher.newSigningKey()
        kf.writeBytes(k.encoded); cf.writeBytes(c.encoded)
        return k to c
    }

    /**
     * Pulls [pkg]'s APK, injects frida-gadget, resigns it, then uninstalls the original (the UI
     * confirms this first; the resign changes the signature, so a clean install is the only option)
     * and installs the patched build. If installing fails, the untouched original is reinstalled.
     */
    fun patchAndInstall(pkg: String) = task("Patch") {
        check(connected) { "Connect to the headset first (Setup)." }
        val u = android.os.Process.myUid() / 100_000
        val paths = shell("pm path --user $u $pkg").lines()
            .filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }
        check(paths.isNotEmpty()) { "$pkg isn't installed for this account." }
        check(paths.size == 1) { "$pkg is a split APK (${paths.size} parts), which isn't supported yet — see the notes." }

        val inApk = File(ctx.filesDir, "patch-in.apk")
        val unsigned = File(ctx.filesDir, "patch-unsigned.apk")
        val outApk = File(ext, "patch-out.apk")
        try {
            print("[*] Pulling $pkg...")
            pullFile(paths[0], inApk)
            val libs = GadgetPatcher.arm64Libs(inApk)
            val targetLib = GadgetPatcher.STARTUP_LIBS.firstOrNull { it in libs }
                ?: error("No supported startup library in $pkg (has ${libs.take(5)}). Unity, Unreal and Godot apps only — see the notes.")
            print("[*] Hooking $targetLib; building the patched app...")
            GadgetPatcher.repack(inApk, unsigned, gadgetSo(), GadgetPatcher.gadgetConfig(gadgetBundle(pkg)).toByteArray(), targetLib)
            val (key, cert) = signingKey()
            GadgetPatcher.signApk(unsigned, outApk, key, cert); unsigned.delete()
            print("[*] Uploading the patched app (${outApk.length() / 1_000_000} MB)...")
            upload(outApk, "$TMP_ROOT/patched.apk")

            print("[*] Uninstalling the original $pkg...")
            shell("pm uninstall $pkg")
            val res = shell("pm install --user $u -r /data/local/tmp/patched.apk 2>&1")
            if (!res.contains("Success")) {
                print("[!] Install failed: ${res.trim().take(160)}")
                print("[*] Reinstalling the original $pkg...")
                upload(inApk, "$TMP_ROOT/orig.apk")
                val back = shell("pm install --user $u -r /data/local/tmp/orig.apk 2>&1; rm -f /data/local/tmp/orig.apk")
                print(if (back.contains("Success")) "[+] Original $pkg restored." else "[!] Couldn't restore $pkg: ${back.trim().take(120)}")
                error("Patching $pkg failed.")
            }
            print("[+] Patched $pkg installed. Set mode to Gadget in the Frida tab, pick it as your target, then press Launch.")
        } finally {
            shell("rm -f /data/local/tmp/patched.apk")
            inApk.delete(); unsigned.delete(); outApk.delete()
        }
    }

    private val SO = Regex("[A-Za-z0-9._+-]+\\.so")

    /** Triggers the headset's superuser prompt and records whether su works over the adb session. */
    fun requestRoot() = task("Root") {
        check(connected) { "Connect to the headset first (Setup)." }
        val ok = hasRoot()
        main.post { rootGranted = ok }
        print(
            if (ok) "[+] Root granted — in-place patching is available."
            else "[!] Root denied. Approve the superuser request for shell in your root manager (KernelSU/Magisk), then tap again.",
        )
    }

    private fun jniWrapSo() = ctx.assets.open("libjniwrap-arm64.so").use { it.readBytes() }

    /**
     * Patches [pkg] in place with root and no re-sign, copying the patched/added libraries straight
     * into the app's extracted native-lib dir (compressed installs are seeded). The APK signature and
     * save data are untouched, so there's no uninstall. frida-gadget and constructor-style .so files
     * are added as DT_NEEDED of the startup lib; mods that bootstrap from JNI_OnLoad are loaded via a
     * wrapper that takes the startup lib's name, since a DT_NEEDED dep never gets its JNI_OnLoad called.
     */
    fun rootPatch(pkg: String, extraLibs: List<File>, gadget: Boolean) = task("Root patch") {
        check(connected) { "Connect to the headset first (Setup)." }
        check(hasRoot()) { "Root (su) was denied. Grant superuser to shell in your root manager, then try again." }
        extraLibs.forEach { check(SO.matches(it.name)) { "\"${it.name}\" isn't a plain .so file name." } }
        val inject = buildList { if (gadget) add("libgadget.so"); extraLibs.forEach { add(it.name) } }
        check(inject.isNotEmpty()) { "Nothing to inject — turn on frida-gadget or add a .so file." }
        main.post { rootGranted = true }

        val u = android.os.Process.myUid() / 100_000
        val apks = shell("pm path --user $u $pkg").lines()
            .filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() }
        check(apks.isNotEmpty()) { "$pkg isn't installed for this account." }
        val base = apks.firstOrNull { it.endsWith("/base.apk") } ?: apks.first()
        // Every APK of a split install extracts into the one nativeLibraryDir next to base.apk.
        val libDir = base.substringBeforeLast('/') + "/lib/arm64"
        // extractNativeLibs=true apps already have their libs here; compressed (=false) apps have an
        // empty/absent dir and load straight from the APK. Either way we drop the patched + added libs
        // here: nativeLibraryDir is always on the app's linker search path, so our copies win while the
        // target lib's untouched siblings still resolve from the APK. No re-sign, no reinstall.
        val extracted = shell("su -c 'ls $libDir 2>/dev/null'").contains(".so")

        val inApk = File(ctx.filesDir, "rootpatch-in.apk")
        try {
            // Native libs live in base.apk or an arm64 config split; pull APKs (arm64-named first, then
            // base) until one carries a startup lib. inApk ends up holding that APK.
            val ordered = apks.sortedBy { p ->
                val n = p.substringAfterLast('/')
                when { n.contains("arm64") || n.contains("v8a") -> 0; n == "base.apk" -> 1; else -> 2 }
            }
            var found: String? = null
            for (ap in ordered) {
                print("[*] Reading ${ap.substringAfterLast('/')} for a startup library...")
                pullFile(ap, inApk)
                found = GadgetPatcher.STARTUP_LIBS.firstOrNull { it in GadgetPatcher.arm64Libs(inApk) }
                if (found != null) break
            }
            val targetLib = checkNotNull(found) { "No Unity/Unreal/Godot startup library in $pkg (checked base + splits)." }
            if (!extracted) print("[*] $pkg ships compressed libraries; seeding $libDir instead.")

            val orig = GadgetPatcher.libBytes(inApk, targetLib)
            // Mods that bootstrap from JNI_OnLoad (BNM, overlay installers) are never started by a
            // plain DT_NEEDED — the runtime only calls JNI_OnLoad for a System.loadLibrary'd lib. So
            // for those we install a wrapper under the startup lib's name that forwards JNI_OnLoad.
            val jniMods = extraLibs.filter { GadgetPatcher.exportsJniOnLoad(it.readBytes()) }.map { it.name }

            val push = LinkedHashMap<String, File>()
            fun stage(name: String, bytes: ByteArray) { push[name] = File(ext, "rp-$name").apply { writeBytes(bytes) } }

            if (jniMods.isEmpty()) {
                // DT_NEEDED is enough: the linker runs each added lib's constructors when it loads.
                print("[*] Patching $targetLib to load ${inject.joinToString(", ")}...")
                var elf = orig
                for (name in inject) elf = GadgetPatcher.addNeeded(elf, name)
                stage(targetLib, elf)
            } else {
                // Wrap: our stub takes $targetLib's name; the real lib is kept as $origName and loaded
                // (with its JNI_OnLoad) by the wrapper, which then calls each mod's JNI_OnLoad too.
                // Constructor-style libs (frida-gadget, non-JNI .so) ride along as the wrapper's own deps.
                val origName = targetLib.removeSuffix(".so") + "__nfiorig.so"
                val ctorLibs = inject.filter { it !in jniMods }
                print("[*] $targetLib wraps a JNI loader for ${jniMods.joinToString(", ")}" +
                    (if (ctorLibs.isEmpty()) "." else " (+ ${ctorLibs.joinToString(", ")})."))
                var wrap = jniWrapSo()
                for (name in ctorLibs) wrap = GadgetPatcher.addNeeded(wrap, name)
                stage(targetLib, wrap)
                stage(origName, orig)
                stage("$targetLib.nfi", ("orig=$origName\n" + jniMods.joinToString("") { "mod=$it\n" }).toByteArray())
            }
            if (gadget) {
                stage("libgadget.so", gadgetSo())
                stage("libgadget.config.so", GadgetPatcher.gadgetConfig(gadgetBundle(pkg)).toByteArray())
            }
            for (f in extraLibs) push[f.name] = f

            print("[*] Installing ${push.size} file(s) into $pkg with root...")
            for ((name, f) in push) synchronized(uploadLock) { upload(f, "$TMP_ROOT/rp-$name") }
            // one su chain: make the lib dir (compressed apps lack it), copy each file in, then give it
            // the standard /data/app owner, perms and SELinux context so the app can load it.
            // Fix both the lib dir and the intermediate lib/ we just created (compressed apps have
            // neither), or the app can't traverse into it. Single quotes only — we're inside su -c "…".
            val libParent = base.substringBeforeLast('/') + "/lib"
            fun fixPerms(d: String) = "chown system:system '$d' && chmod 755 '$d' && restorecon '$d'"
            val mkdir = "mkdir -p '$libDir' && ${fixPerms(libParent)} && ${fixPerms(libDir)}"
            val install = push.keys.joinToString(" && ") { name ->
                "cp '$TMP_ROOT/rp-$name' '$libDir/$name' && chown system:system '$libDir/$name' && " +
                    "chmod 644 '$libDir/$name' && restorecon '$libDir/$name'"
            }
            val out = shell("su -c \"$mkdir && $install && echo RP_DONE\"; rm -f $TMP_ROOT/rp-*")
            check(out.contains("RP_DONE")) { "Root install didn't finish: ${out.trim().take(160)}" }
            print(
                "[+] Patched $pkg in place — no re-sign, save data kept." +
                    if (gadget) " Set mode to Gadget, pick $pkg as target, then Launch." else " Relaunch $pkg to load your libraries.",
            )
        } finally {
            inApk.delete()
            ext.listFiles { f -> f.name.startsWith("rp-") }?.forEach { it.delete() }
        }
    }

    /**
     * Quest can only show the "Allow debugging?" prompt on the main account, so the app on other
     * accounts can't get its own key approved. Copy this copy's approved key into theirs. run-as
     * works because the app is debuggable; the key goes app-to-app through a pipe, never to a shared file.
     */
    fun shareKey() = task("Share connection") {
        val pkg = ctx.packageName
        val me = ctx.applicationInfo.uid / 100_000
        val others = Regex("UserInfo\\{(\\d+):").findAll(shell("pm list users")).map { it.groupValues[1].toInt() }.filter { it != me }.toList()
        var shared = 0
        for (u in others) {
            if (!shell("pm list packages --user $u $pkg").contains("package:$pkg")) continue
            // Quest stops an account when you switch away, and a stopped account's app storage
            // doesn't exist to run-as. Start it in the background and wait (up to 20s) for its storage.
            val ready = shell(
                "am start-user $u >/dev/null 2>&1; i=0; until run-as $pkg --user $u true 2>/dev/null; do " +
                    "i=\$((i+1)); [ \$i -ge 20 ] && break; sleep 1; done; run-as $pkg --user $u true 2>/dev/null && echo READY"
            )
            if (!ready.contains("READY")) {
                print("[!] Couldn't open account $u's storage. If it has a PIN, switch to it once, come back and try again.")
                continue
            }
            val out = shell(
                "ok=OK; for f in adb.key adb.crt; do run-as $pkg --user $me cat files/\$f | " +
                    "run-as $pkg --user $u sh -c \"cat > files/\$f\" || ok=FAIL; done; echo \$ok"
            )
            if (out.trim().endsWith("OK")) { shared++; print("[+] Shared with Quest account $u.") }
            else print("[!] Couldn't share with account $u: ${out.trim().take(120)}")
        }
        print(if (others.isEmpty()) "[*] No other accounts on this headset." else "[*] Shared with $shared account(s). Open the app there and press Auto.")
    }

    fun checks() = task("Checks") {
        print("[*] Running checks...")
        print("  adb shell user: " + shell("id -un").trim())
        print("  root (su): " + if (hasRoot()) "yes - local injection" else "no")
        print("  frida-inject: " + shell("$INJECT_BIN --version 2>&1 | grep -v -i selinux || echo missing").trim().take(80))
        print("  $serverName (port $serverPort): " + shell("pidof $serverName || echo not running").trim())
        if (target.isNotEmpty()) print("  $target pid: " + shell("pidof $target || echo not running").trim())
    }
}

const val SHELL_END = "__NFI_END__"

/** Output up to [SHELL_END], never reading past it (past it is where libadb can block forever). */
fun readToMarker(r: java.io.BufferedReader): String = buildString {
    while (true) {
        val line = r.readLine()?.trimEnd('\r') ?: break
        if (line.endsWith(SHELL_END)) { append(line.removeSuffix(SHELL_END)); break }
        append(line).append('\n')
    }
}

/**
 * Shell commands that append [bytes] to [path], base64 in chunks. 64 KB keeps each command well
 * under Linux's 128 KB limit for one argument; a multiple of 4 lets every chunk decode on its own.
 */
fun pushCommands(bytes: ByteArray, path: String): List<String> =
    java.util.Base64.getEncoder().encodeToString(bytes).chunked(65_536)
        .map { "echo '$it' | base64 -d >> '$path'" }

/** Frida's release asset for [version] on an Android [abi] (Build.SUPPORTED_ABIS name). */
fun fridaInjectUrl(version: String, abi: String): String {
    val arch = when (abi) {
        "arm64-v8a" -> "arm64"; "armeabi-v7a" -> "arm"; "x86_64" -> "x86_64"; "x86" -> "x86"
        else -> error("No frida-inject build for $abi")
    }
    return "https://github.com/frida/frida/releases/download/$version/frida-inject-$version-android-$arch.xz"
}
