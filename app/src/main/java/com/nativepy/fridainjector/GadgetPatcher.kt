package com.nativepy.fridainjector

import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import com.android.apksig.ApkSigner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Pure APK/ELF surgery for injecting frida-gadget into an app, with no Android dependencies so it
 * can be unit-tested on a plain JVM. Device I/O (pull, sign, install) lives in [Engine].
 */
object GadgetPatcher {

    // ---- ELF64 / AArch64 constants ----
    private const val PT_LOAD = 1L
    private const val PT_DYNAMIC = 2L
    private const val PT_PHDR = 6L
    private const val PF_RW = 6 // PF_R | PF_W
    private const val DT_NULL = 0L
    private const val DT_NEEDED = 1L
    private const val DT_STRTAB = 5L
    private const val DT_STRSZ = 10L
    private const val PHENT = 56 // Elf64_Phdr size
    private const val DYNENT = 16 // Elf64_Dyn size
    private const val PAGE = 0x4000L // arm64 on Quest uses 16K pages

    /**
     * Returns a copy of ELF shared object [elf] with [libName] added as a DT_NEEDED dependency, so
     * the dynamic linker loads it whenever this library is loaded.
     *
     * Everything the linker reads by DT_* pointer — the program-header table, the dynamic array
     * (grown by one entry) and the string table (grown by the new name) — is copied into one fresh
     * page-aligned writable PT_LOAD at the end of the file, and the ELF header / PT_PHDR / PT_DYNAMIC
     * are repointed at the copies. The string table must physically grow because bionic bounds-checks
     * name offsets against DT_STRSZ, and relocating the dynamic array avoids depending on spare
     * DT_NULL padding. The originals are left in place as dead bytes.
     */
    fun addNeeded(elf: ByteArray, libName: String): ByteArray {
        val b = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN)
        require(elf.size > 64 && elf[0] == 0x7F.toByte() && elf[1] == 'E'.code.toByte()) { "not an ELF file" }
        require(elf[4] == 2.toByte()) { "not ELF64 (arm64 expected)" }

        val phoff = b.getLong(0x20)
        require(b.getShort(0x36).toInt() == PHENT) { "unexpected program header size" }
        val phnum = b.getShort(0x38).toInt()

        var dynOff = -1L; var dynSize = 0L; var phdrEntryIdx = -1
        val loads = ArrayList<LongArray>() // [offset, vaddr, filesz]
        var maxVEnd = 0L
        for (i in 0 until phnum) {
            val p = (phoff + i * PHENT.toLong()).toInt()
            val type = b.getInt(p).toLong() and 0xFFFFFFFFL
            when (type) {
                PT_DYNAMIC -> { dynOff = b.getLong(p + 8); dynSize = b.getLong(p + 32) }
                PT_PHDR -> phdrEntryIdx = i
                PT_LOAD -> {
                    loads.add(longArrayOf(b.getLong(p + 8), b.getLong(p + 16), b.getLong(p + 32)))
                    maxVEnd = maxOf(maxVEnd, b.getLong(p + 16) + b.getLong(p + 40))
                }
            }
        }
        require(dynOff >= 0) { "no PT_DYNAMIC" }

        fun vaddrToOff(v: Long): Long {
            for (l in loads) if (v >= l[1] && v < l[1] + l[2]) return l[0] + (v - l[1])
            error("vaddr 0x${v.toString(16)} not mapped")
        }

        // Read the dynamic array into entries; find STRTAB/STRSZ and where the terminating DT_NULL is.
        val entries = ArrayList<LongArray>() // [tag, val]
        var firstNull = -1
        for (i in 0 until (dynSize / DYNENT).toInt()) {
            val e = (dynOff + i * DYNENT.toLong()).toInt()
            val tag = b.getLong(e); val value = b.getLong(e + 8)
            entries.add(longArrayOf(tag, value))
            if (tag == DT_NULL && firstNull < 0) firstNull = i
        }
        require(firstNull >= 0) { "no DT_NULL terminator in .dynamic" }
        val strtabVaddr = entries.first { it[0] == DT_STRTAB }[1]
        val strsz = entries.first { it[0] == DT_STRSZ }[1]
        val oldStrtabOff = vaddrToOff(strtabVaddr)

