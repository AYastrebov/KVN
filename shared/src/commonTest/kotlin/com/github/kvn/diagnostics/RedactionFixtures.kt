package com.github.kvn.diagnostics

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DNS_CHOICE_CUSTOM_NAME
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.PhobosObfuscation
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.encodeToJson
import com.github.kvn.engine.writeWireGuardConfig
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * One saved config of a kind, with every value of it a report must not show.
 * The values are literals, not read back from the parsed config: a redactor
 * that forgot a field must not be able to agree with its own test.
 */
internal class SavedFixture(
    val name: String,
    val link: String,
    val secrets: List<String>,
)

@OptIn(ExperimentalEncodingApi::class)
private fun base64(text: String): String = Base64.encode(text.encodeToByteArray())

private const val PIN_A = "3b7f2a9c5d1e8f4061a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f701"
private const val PIN_B = "9e8d7c6b5a493827160f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69"

private val vlessReality =
    SavedFixture(
        name = "VLESS REALITY",
        link =
            "vless://3f2a8c1e-7b4d-4e6f-9a1b-2c3d4e5f6a7b@vless.example.net:443" +
                "?security=reality&pbk=Zk9xV1h2bG5rUjN0eUxwQ2RzTWFIYjdLZTJXcTR1Rmc&sid=0123abcd" +
                "&sni=www.lookalike.example&flow=xtls-rprx-vision#Home",
        secrets =
            listOf(
                "3f2a8c1e-7b4d-4e6f-9a1b-2c3d4e5f6a7b",
                "vless.example.net",
                "Zk9xV1h2bG5rUjN0eUxwQ2RzTWFIYjdLZTJXcTR1Rmc",
                "0123abcd",
                "www.lookalike.example",
            ),
    )

private val vlessXhttp =
    SavedFixture(
        name = "VLESS XHTTP",
        link =
            "vless://8c1e3f2a-4d7b-6f4e-1b9a-4e5f2c3d6a7b@xhttp.example.net:443" +
                "?type=xhttp&security=tls&path=%2Fhidden-path&host=front.example.org" +
                "&encryption=mlkem768x25519plus.native.0rtt.c2VydmVyLWtleS1vZi10aGUtdmxlc3Mtc2VydmVy" +
                "&extra=%7B%22headers%22%3A%7B%22X-Key%22%3A%22header-secret%22%7D%7D" +
                "&fm=%7B%22tcp%22%3A%5B%7B%22type%22%3A%22sudoku%22%2C%22settings%22%3A%7B" +
                "%22password%22%3A%22mask-secret%22%7D%7D%5D%7D#Front",
        secrets =
            listOf(
                "8c1e3f2a-4d7b-6f4e-1b9a-4e5f2c3d6a7b",
                "xhttp.example.net",
                "/hidden-path",
                "front.example.org",
                "mlkem768x25519plus.native.0rtt.c2VydmVyLWtleS1vZi10aGUtdmxlc3Mtc2VydmVy",
                "header-secret",
                "mask-secret",
            ),
    )

private val hysteria2 =
    SavedFixture(
        name = "Hysteria2",
        link =
            "hy2://hy2-Passw0rd@hy.example.org:8443" +
                "?sni=cdn.example.org&obfs=salamander&obfs-password=obfs-S3cret#hy",
        secrets = listOf("hy2-Passw0rd", "hy.example.org", "cdn.example.org", "obfs-S3cret"),
    )

private val amneziaWg =
    SavedFixture(
        name = "AmneziaWG",
        link =
            writeWireGuardConfig(
                AmneziaWgConfig(
                    privateKey = "aWdQcml2YXRlS2V5QW1uZXppYVdnMDAwMDAwMDAwMDA=",
                    peerPublicKey = "YXdnUGVlclB1YmxpY0tleTAwMDAwMDAwMDAwMDAwMDA=",
                    presharedKey = "YXdnUHJlc2hhcmVkS2V5MDAwMDAwMDAwMDAwMDAwMDA=",
                    localAddresses = listOf("10.8.1.2/32", "fd42:42:42::2/128"),
                    jc = 4,
                    jmin = 40,
                    jmax = 70,
                    s1 = 15,
                    s2 = 16,
                    s3 = 17,
                    s4 = 18,
                    i1 = "<b 0xc70000000108ce1bf31eec7d9336>",
                    headerProtectionKey = "YXdnSGVhZGVyUHJvdGVjdGlvbktleTAwMDAwMDAwMDA=",
                    host = "awg.example.com",
                    port = 51820,
                ),
            ),
        secrets =
            listOf(
                "aWdQcml2YXRlS2V5QW1uZXppYVdnMDAwMDAwMDAwMDA=",
                "YXdnUGVlclB1YmxpY0tleTAwMDAwMDAwMDAwMDAwMDA=",
                "YXdnUHJlc2hhcmVkS2V5MDAwMDAwMDAwMDAwMDAwMDA=",
                "10.8.1.2",
                "fd42:42:42::2",
                "<b 0xc70000000108ce1bf31eec7d9336>",
                "YXdnSGVhZGVyUHJvdGVjdGlvbktleTAwMDAwMDAwMDA=",
                "awg.example.com",
            ),
    )

