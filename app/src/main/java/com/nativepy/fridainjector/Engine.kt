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

data class Script(val file: String, val enabled: Boolean) {
    val name get() = file.removeSuffix(".js")
}

@SuppressLint("StaticFieldLeak") // holds the application context only
object NFI {
    const val TMP = "/data/local/tmp/nfi"
    const val BUNDLE = "$TMP/bundle.js"
    const val INJECT_BIN = "/data/local/tmp/frida-inject"
    const val DISCORD_NAME = "Native.py"
    const val DISCORD_ID = "1340057337251237948"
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
    var connected by mutableStateOf(false)
    var busy by mutableStateOf(false)
    private val modeState = mutableStateOf("gadget")
    var mode: String
        get() = modeState.value
        set(v) { modeState.value = v; prefs.edit().putString("mode", v).apply() }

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

    private val il2cppFile get() = File(ctx.filesDir, "il2cpp-bridge.js")
    val il2cppReady get() = ::ctx.isInitialized && il2cppFile.exists()

    val scriptDir get() = File(ctx.filesDir, "scripts").apply { mkdirs() }
    private val ext get() = ctx.getExternalFilesDir(null)!!.apply { mkdirs() }

    fun init(c: Context) {
        if (::ctx.isInitialized) return
        ctx = c.applicationContext
        mode = prefs.getString("mode", "gadget")!!
        target = prefs.getString("target", "")!!
        il2cpp = prefs.getBoolean("il2cpp", false)
        injectDelay = prefs.getInt("delay", 5)
        val arr = JSONArray(prefs.getString("scripts", "[]"))
        for (i in 0 until arr.length()) arr.getJSONObject(i).let {
            if (File(scriptDir, it.getString("f")).exists()) scripts += Script(it.getString("f"), it.getBoolean("on"))
        }
        print("NativeFridaInjector ready. Made by $DISCORD_NAME")
        // Silent reconnect if this headset was paired before.
        if (File(ctx.filesDir, "adb.key").exists()) task("Auto-connect", quiet = true) { connect(null) }
    }

    // ---------- console / tasks ----------

    fun print(line: String) = main.post {
        log += line
        if (log.size > 800) log.removeRange(0, log.size - 800)
    }

    fun task(label: String, quiet: Boolean = false, block: suspend () -> Unit) = scope.launch {
        main.post { busy = true }
        try { block() } catch (e: CancellationException) {
            print("[*] $label cancelled.")
        } catch (e: Throwable) {
            if (!quiet) print("[!] $label failed: ${e.message ?: e.javaClass.simpleName}")
        } finally { main.post { busy = false } }
    }

    // ---------- settings ----------

    /** Store the compiled frida-il2cpp-bridge, prepended to every bundle when enabled. */
    fun setIl2cppBridge(code: String) {
        il2cppFile.writeText(code)
        print("[+] IL2CPP bridge set (${code.length} bytes).")
    }

    private val PKG = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    // ---------- ADB ----------

    private fun mgr(): AdbMgr { if (!::adb.isInitialized) adb = AdbMgr(ctx); return adb }

    fun pair(port: Int, code: String) {
        val ok = mgr().pair("127.0.0.1", port, code.trim())
        print(if (ok) "[+] Paired with headset. Now connect at the top of Setup." else "[!] Pairing was rejected; check the code.")
    }

    /** Last port that connected; 0 if none. */
    val savedPort get() = prefs.getInt("port", 0)

    /**
     * Works for the Wireless debugging port and for a plain `adb tcpip` port like 5555 (no pairing;
     * the headset asks to allow this app once). port == null -> last good port, then 5555, then mDNS.
     */
    fun connect(port: Int?) {
        val m = mgr()
        val tries = if (port != null) listOf(port) else listOf(savedPort, 5555).filter { it > 0 }.distinct()
        for (p in tries) {
            if (m.isConnected) break
            if (port == null) print("[*] Trying port $p...")
            if (runCatching { m.connect("127.0.0.1", p) }.getOrElse { if (port != null) throw it; false })
                prefs.edit().putInt("port", p).apply()
        }
        if (port == null && !m.isConnected) { print("[*] Looking for Wireless debugging..."); m.connectTls(ctx, 6000) }
        connected = m.isConnected // connect() returns false when already connected, so ask the connection
        print(if (connected) "[+] ADB connected." else "[!] Could not connect. Is Wireless debugging on, or did you run adb tcpip?")
    }