        // Idempotent: if libName is already a DT_NEEDED (re-patching a patched game), leave the ELF as-is.
        val already = entries.filter { it[0] == DT_NEEDED }.any { d ->
            var end = (oldStrtabOff + d[1]).toInt(); while (end < elf.size && elf[end].toInt() != 0) end++
            String(elf, (oldStrtabOff + d[1]).toInt(), end - (oldStrtabOff + d[1]).toInt(), Charsets.US_ASCII) == libName
        }
        if (already) return elf

        val nameBytes = libName.toByteArray(Charsets.US_ASCII) + 0
        val newStrsz = strsz + nameBytes.size

        // Build the grown dynamic array: insert DT_NEEDED(pointing past the old table) before DT_NULL.
        val newDyn = ArrayList<LongArray>(entries.subList(0, firstNull))
        newDyn.add(longArrayOf(DT_NEEDED, strsz))
        newDyn.addAll(entries.subList(firstNull, entries.size))

        // Lay out one new writable segment at EOF: [phdr table][dynamic][dynstr].
        val newPhnum = phnum + 1
        val segOff = align(elf.size.toLong(), PAGE)
        val segVaddr = align(maxVEnd, PAGE) // segOff and segVaddr both page-aligned -> congruent mod PAGE
        val phOff = segOff
        val dynNewOff = align(phOff + newPhnum * PHENT.toLong(), 8)
        val dynstrOff = align(dynNewOff + newDyn.size * DYNENT.toLong(), 8)
        fun off2vaddr(o: Long) = segVaddr + (o - segOff)
        val segFilesz = (dynstrOff - segOff) + newStrsz

        // Apply STRTAB/STRSZ changes to the relocated dynamic array (the live one).
        for (d in newDyn) when (d[0]) {
            DT_STRTAB -> d[1] = off2vaddr(dynstrOff)
            DT_STRSZ -> d[1] = newStrsz
        }

        val buf = ByteArray((segOff + segFilesz).toInt())
        System.arraycopy(elf, 0, buf, 0, elf.size)
        val out = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        // Relocated program headers: copy originals, repoint PT_PHDR and PT_DYNAMIC, append new PT_LOAD.
        System.arraycopy(elf, phoff.toInt(), buf, phOff.toInt(), phnum * PHENT)
        fun setPhdr(i: Int, type: Long, flags: Int, off: Long, vaddr: Long, filesz: Long, memsz: Long, al: Long) {
            val e = (phOff + i * PHENT.toLong()).toInt()
            out.putInt(e, type.toInt()); out.putInt(e + 4, flags)
            out.putLong(e + 8, off); out.putLong(e + 16, vaddr); out.putLong(e + 24, vaddr)
            out.putLong(e + 32, filesz); out.putLong(e + 40, memsz); out.putLong(e + 48, al)
        }
        if (phdrEntryIdx >= 0)
            setPhdr(phdrEntryIdx, PT_PHDR, PF_RW, phOff, off2vaddr(phOff), newPhnum * PHENT.toLong(), newPhnum * PHENT.toLong(), 8)
        // relocate PT_DYNAMIC to the grown copy
        run {
            var di = -1
            for (i in 0 until phnum) if ((b.getInt((phoff + i * PHENT.toLong()).toInt()).toLong() and 0xFFFFFFFFL) == PT_DYNAMIC) di = i
            setPhdr(di, PT_DYNAMIC, PF_RW, dynNewOff, off2vaddr(dynNewOff), newDyn.size * DYNENT.toLong(), newDyn.size * DYNENT.toLong(), 8)
        }
        setPhdr(phnum, PT_LOAD, PF_RW, segOff, segVaddr, segFilesz, segFilesz, PAGE)

        // Write the grown dynamic array and the grown string table.
        for ((i, d) in newDyn.withIndex()) {
            val e = (dynNewOff + i * DYNENT.toLong()).toInt()
            out.putLong(e, d[0]); out.putLong(e + 8, d[1])
        }
        System.arraycopy(elf, oldStrtabOff.toInt(), buf, dynstrOff.toInt(), strsz.toInt())
        System.arraycopy(nameBytes, 0, buf, (dynstrOff + strsz).toInt(), nameBytes.size)

