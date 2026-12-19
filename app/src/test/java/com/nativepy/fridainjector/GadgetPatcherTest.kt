package com.nativepy.fridainjector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GadgetPatcherTest {

    // tests run with working dir = module (app/)
    private fun res(name: String) = File("src/test/resources/$name").readBytes()

    /** Minimal re-parse: returns the DT_NEEDED library names of an ELF64, following the (possibly moved) STRTAB. */
    private fun neededNames(elf: ByteArray): List<String> {
        val b = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN)
        val phoff = b.getLong(0x20); val phnum = b.getShort(0x38).toInt()
        var dynOff = -1L; var dynSize = 0L
        val loads = ArrayList<LongArray>()
        for (i in 0 until phnum) {
            val p = (phoff + i * 56L).toInt()
            when (b.getInt(p).toLong() and 0xFFFFFFFFL) {
                2L -> { dynOff = b.getLong(p + 8); dynSize = b.getLong(p + 32) }
                1L -> loads.add(longArrayOf(b.getLong(p + 8), b.getLong(p + 16), b.getLong(p + 32)))
            }
        }
        fun off(v: Long): Long { for (l in loads) if (v >= l[1] && v < l[1] + l[2]) return l[0] + (v - l[1]); error("unmapped $v") }
        var strtab = -1L; var strsz = -1L
        val needed = ArrayList<Long>()
        for (i in 0 until (dynSize / 16).toInt()) {
            val e = (dynOff + i * 16L).toInt()
            when (b.getLong(e)) {
                5L -> strtab = b.getLong(e + 8)
                10L -> strsz = b.getLong(e + 8)
                1L -> needed.add(b.getLong(e + 8))
            }
        }
        val base = off(strtab)
        return needed.map { o ->
            // bionic rejects offsets >= strsz, so assert that too
            assertTrue("NEEDED offset $o past DT_STRSZ $strsz", o < strsz)
            val start = (base + o).toInt()
            var end = start; while (elf[end].toInt() != 0) end++
            String(elf, start, end - start, Charsets.US_ASCII)
        }
    }

    private fun checkRoundTrip(resName: String) {
        val orig = res(resName)
        val before = neededNames(orig)
        val patched = GadgetPatcher.addNeeded(orig, "libgadget.so")
        val after = neededNames(patched)

        assertEquals("existing deps preserved and new one appended", before + "libgadget.so", after)
        assertTrue("file grew", patched.size > orig.size)
        // Android 14+ rejects a lib whose SHT_DYNAMIC offset != PT_DYNAMIC offset: they must match.
        val b = ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN)
        var ptDynOff = -1L
        val phoff = b.getLong(0x20); val phnum = b.getShort(0x38).toInt()
        for (i in 0 until phnum) { val p = (phoff + i * 56L).toInt(); if ((b.getInt(p).toLong() and 0xFFFFFFFFL) == 2L) ptDynOff = b.getLong(p + 8) }
        val shoff = b.getLong(0x28); val shnum = b.getShort(0x3c).toInt()
        var shDynOff = -2L
        for (i in 0 until shnum) { val s = (shoff + i * 64L).toInt(); if ((b.getInt(s + 4).toLong() and 0xFFFFFFFFL) == 6L) shDynOff = b.getLong(s + 24) }
        assertEquals("SHT_DYNAMIC offset matches PT_DYNAMIC", ptDynOff, shDynOff)
        File("build/patched-$resName").apply { parentFile.mkdirs(); writeBytes(patched) }
    }

    @Test fun patchesLargeLib() = checkRoundTrip("test-arm64-a.so")
    @Test fun patchesSmallLib() = checkRoundTrip("test-arm64-b.so")

    private fun buildApk(f: File) {
        java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
            // resources.arsc must stay STORED; prove repack preserves that
            val arsc = ByteArray(32) { it.toByte() }
            z.putNextEntry(java.util.zip.ZipEntry("resources.arsc").apply {
                method = java.util.zip.ZipEntry.STORED; size = 32; compressedSize = 32
                crc = java.util.zip.CRC32().apply { update(arsc) }.value
            }); z.write(arsc); z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("AndroidManifest.xml")); z.write(res("test-manifest.axml")); z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("lib/arm64-v8a/libmain.so")); z.write(res("test-arm64-b.so")); z.closeEntry()
        }
    }

    @Test fun repackAndSignProducesValidApk() {
        File("build").mkdirs()
        val input = File("build/patch-input.apk").apply { buildApk(this) }
        val unsigned = File("build/patch-unsigned.apk")
        GadgetPatcher.repack(input, unsigned, "GADGET".toByteArray(), GadgetPatcher.gadgetConfig("/data/local/tmp/nfi/bundle.js").toByteArray(), "libmain.so")

        java.util.zip.ZipFile(unsigned).use { z ->
            assertTrue("gadget added", z.getEntry("lib/arm64-v8a/libgadget.so") != null)
            assertTrue("config added", z.getEntry("lib/arm64-v8a/libgadget.config.so") != null)
            assertEquals("resources.arsc kept uncompressed", java.util.zip.ZipEntry.STORED, z.getEntry("resources.arsc").method)
            val main = z.getInputStream(z.getEntry("lib/arm64-v8a/libmain.so")).readBytes()
            assertTrue("libmain patched", neededNames(main).contains("libgadget.so"))
        }

        val (key, cert) = GadgetPatcher.newSigningKey()
        val signed = File("build/patch-signed.apk")
        GadgetPatcher.signApk(unsigned, signed, key, cert)
        assertTrue("signed apk written", signed.length() > unsigned.length() - 4096)
    }

    @Test fun manifestFlipLeavesLengthAndDecodes() {
        val m = res("test-manifest.axml")
        val out = GadgetPatcher.setExtractNativeLibs(m, true)
        assertEquals("same length (in-place)", m.size, out.size)
        // The flag must actually read back as a valid INT_BOOLEAN true, or the installer ignores it.
        val (type, data) = readExtractNativeLibs(out)
        assertEquals("dataType INT_BOOLEAN", 0x12, type)
        assertTrue("extractNativeLibs true", data != 0)
        assertEquals("flip to false works too", 0, readExtractNativeLibs(GadgetPatcher.setExtractNativeLibs(m, false)).second)
    }

    /** Parse the binary manifest and return (dataType, data) of the extractNativeLibs attribute. */
    private fun readExtractNativeLibs(axml: ByteArray): Pair<Int, Int> {
        val b = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        val spSize = b.getInt(8 + 4)
        val strCount = b.getInt(8 + 8); val flags = b.getInt(8 + 16); val strBase = 8 + b.getInt(8 + 20)
        val utf8 = (flags and (1 shl 8)) != 0
        val names = (0 until strCount).map { i ->
            var q = strBase + b.getInt(8 + 28 + i * 4)
            if (utf8) {
                if ((b.get(q).toInt() and 0x80) != 0) q++; q++
                var len = b.get(q).toInt() and 0xFF; q++
                if ((len and 0x80) != 0) { len = (len and 0x7F) shl 8 or (b.get(q).toInt() and 0xFF); q++ }
                String(ByteArray(len) { b.get(q + it) }, Charsets.UTF_8)
            } else {
                val len = b.getShort(q).toInt() and 0xFFFF; q += 2
                String(CharArray(len) { b.getShort(q + it * 2).toInt().toChar() })
            }
        }
        val eni = names.indexOf("extractNativeLibs")
        var off = 8 + spSize
        while (off + 8 <= axml.size) {
            val ct = b.getShort(off).toInt() and 0xFFFF; val sz = b.getInt(off + 4)
            if (ct == 0x0102) { // START_ELEMENT
                val attrStart = off + 16 + (b.getShort(off + 24).toInt() and 0xFFFF)
                val attrSize = b.getShort(off + 26).toInt() and 0xFFFF
                val count = b.getShort(off + 28).toInt() and 0xFFFF
                for (i in 0 until count) {
                    val a = attrStart + i * attrSize
                    if (b.getInt(a + 4) == eni) return (b.get(a + 15).toInt() and 0xFF) to b.getInt(a + 16)
                }
            }
            if (sz == 0) break; off += sz
        }
        error("extractNativeLibs attribute not found")
    }

    @Test fun rePatchIsIdempotent() {
        val once = GadgetPatcher.addNeeded(res("test-arm64-b.so"), "libgadget.so")
        val twice = GadgetPatcher.addNeeded(once, "libgadget.so")
        assertTrue("re-patching leaves the ELF unchanged", once.contentEquals(twice))
        assertEquals("libgadget.so added exactly once", 1, neededNames(twice).count { it == "libgadget.so" })
    }

    @Test fun chainsMultipleNeeded() {
        // rootPatch adds frida-gadget plus every custom .so by chaining addNeeded; all must survive.
        var elf = res("test-arm64-b.so")
        val before = neededNames(elf)
        val added = listOf("libgadget.so", "libmod1.so", "libmod2.so")
        for (name in added) elf = GadgetPatcher.addNeeded(elf, name)
        assertEquals("all appended in order", before + added, neededNames(elf))
    }

    @Test fun libBytesReadsEntry() {
        File("build").mkdirs()
        val input = File("build/libbytes-input.apk").apply { buildApk(this) }
        assertTrue("extracted bytes match the source .so", GadgetPatcher.libBytes(input, "libmain.so").contentEquals(res("test-arm64-b.so")))
    }

    @Test fun gadgetConfigHasScriptPath() {
        val cfg = GadgetPatcher.gadgetConfig("/data/local/tmp/nfi/bundle.js")
        assertTrue(cfg.contains("\"path\":\"/data/local/tmp/nfi/bundle.js\""))
        assertTrue(cfg.contains("\"on_change\":\"reload\""))
    }
}
