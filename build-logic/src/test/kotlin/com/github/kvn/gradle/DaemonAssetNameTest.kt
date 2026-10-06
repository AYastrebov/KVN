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

    /**
     * Not because the app has no Windows engine — it has — but because shoes
     * publishes no Windows `shoesd` yet, and naming a missing asset would put
     * a 404 in front of every `:desktopApp:run` on Windows. See the KDoc on
     * [daemonAssetName]; flip this test when the asset exists.
     */
    @Test
    fun windowsHasNoAssetYet() {
        assertNull(daemonAssetName("Windows 11", "amd64"))
    }

    @Test
    fun anUnknownLinuxArchHasNoAsset() {
        // Better than guessing x86_64 and downloading a binary that cannot run.
        assertNull(daemonAssetName("Linux", "riscv64"))
    }
}
