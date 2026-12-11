package com.github.kvn.androidApp

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The languages Android offers in KVN's App languages setting are the ones
 * the app ships: a translation added to sharedUI without a line in
 * `locales_config.xml` could never be chosen there, and a line without a
 * translation would be offered and show English.
 */
class LocaleConfigTest {
    @Test
    fun `the locale config lists every shipped translation`() {
        val shipped =
            File("../sharedUI/src/commonMain/composeResources")
                .listFiles { file -> file.isDirectory && file.name.matches(VALUES) }!!
                .map { language(it.name) }
                .sorted()
        assertEquals(shipped, declared().sorted())
    }

    @Test
    fun `the manifest names the locale config`() {
        val application = parse("src/main/AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        assertEquals("@xml/locales_config", application.getAttribute("android:localeConfig"))
    }

    /** `values` is English, `values-de` German. */
    private fun language(dir: String): String = dir.removePrefix("values").removePrefix("-").ifEmpty { "en" }

    private fun declared(): List<String> {
        val locales = parse("src/main/res/xml/locales_config.xml").getElementsByTagName("locale")
        return (0 until locales.length).map { (locales.item(it) as Element).getAttribute("android:name") }
    }

    private fun parse(path: String): Element =
        DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(File(path))
            .documentElement

    private companion object {
        /** `values` and `values-<language>`; not `values-night` or a density. */
        val VALUES = Regex("values(-[a-z]{2,3})?")
    }
}