private val shadowsocks =
    SavedFixture(
        name = "Shadowsocks 2022",
        link =
            "ss://" + base64("2022-blake3-aes-256-gcm:c3NQc2tTaGFkb3dzb2NrczIwMjIwMDAwMDAwMDAwMDA=") +
                "@ss.example.io:8388#ss",
        secrets = listOf("c3NQc2tTaGFkb3dzb2NrczIwMjIwMDAwMDAwMDAwMDA=", "ss.example.io"),
    )

private val naiveProxy =
    SavedFixture(
        name = "NaiveProxy",
        link = "naive+https://naive-user:naive-Pa55@naive.example.com:443#naive",
        secrets = listOf("naive-user", "naive-Pa55", "naive.example.com"),
    )

private val wireGuard =
    SavedFixture(
        name = "WireGuard",
        link =
            writeWireGuardConfig(
                WireGuardConfig(
                    privateKey = "d2dQcml2YXRlS2V5V2lyZUd1YXJkMDAwMDAwMDAwMDA=",
                    peerPublicKey = "d2dQZWVyUHVibGljS2V5MDAwMDAwMDAwMDAwMDAwMDA=",
                    presharedKey = "d2dQcmVzaGFyZWRLZXkwMDAwMDAwMDAwMDAwMDAwMDA=",
                    localAddresses = listOf("10.66.66.2/32"),
                    host = "198.51.100.7",
                    port = 51820,
                ),
            ),
        secrets =
            listOf(
                "d2dQcml2YXRlS2V5V2lyZUd1YXJkMDAwMDAwMDAwMDA=",
                "d2dQZWVyUHVibGljS2V5MDAwMDAwMDAwMDAwMDAwMDA=",
                "d2dQcmVzaGFyZWRLZXkwMDAwMDAwMDAwMDAwMDAwMDA=",
                "10.66.66.2",
                "198.51.100.7",
            ),
    )

private val wireGuardPhobos =
    SavedFixture(
        name = "WireGuard behind Phobos",
        link =
            writeWireGuardConfig(
                WireGuardConfig(
                    privateKey = "cGhQcml2YXRlS2V5UGhvYm9zMDAwMDAwMDAwMDAwMDA=",
                    peerPublicKey = "cGhQZWVyUHVibGljS2V5MDAwMDAwMDAwMDAwMDAwMDA=",
                    localAddresses = listOf("10.25.0.14/32"),
                    phobos = PhobosObfuscation(key = "phobos-Key-123", masking = PhobosObfuscation.Masking.STUN),
                    host = "phobos.example.dev",
                    port = 100,
                ),
            ),
        secrets =
            listOf(
                "cGhQcml2YXRlS2V5UGhvYm9zMDAwMDAwMDAwMDAwMDA=",
                "cGhQZWVyUHVibGljS2V5MDAwMDAwMDAwMDAwMDAwMDA=",
                "10.25.0.14",
                "phobos-Key-123",
                "phobos.example.dev",
            ),
    )

private val sstp =
    SavedFixture(
        name = "SSTP",
        link =
            "sstp://CORP%5Calice:sstp-Pa55@sstp.example.org:443" +
                "?sni=tls.example.org&pin=$PIN_A&camouflage=kn-Camo-Secret&home=192.168.50.0/24,10.77.0.0/16#sstp",
        secrets =
            listOf(
                "CORP\\alice",
                "sstp-Pa55",
                "sstp.example.org",
                "tls.example.org",
                PIN_A,
                "kn-Camo-Secret",
                "192.168.50.0",
                "10.77.0.0",
            ),
    )

private val openConnect =
    SavedFixture(
        name = "OpenConnect",
        link =
            "openconnect://oc-alice:oc-Pa55@oc.example.org:4443/staff-gateway" +
                "?group=Engineers&sni=oc-tls.example.org&pin=$PIN_B&camouflage=oc-Camo-1&home=172.20.4.0/24#oc",
        secrets =
            listOf(
                "oc-alice",
                "oc-Pa55",
                "oc.example.org",
                "/staff-gateway",
                "Engineers",
                "oc-tls.example.org",
                PIN_B,
                "oc-Camo-1",
                "172.20.4.0",
            ),
    )

/** One saved config of each config type, and of VLESS over XHTTP. */
internal val tenConfigs: List<SavedFixture> =
    listOf(
        vlessReality,
        hysteria2,
        amneziaWg,
        shadowsocks,
        naiveProxy,
        wireGuard,
        wireGuardPhobos,
        sstp,
        openConnect,
        vlessXhttp,
    )

internal fun saved(
    fixtures: List<SavedFixture>,
    customDns: DnsChoice.Custom? = null,
): ConfigSnapshot =
    ConfigSnapshot(
        configs =
            fixtures.mapIndexed {
                index,
                it,
                ->
                SavedConfig(id = "id-$index", displayName = it.name, shareLink = it.link)
            },
        dnsProvider = if (customDns == null) "System" else DNS_CHOICE_CUSTOM_NAME,
        customDns = customDns?.encodeToJson(),
    )

/** A custom resolver whose address, TLS name and path are all its owner's. */
internal val customResolver =
    DnsChoice.Custom(
        type = CustomDnsType.DOH,
        ip = "45.90.28.77",
        tlsName = "a1b2c3.dns.example.net",
        dohPath = "/a1b2c3",
    )

/** An engine line as shoes writes it: local time, level, module path, message. */
internal fun engineLine(
    message: String,
    level: String = "INFO",
): String = "[2026-11-09T11:45:03.123 $level shoes::tun] $message"
