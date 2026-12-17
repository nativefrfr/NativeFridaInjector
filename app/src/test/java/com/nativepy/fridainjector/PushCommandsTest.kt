package com.nativepy.fridainjector

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PushCommandsTest {
    /** Decodes each command's chunk separately, the way the headset's shell runs them one by one. */
    private fun replay(cmds: List<String>): ByteArray =
        cmds.map { Base64.getDecoder().decode(it.substringAfter("echo '").substringBefore("'")) }
            .fold(ByteArray(0)) { acc, b -> acc + b }

    @Test fun roundTripsAcrossManyChunks() {
        val data = ByteArray(300_001) { (it * 31 + 7).toByte() }
        val cmds = pushCommands(data, "/data/local/tmp/nfi/bundle.js.part")
        assertTrue(cmds.size > 1)
        assertTrue(cmds.all { it.length < 131_072 })
        assertArrayEquals(data, replay(cmds))
    }

    @Test fun emptyFileNeedsNoCommands() = assertTrue(pushCommands(ByteArray(0), "/x").isEmpty())
}
