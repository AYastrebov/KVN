package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DaemonAssetNameTest {
    @Test
    fun linuxOnIntel() {
        assertEquals("shoesd-linux-x86_64.tar.gz", daemonAssetName("Linux", "amd64"))
    }

    @Test
    fun linuxOnArm() {
        // arm64, not aarch64: settled with the shoes repo (see
        // shoes-agent-prompt-linux-daemon-review.md §0) to match the
        // shoesd-macos-arm64.tar.gz name KVN already fetches.
        assertEquals("shoesd-linux-arm64.tar.gz", daemonAssetName("Linux", "aarch64"))
    }

    @Test
    fun macOnAppleSilicon() {
        assertEquals("shoesd-macos-arm64.tar.gz", daemonAssetName("Mac OS X", "aarch64"))
    }

    @Test
    fun windowsHasNoDaemon() {
        assertNull(daemonAssetName("Windows 11", "amd64"))
    }

    @Test
    fun anUnknownLinuxArchHasNoAsset() {
        // Better than guessing x86_64 and downloading a binary that cannot run.
        assertNull(daemonAssetName("Linux", "riscv64"))
    }
}
