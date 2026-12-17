package com.nativepy.fridainjector

import org.junit.Assert.assertEquals
import org.junit.Test

class FridaInjectUrlTest {
    @Test fun questArm64() = assertEquals(
        "https://github.com/frida/frida/releases/download/17.17.0/frida-inject-17.17.0-android-arm64.xz",
        fridaInjectUrl("17.17.0", "arm64-v8a"),
    )

    @Test(expected = IllegalStateException::class) fun unknownAbi() { fridaInjectUrl("17.17.0", "mips") }
}
