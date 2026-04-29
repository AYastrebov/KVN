package com.github.kvn.viewmodel

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SavedConfigTest {
    @Test
    fun sameUuidHostPortMatchesEvenWhenLabelDiffers() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#second")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun differentUuidIsNotSameServer() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#tag")
        val b = saved("vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@example.com:443#tag")
        assertFalse(a.isSameServerAs(b))
    }

    @Test
    fun hostComparisonIsCaseInsensitive() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@Example.COM:443#tag")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#tag")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun differentPortIsNotSameServer() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#tag")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:8443#tag")
        assertFalse(a.isSameServerAs(b))
    }

    @Test
    fun queryParamsDoNotAffectMatch() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443?security=tls&sni=example.com#tag")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443?security=tls&fp=chrome#tag")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun unparseableUrlsFallBackToTrimmedEquality() {
        val a = saved("not-a-vless-url  ")
        val b = saved("  not-a-vless-url")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun unparseableDifferentUrlsAreNotSame() {
        val a = saved("foo")
        val b = saved("bar")
        assertFalse(a.isSameServerAs(b))
    }

    private fun saved(
        url: String,
        id: String = url,
    ) = SavedConfig(id = id, displayName = "label", shareLink = url)
}