        // Section headers must agree with the relocated dynamic/strtab, or Android 14+ rejects the
        // library ("`.dynamic` section has invalid offset ... expected to match PT_DYNAMIC offset").
        val shoff = b.getLong(0x28)
        val shnum = b.getShort(0x3c).toInt()
        if (shoff > 0 && b.getShort(0x3a).toInt() == 64) for (i in 0 until shnum) {
            val sh = (shoff + i * 64L).toInt()
            val type = b.getInt(sh + 4).toLong() and 0xFFFFFFFFL
            when {
                type == 6L -> { // SHT_DYNAMIC
                    out.putLong(sh + 16, off2vaddr(dynNewOff)); out.putLong(sh + 24, dynNewOff)
                    out.putLong(sh + 32, newDyn.size * DYNENT.toLong())
                }
                type == 3L && b.getLong(sh + 16) == strtabVaddr -> { // .dynstr at the DT_STRTAB address
                    out.putLong(sh + 16, off2vaddr(dynstrOff)); out.putLong(sh + 24, dynstrOff)
                    out.putLong(sh + 32, newStrsz)
                }
            }
        }

        // Point the ELF header at the relocated program-header table.
        out.putLong(0x20, phOff)
        out.putShort(0x38, newPhnum.toShort())
        return buf
    }

    private fun align(v: Long, a: Long) = (v + a - 1) / a * a

    /**
     * True if ELF [elf] defines (exports) a JNI_OnLoad symbol — meaning it must be loaded via
     * System.loadLibrary to bootstrap, not a plain DT_NEEDED (whose JNI_OnLoad is never called).
     * Assumes the common layout where .dynsym immediately precedes .dynstr.
     */
    fun exportsJniOnLoad(elf: ByteArray): Boolean {
        if (elf.size < 64 || elf[0] != 0x7F.toByte() || elf[4] != 2.toByte()) return false
        val b = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN)
        val phoff = b.getLong(0x20); val phnum = b.getShort(0x38).toInt()
        var dynOff = -1L; var dynSize = 0L
        val loads = ArrayList<LongArray>()
        for (i in 0 until phnum) {
            val p = (phoff + i * PHENT.toLong()).toInt()
            when (b.getInt(p).toLong() and 0xFFFFFFFFL) {
                PT_DYNAMIC -> { dynOff = b.getLong(p + 8); dynSize = b.getLong(p + 32) }
                PT_LOAD -> loads.add(longArrayOf(b.getLong(p + 8), b.getLong(p + 16), b.getLong(p + 32)))
            }
        }
        if (dynOff < 0) return false
        fun v2o(v: Long): Long { for (l in loads) if (v >= l[1] && v < l[1] + l[2]) return l[0] + (v - l[1]); return -1 }
        var strtab = -1L; var symtab = -1L; var syment = 24L
        for (i in 0 until (dynSize / DYNENT).toInt()) {
            val e = (dynOff + i * DYNENT.toLong()).toInt()
            when (b.getLong(e)) {
                DT_NULL -> break
                DT_STRTAB -> strtab = v2o(b.getLong(e + 8))
                6L -> symtab = v2o(b.getLong(e + 8)) // DT_SYMTAB
                11L -> syment = b.getLong(e + 8)     // DT_SYMENT
            }
        }
        if (strtab < 0 || symtab < 0 || symtab >= strtab || syment <= 0) return false
        val n = ((strtab - symtab) / syment).toInt()
        for (i in 0 until n) {
            val s = (symtab + i * syment).toInt()
            if (s + 8 > elf.size) break
            val nameOff = b.getInt(s).toLong() and 0xFFFFFFFFL // st_name
            val shndx = b.getShort(s + 6).toInt()              // st_shndx (0 = undefined/import)
            if (nameOff == 0L || shndx == 0) continue
            val start = (strtab + nameOff).toInt()
            if (start >= elf.size) continue
            var end = start; while (end < elf.size && elf[end].toInt() != 0) end++
            if (String(elf, start, end - start, Charsets.US_ASCII) == "JNI_OnLoad") return true
        }
        return false
    }

    /** Frida gadget config that reloads our staged bundle, matching Engine's gadget mode. */
    fun gadgetConfig(bundlePath: String): String =
        """{"interaction":{"type":"script","path":"$bundlePath","on_change":"reload"}}"""

    // ---- APK repack ----

    /** Native-lib names, in the order we try to patch, that Unity/common engines load at startup. */
    val STARTUP_LIBS = listOf("libmain.so", "libunity.so", "libil2cpp.so", "libgodot_android.so", "libUE4.so", "libUnreal.so")

    /** Lists the arm64 `.so` names in [apk], so the UI can pick/confirm the one to patch. */
    fun arm64Libs(apk: File): List<String> = ZipFile(apk).use { z ->
        z.entries().asSequence().map { it.name }
            .filter { it.startsWith("lib/arm64-v8a/") && it.endsWith(".so") }
            .map { it.removePrefix("lib/arm64-v8a/") }.toList()
    }

    /** Raw bytes of the arm64 `.so` named [name] (basename) inside [apk]. */
    fun libBytes(apk: File, name: String): ByteArray = ZipFile(apk).use { z ->
        val e = z.getEntry("lib/arm64-v8a/$name") ?: error("lib/arm64-v8a/$name isn't in the APK")
        z.getInputStream(e).use { it.readBytes() }
    }

    /**
     * Writes [outApk] (unsigned) = [inApk] with [targetLib] patched to depend on libgadget.so, the
     * gadget and its config added under lib/arm64-v8a/, the old signature dropped, and the manifest's
     * extractNativeLibs forced on so the gadget and config get unpacked to disk (the gadget finds its
     * config next to itself). resources.arsc and other STORED entries keep their method/alignment.
     */
    fun repack(inApk: File, outApk: File, gadgetSo: ByteArray, gadgetConfig: ByteArray, targetLib: String) {
        val dir = "lib/arm64-v8a/"
        ZipFile(inApk).use { zip ->
            ZipOutputStream(outApk.outputStream().buffered()).use { out ->
                var patched = false
                val it = zip.entries()
                while (it.hasMoreElements()) {
                    val e = it.nextElement()
                    if (e.isDirectory) continue
                    val name = e.name
                    if (name.startsWith("META-INF/") &&
                        (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA") ||
                            name.endsWith(".EC") || name == "META-INF/MANIFEST.MF")) continue // apksig re-adds
                    if (name == dir + "libgadget.so" || name == dir + "libgadget.config.so") continue // avoid dupes
                    when (name) {
                        dir + targetLib -> {
                            patched = true
                            writeEntry(out, name, addNeeded(zip.getInputStream(e).readBytes(), "libgadget.so"), store = false)
                        }
                        "AndroidManifest.xml" ->
                            writeEntry(out, name, setExtractNativeLibs(zip.getInputStream(e).readBytes(), true), store = e.method == ZipEntry.STORED)
                        else -> copyEntry(out, e, zip.getInputStream(e)) // stream: bounds memory on big game APKs
                    }
                }
                require(patched) { "couldn't find $dir$targetLib in the APK" }
                writeEntry(out, dir + "libgadget.so", gadgetSo, store = false)
                writeEntry(out, dir + "libgadget.config.so", gadgetConfig, store = false)
            }
        }
    }

    /** Copies [src] through unchanged, preserving its compression method (so STORED stays aligned). */
    private fun copyEntry(out: ZipOutputStream, src: ZipEntry, input: java.io.InputStream) {
        val e = ZipEntry(src.name)
        if (src.method == ZipEntry.STORED) {
            e.method = ZipEntry.STORED; e.size = src.size; e.compressedSize = src.compressedSize; e.crc = src.crc
        } else e.method = ZipEntry.DEFLATED
        out.putNextEntry(e); input.use { it.copyTo(out) }; out.closeEntry()
    }

    private fun writeEntry(out: ZipOutputStream, name: String, data: ByteArray, store: Boolean) {
        val e = ZipEntry(name)
        if (store) {
            e.method = ZipEntry.STORED
            e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
            e.crc = CRC32().apply { update(data) }.value
        } else e.method = ZipEntry.DEFLATED
        out.putNextEntry(e); out.write(data); out.closeEntry()
    }

    /** A throwaway RSA key + self-signed cert to resign patched APKs. Not the adb key. */
    fun newSigningKey(): Pair<PrivateKey, X509Certificate> {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val name = X500Name("CN=NativeFridaInjector Resign")
        val from = Date(); val to = Date(from.time + 3650L * 86_400_000L)
        val info = X509CertInfo().apply {
            set("version", CertificateVersion(2))
            set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
            set("algorithmID", CertificateAlgorithmId(AlgorithmId.get("SHA256withRSA")))
            set("subject", CertificateSubjectName(name))
            set("key", CertificateX509Key(pair.public))
            set("validity", CertificateValidity(from, to))
            set("issuer", CertificateIssuerName(name))
        }
        val cert = X509CertImpl(info).apply { sign(pair.private, "SHA256withRSA") }
        return pair.private to cert
    }

    fun signApk(input: File, output: File, key: PrivateKey, cert: X509Certificate) {
        val cfg = ApkSigner.SignerConfig.Builder("CERT", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(cfg)).setInputApk(input).setOutputApk(output)
            .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .build().sign()
    }

    // ---- binary AndroidManifest.xml (AXML) ----

    /**
     * Returns [axml] with the `<application android:extractNativeLibs>` attribute set to [value] in
     * place (same length). If the attribute isn't present the bytes are returned unchanged — older
     * apps default to extracting anyway. Matches the attribute by its decoded name, so no resource-id
     * constant is needed. Leaves the file untouched on any structural surprise rather than corrupting it.
     */
    fun setExtractNativeLibs(axml: ByteArray, value: Boolean): ByteArray {
        try {
            val b = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
            var strings: List<String>? = null
            var off = 8 // after the file chunk header
            while (off + 8 <= axml.size) {
                val type = b.getShort(off).toInt() and 0xFFFF
                val size = b.getInt(off + 4)
                if (size <= 0) break
                when (type) {
                    0x0001 -> strings = decodeStringPool(b, off)
                    0x0102 -> if (strings != null) flipAttr(b, off, strings, value) // START_ELEMENT
                }
                off += size
            }
        } catch (_: Exception) { /* leave unchanged */ }
        return axml
    }

    private fun flipAttr(b: ByteBuffer, elemOff: Int, strings: List<String>, value: Boolean) {
        val ext = elemOff + 16 // ResXMLTree_attrExt
        val attrStart = ext + (b.getShort(elemOff + 24).toInt() and 0xFFFF)
        val attrSize = b.getShort(elemOff + 26).toInt() and 0xFFFF
        val count = b.getShort(elemOff + 28).toInt() and 0xFFFF
        for (i in 0 until count) {
            val a = attrStart + i * attrSize
            val nameIdx = b.getInt(a + 4)
            if (strings.getOrNull(nameIdx) == "extractNativeLibs") {
                // ResXMLTree_attribute = ns(4) name(4) rawValue(4), then Res_value at a+12:
                //   size(2)=8, res0(1)=0, dataType(1), data(4).
                b.putShort(a + 12, 8)
                b.put(a + 14, 0)
                b.put(a + 15, 0x12.toByte()) // TYPE_INT_BOOLEAN
                b.putInt(a + 16, if (value) -1 else 0)
            }
        }
    }

    private fun decodeStringPool(b: ByteBuffer, off: Int): List<String> {
        val count = b.getInt(off + 8)
        val flags = b.getInt(off + 16)
        val stringsStart = off + b.getInt(off + 20)
        val utf8 = (flags and (1 shl 8)) != 0
        val out = ArrayList<String>(count)
        for (i in 0 until count) {
            val p = stringsStart + b.getInt(off + 28 + i * 4)
            out.add(if (utf8) decodeUtf8(b, p) else decodeUtf16(b, p))
        }
        return out
    }

    private fun decodeUtf8(b: ByteBuffer, p: Int): String {
        var q = p
        if ((b.get(q).toInt() and 0x80) != 0) q++ // skip 2-byte char count
        q++
        var len = b.get(q).toInt() and 0xFF
        q++
        if ((len and 0x80) != 0) { len = (len and 0x7F) shl 8 or (b.get(q).toInt() and 0xFF); q++ }
        val bytes = ByteArray(len); for (i in 0 until len) bytes[i] = b.get(q + i)
        return String(bytes, Charsets.UTF_8)
    }

    private fun decodeUtf16(b: ByteBuffer, p: Int): String {
        var q = p
        var len = b.getShort(q).toInt() and 0xFFFF; q += 2
        if ((len and 0x8000) != 0) { len = (len and 0x7FFF) shl 16 or (b.getShort(q).toInt() and 0xFFFF); q += 2 }
        val chars = CharArray(len); for (i in 0 until len) chars[i] = b.getShort(q + i * 2).toInt().toChar()
        return String(chars)
    }
}