    /**
     * Runs [cmd] and returns its output. Reads up to our own end marker instead of EOF: libadb 3.1.1
     * loses a CLSE that arrives while output is still queued (AdbStream "pending close") and then
     * blocks forever, which fast loopback `adb tcpip` connections hit almost every time.
     */
    fun shell(cmd: String): String {
        check(connected) { "ADB not connected (see Setup)" }
        return mgr().openStream("shell:$cmd; echo $SHELL_END").use { readToMarker(it.openInputStream().bufferedReader()) }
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
        scripts.forEach { arr.put(JSONObject().put("f", it.file).put("on", it.enabled)) }
        prefs.edit().putString("scripts", arr.toString()).apply()
    }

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
    fun bundle(extra: String?): String = buildString {
        append("// NativeFridaInjector bundle - by $DISCORD_NAME\n")
        // IL2CPP bridge must load first and NOT be wrapped (it publishes the global Il2Cpp).
        if (il2cpp && il2cppFile.exists()) append("// ===== frida-il2cpp-bridge =====\n").append(il2cppFile.readText()).append("\n")
        val parts = scripts.filter { it.enabled }.map { it.name to readScript(it) } +
            listOfNotNull(extra?.takeIf { it.isNotBlank() }?.let { "Executor" to it })
        for ((name, code) in parts) {
            val q = JSONObject.quote(name)
            append("\n// ===== $name =====\n(function () {\ntry {\n$code\n} catch (e) { console.error('[NFI] ' + $q + ' failed: ' + (e.stack || e)); }\n})();\n")
            append("console.log('[NFI] loaded ' + $q);\n")
        }
    }

    /** Copies the bundle to /data/local/tmp where both su and the gadget can read it. */
    private fun stage(js: String) {
        val f = File(ext, "bundle.js").apply { writeText(js) }
        val out = shell("mkdir -p $TMP && cp '${f.absolutePath}' $BUNDLE && chmod 755 $TMP && chmod 644 $BUNDLE && echo OK")
        check(out.contains("OK")) { "Could not stage bundle: ${out.trim()}" }
    }

    private fun needTarget() = check(target.isNotEmpty()) { "Pick a target game first" }

    /** Inject into the running game (root) or hot-reload the gadget script (gadget). */
    fun execute(editor: String?) = task("Execute") {
        needTarget()
        val js = bundle(editor)
        stage(js)
        if (mode == "root") {
            val pid = shell("pidof $target").trim().split(" ").firstOrNull().orEmpty()
            check(pid.isNotEmpty()) { "$target is not running. Use Launch instead." }
            print("[*] Injecting into $target (pid $pid)...")
            stream("su -c '$INJECT_BIN -p $pid -s $BUNDLE'", "inject")
        } else {
            print("[*] Bundle updated, gadget will hot-reload it (${js.length} bytes).")
            ensureLogcat()
        }
    }

    /** Kill + relaunch the game with every enabled script loaded from the first frame. */
    fun launch(editor: String?) = task("Launch") {
        needTarget()
        stage(bundle(editor))
        shell("am force-stop $target")
        if (mode == "root") {
            print("[*] Spawning $target with scripts...")
            stream("su -c '$INJECT_BIN -f $target -s $BUNDLE'", "inject")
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
                print("[*] Injecting into $target (pid $pid)...")
                stream("su -c '$INJECT_BIN -p $pid -s $BUNDLE'", "inject")
            } else print("[*] Bundle handed to the gadget (${js.length} bytes).")
        }
    }

    private fun startApp() {
        val intent = ctx.packageManager.getLaunchIntentForPackage(target)
        if (intent != null) main.post { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        else shell("monkey -p $target 1")
    }

    fun kill() = task("Stop") {
        delayed?.cancel()
        synchronized(streams) { streams.toList() }.forEach { runCatching { it.close() } }
        if (mode == "root") shell("su -c 'pkill -f frida-inject'")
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

    fun installInject(bin: ByteArray) = task("Install frida-inject") {
        val f = File(ext, "frida-inject").apply { writeBytes(bin) }
        print(shell("cp '${f.absolutePath}' $INJECT_BIN && chmod 755 $INJECT_BIN && $INJECT_BIN --version 2>&1").trim()
            .let { "[+] frida-inject installed: $it" })
    }

    fun checks() = task("Checks") {
        print("[*] Running checks...")
        print("  adb shell user: " + shell("id -un").trim())
        print("  root (su): " + shell("su -c id 2>&1 || echo none").trim().take(80))
        print("  frida-inject: " + shell("$INJECT_BIN --version 2>&1 || echo missing").trim().take(80))
        print("  frida-server: " + shell("pidof frida-server || echo not running").trim())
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
