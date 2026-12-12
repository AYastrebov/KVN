package com.github.kvn.androidApp

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class InstallIdentityTest {
    @Test
    fun `debug installs beside release`() {
        assertEquals("com.github.kvn.androidApp", manifest("release").getAttribute("package"))
        assertEquals("com.github.kvn.androidApp.debug", manifest("debug").getAttribute("package"))
    }

    @Test
    fun `providers have distinct authorities in each installation`() {
        val release = authorities(manifest("release"))
        val debug = authorities(manifest("debug"))
        assertContains(release, "com.github.kvn.androidApp.fileprovider")
        assertContains(debug, "com.github.kvn.androidApp.debug.fileprovider")
        assertEquals(emptySet(), release intersect debug)
    }

    @Test
    fun `the app and its tile identify the same build`() {
        assertLabels(manifest("release"), "KVN")
        assertLabels(manifest("debug"), "KVN Debug")
    }

    @Test
    fun `only release handles server links from other apps`() {
        // Removed protocols still open KVN so it can explain why import failed.
        val supported = setOf("vless", "ss", "hy2", "hysteria2", "naive+https", "phobos", "vpn")
        val removed = setOf("vmess", "trojan", "mierus", "mieru")
        val filter = viewFilters(manifest("release")).single()
        val activity = filter.parentNode as Element
        assertEquals("com.github.kvn.androidApp.AppActivity", activity.androidAttribute("name"))
        assertEquals("true", activity.androidAttribute("exported"))
        val categories = filter.elements("category").map { it.androidAttribute("name") }.toSet()
        assertEquals(setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"), categories)
        assertEquals(supported + removed, filter.elements("data").map { it.androidAttribute("scheme") }.toSet())
        assertEquals(emptyList(), viewFilters(manifest("debug")))
    }

    private fun authorities(root: Element): Set<String> =
        root
            .elements("application")
            .single()
            .elements("provider")
            .flatMap { it.androidAttribute("authorities").split(';') }
            .toSet()

    private fun viewFilters(root: Element): List<Element> =
        root.elements("intent-filter").filter { filter ->
            filter.elements("action").any { it.androidAttribute("name") == "android.intent.action.VIEW" }
        }

    private fun assertLabels(
        root: Element,
        expected: String,
    ) {
        val app = root.elements("application").single()
        val tile = root.elements("service").single { it.androidAttribute("name").endsWith(".VpnTileService") }
        assertEquals(expected, app.androidAttribute("label"))
        assertEquals(expected, tile.androidAttribute("label"))
    }

    private fun Element.androidAttribute(name: String): String =
        getAttributeNS("http://schemas.android.com/apk/res/android", name)

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun manifest(variant: String): Element =
        DocumentBuilderFactory
            .newNSInstance()
            .newDocumentBuilder()
            .parse(File(checkNotNull(System.getProperty("kvn.$variant.manifest"))))
            .documentElement
}
