package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UUID = "11111111-2222-3333-4444-555555555555"
private const val PBK = "xL7GkFQZ1cVBmU0nKgYb3sVXWZfE2dPq9hRtJ4mNaCo"
private const val ENCRYPTION = "mlkem768x25519plus.native.0rtt.CQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

class VlessXhttpTest {
    private fun link(query: String) = parseVlessUrl("vless://$UUID@proxy.example:443?$query#x")

    private fun json(text: String) = text.map { "%" + it.code.toString(16).padStart(2, '0') }.joinToString("")

    /** The `protocol:` block of the client chain and what follows it, up to the next rule. */
    private fun chain(config: ServerConfig): String =
        ShoesConfigGenerator
            .generate(config, tunFd = 1)
            .substringAfter("        protocol:\n")
            .substringBefore("    - masks:")
            .trimIndent()

    private val tuning =
        """
        limits:
          h2_stream_window_bytes: 1048576
          h2_connection_window_bytes: 8388608
        pool:
          max_h1_connections: 256
        """.trimIndent()

    private fun tuning(indent: String) = tuning.prependIndent(indent)

    // --- The link ---

    @Test
    fun `a link over XHTTP gives the path and the host and the mode`() {
        val xhttp = link("type=xhttp&security=tls&path=%2Fapi%2Fv1%3Fa%3Db&host=cdn.example&mode=stream-up").xhttp
        assertEquals(XhttpTransport("/api/v1?a=b", "cdn.example", XhttpTransport.Mode.STREAM_UP), xhttp)
    }

    @Test
    fun `everything of XHTTP may be left out`() {
        assertEquals(XhttpTransport(), link("type=splithttp&path=&host=&mode=&extra=").xhttp)
        assertNull(link("type=tcp&path=%2Fignored").xhttp)
        assertNull(link("type=raw").xhttp)
    }

    @Test
    fun `an unknown mode is refused`() {
        assertFailsWith<IllegalArgumentException> { link("type=xhttp&mode=packet-down") }
    }

    @Test
    fun `extra gives the options shoes has`() {
        val extra =
            """{"headers":{"X-Key":"a b"},"xPaddingBytes":"100-1000","noGRPCHeader":true,""" +
                """"scMaxEachPostBytes":500000,"scMinPostsIntervalMs":"10-50"}"""
        assertEquals(
            XhttpOptions(
                headers = mapOf("X-Key" to "a b"),
                paddingBytes = "100-1000",
                maxEachPostBytes = "500000",
                minPostsIntervalMs = "10-50",
                noGrpcHeader = true,
            ),
            link("type=xhttp&extra=${json(extra)}").xhttp?.options,
        )
    }

    @Test
    fun `extra with the defaults a panel writes out and tuning of Xray's own is accepted`() {
        val extra =
            """{"headers":{},"xPaddingBytes":0,"xPaddingObfsMode":false,"xPaddingKey":"x_padding",""" +
                """"uplinkHTTPMethod":"POST","sessionIDPlacement":"path",""" +
                """"seqPlacement":"","uplinkDataPlacement":"body",""" +
                """"xmux":{"maxConcurrency":"16-32"},"scMaxBufferedPosts":30,"downloadSettings":null}"""
        assertEquals(XhttpOptions(), link("type=xhttp&extra=${json(extra)}").xhttp?.options)
    }

    @Test
    fun `extra that changes the wire format in a way shoes lacks is refused by name`() {
        listOf(
            """"downloadSettings":{"address":"other.example"}""" to "downloadSettings",
            """"sessionPlacement":"cookie"""" to "sessionPlacement",
        ).forEach { (option, name) ->
            val e = assertFailsWith<IllegalArgumentException>(name) { link("type=xhttp&extra=${json("{$option}")}") }
            assertTrue(name in e.message.orEmpty(), e.message)
        }
    }

    @Test
    fun `extra gives the request layout`() {
        val extra =
            """{"xPaddingObfsMode":true,"xPaddingKey":"_dc","xPaddingHeader":"Referer",""" +
                """"xPaddingPlacement":"queryInHeader","xPaddingMethod":"tokenish","uplinkHTTPMethod":"get",""" +
                """"sessionIDPlacement":"query","sessionIDKey":"sid","sessionIDTable":"Base62",""" +
                """"sessionIDLength":"20-24","seqPlacement":"query","seqKey":"page",""" +
                """"uplinkDataPlacement":"cookie","uplinkDataKey":"d","uplinkChunkSize":"1000-2000"}"""
        assertEquals(
            XhttpLayout(
                paddingObfsMode = true,
                paddingKey = "_dc",
                paddingHeader = "Referer",
                paddingMethod = "tokenish",
                uplinkHttpMethod = "GET",
                sessionIdPlacement = "query",
                sessionIdKey = "sid",
                sessionIdTable = "Base62",
                sessionIdLength = "20-24",
                seqPlacement = "query",
                seqKey = "page",
                uplinkDataPlacement = "cookie",
                uplinkDataKey = "d",
                uplinkChunkSize = "1000-2000",
            ),
            link("type=xhttp&extra=${json(extra)}").xhttp?.options?.layout,
        )
    }

    @Test
    fun `a key of an option left at its default is passed over`() {
        val extra =
            """{"xPaddingKey":"_dc","xPaddingMethod":"tokenish","sessionIDKey":"sid","seqKey":"page",""" +
                """"uplinkDataKey":"d","uplinkChunkSize":"1000-2000","sessionIDLength":"20-24"}"""
        assertEquals(XhttpLayout(), link("type=xhttp&extra=${json(extra)}").xhttp?.options?.layout)
    }

    @Test
    fun `a layout value Xray does not know is refused by name`() {
        listOf(
            """"xPaddingObfsMode":true,"xPaddingPlacement":"body"""" to "xPaddingPlacement",
            """"xPaddingObfsMode":true,"xPaddingMethod":"random"""" to "xPaddingMethod",
            """"uplinkHTTPMethod":"CONNECT"""" to "uplinkHTTPMethod",
            """"uplinkHTTPMethod":"PO ST"""" to "uplinkHTTPMethod",
            """"sessionIDPlacement":"body"""" to "sessionIDPlacement",
            """"seqPlacement":"Header"""" to "seqPlacement",
            """"uplinkDataPlacement":"query"""" to "uplinkDataPlacement",
            """"sessionIDTable":7""" to "sessionIDTable",
        ).forEach { (option, name) ->
            val e = assertFailsWith<IllegalArgumentException>(name) { link("type=xhttp&extra=${json("{$option}")}") }
            assertTrue(name in e.message.orEmpty(), e.message)
        }
    }

    @Test
    fun `malformed extra is refused without quoting it`() {
        listOf(
            """{"headers":"s3cret"}""",
            "s3cret",
            "[\"s3cret\"]",
            """{"xPaddingBytes":"s3cret"}""",
            """{"sessionIDPlacement":"s3cret"}""",
            """{"uplinkHTTPMethod":"s3cret!"}""",
        ).forEach {
            val e = assertFailsWith<IllegalArgumentException>(it) { link("type=xhttp&extra=${json(it)}") }
            assertFalse("s3cret" in e.message.orEmpty(), e.message)
        }
    }

    @Test
    fun `VLESS encryption is read and none of its absences is`() {
        assertEquals(ENCRYPTION, link("encryption=$ENCRYPTION").encryption)
        listOf("", "encryption=", "encryption=none", "encryption=auto").forEach { assertNull(link(it).encryption, it) }
        assertFailsWith<IllegalArgumentException> { link("encryption=rot13.native.0rtt.key") }
        assertFailsWith<IllegalArgumentException> { link("encryption=mlkem768x25519plus.native.600s.key") }
    }

    @Test
    fun `an ML-DSA-65 key of the wrong size is refused`() {
        val key = "Ab_-".repeat(650) + "Ab0"
        val reality = "security=reality&pbk=$PBK&sid=01"
        assertEquals(key, (link("$reality&pqv=$key").security as ServerConfig.Security.Reality).mldsa65Verify)
        assertNull((link("$reality&pqv=").security as ServerConfig.Security.Reality).mldsa65Verify)
        assertFailsWith<IllegalArgumentException> { link("$reality&pqv=${key}A") }
    }

    @Test
    fun `Vision over XHTTP is refused unless VLESS encrypts`() {
        val query = "type=xhttp&security=tls&flow=xtls-rprx-vision"
        assertFailsWith<IllegalArgumentException> { link(query) }
        assertTrue(link("$query&encryption=$ENCRYPTION").vision)
    }

    @Test
    fun `only TLS with h3 alone is HTTP 3`() {
        assertTrue(link("type=xhttp&security=tls&alpn=h3").let { it.usesHttp3 && it.isUdpTransport })
        listOf(
            "type=xhttp&security=tls&alpn=h3%2Ch2",
            "type=xhttp&security=tls",
            "type=xhttp&alpn=h3",
            "type=xhttp&security=reality&pbk=$PBK&sid=01&alpn=h3",
            "type=tcp&security=tls&alpn=h3",
        ).forEach { assertFalse(link(it).isUdpTransport, it) }
    }

    // --- Masks ---

    @Test
    fun `Sudoku masks are read under both spellings and a fragment mask is passed over`() {
        val fm =
            """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello"}},""" +
                """{"type":"sudoku","settings":{"password":"p","ascii":"ascii",""" +
                """"customTables":["xpxvvpvv"],"paddingMax":10}},""" +
                """{"type":"sudoku","settings":{"custom_table":"xpxvvpvv","padding_min":5}}],"udp":[{"type":"salamander"}]}"""
        assertEquals(
            listOf(
                SudokuMask(password = "p", ascii = "ascii", customTables = listOf("xpxvvpvv"), paddingMax = 10),
                SudokuMask(customTable = "xpxvvpvv", paddingMin = 5),
            ),
            link("fm=${json(fm)}").sudokuMasks,
        )
        assertEquals(emptyList(), link("fm=").sudokuMasks)
        assertEquals(emptyList(), link("fm=%7B%7D").sudokuMasks)
    }

    @Test
    fun `a mask shoes does not have is refused by name`() {
        val custom = """{"tcp":[{"type":"header-custom","settings":{}}]}"""
        val e = assertFailsWith<IllegalArgumentException> { link("fm=${json(custom)}") }
        assertTrue("header-custom" in e.message.orEmpty())
        assertFailsWith<IllegalArgumentException> { link("fm=notjson") }
    }

    @Test
    fun `over HTTP 3 the UDP masks are the ones that count`() {
        val h3 = "type=xhttp&security=tls&alpn=h3"
        assertEquals(emptyList(), link("$h3&fm=${json("""{"tcp":[{"type":"sudoku"}]}""")}").sudokuMasks)
        assertFailsWith<IllegalArgumentException> { link("$h3&fm=${json("""{"udp":[{"type":"salamander"}]}""")}") }
    }

    // --- The engine's YAML ---

    @Test
    fun `XHTTP sits between TLS and VLESS`() {
        val extra = """{"headers":{"X-Key":"v"},"xPaddingBytes":"1-2","noGRPCHeader":true}"""
        assertEquals(
            """
            |type: tls
            |sni_hostname: "sni.example"
            |verify: true
            |protocol:
            |  type: xhttp
            |  path: "/p"
            |  host: "cdn.example"
            |  mode: packet-up
            |  x_padding_bytes: "1-2"
            |  no_grpc_header: true
            |  headers:
            |    "X-Key": "v"
            |${tuning("  ")}
            |  protocol:
            |    type: vless
            |    user_id: "$UUID"
            |    udp_enabled: true
            """.trimMargin(),
            chain(
                link(
                    "type=xhttp&security=tls&sni=sni.example&path=%2Fp&host=cdn.example&mode=packet-up" +
                        "&extra=${json(extra)}",
                ),
            ),
        )
    }

    @Test
    fun `the request layout goes to XHTTP under the names of shoes`() {
        val extra =
            """{"xPaddingObfsMode":true,"xPaddingKey":"_dc","xPaddingHeader":"Referer",""" +
                """"xPaddingMethod":"tokenish","uplinkHTTPMethod":"GET","sessionIDPlacement":"query",""" +
                """"sessionIDKey":"sid","seqPlacement":"query","seqKey":"page"}"""
        assertEquals(
            """
            |type: tls
            |verify: true
            |protocol:
            |  type: xhttp
            |  path: "/p"
            |  mode: packet-up
            |  x_padding_obfs_mode: true
            |  x_padding_key: "_dc"
            |  x_padding_header: "Referer"
            |  x_padding_method: "tokenish"
            |  uplink_http_method: "GET"
            |  session_id_placement: "query"
            |  session_id_key: "sid"
            |  seq_placement: "query"
            |  seq_key: "page"
            |${tuning("  ")}
            |  protocol:
            |    type: vless
            |    user_id: "$UUID"
            |    udp_enabled: true
            """.trimMargin(),
            chain(link("type=xhttp&security=tls&path=%2Fp&mode=packet-up&extra=${json(extra)}")),
        )
    }

    @Test
    fun `an ALPN of HTTP 1 alone is passed on and any other is left to XHTTP`() {
        assertTrue("alpn_protocols: [\"http/1.1\"]" in chain(link("type=xhttp&security=tls&alpn=http%2F1.1")))
        assertFalse("alpn" in chain(link("type=xhttp&security=tls&alpn=h2%2Chttp%2F1.1")))
        assertFalse("alpn" in chain(link("type=tcp&security=tls&alpn=http%2F1.1")))
    }

    @Test
    fun `HTTP 3 is QUIC with its TLS beside the protocol`() {
        assertEquals(
            """
            |  type: xhttp
            |${tuning("  ")}
            |  protocol:
            |    type: vless
            |    user_id: "$UUID"
            |    udp_enabled: true
            |transport: quic
            |quic_settings:
            |  sni_hostname: "proxy.example"
            |  verify: true
            """.trimMargin(),
            chain(link("type=xhttp&security=tls&alpn=h3")),
        )
    }

    @Test
    fun `VLESS encryption takes Vision from the layer around it`() {
        val yaml = chain(link("security=tls&sni=s.example&flow=xtls-rprx-vision&encryption=$ENCRYPTION"))
        assertEquals(
            """
            |type: tls
            |sni_hostname: "s.example"
            |verify: true
            |protocol:
            |  type: vless
            |  user_id: "$UUID"
            |  encryption: "$ENCRYPTION"
            |  vision: true
            |  udp_enabled: true
            """.trimMargin(),
            yaml,
        )
        assertFalse("vision" in chain(link("security=tls&encryption=$ENCRYPTION")))
    }

    @Test
    fun `an ML-DSA-65 key goes to REALITY`() {
        val key = "A".repeat(2603)
        assertTrue("mldsa65_verify: \"$key\"" in chain(link("security=reality&pbk=$PBK&sid=01&pqv=$key")))
    }

    @Test
    fun `the last mask of the link is the outermost`() {
        val fm =
            """{"tcp":[{"type":"sudoku","settings":{"password":"inner"}},""" +
                """{"type":"sudoku","settings":{"password":"outer","customTables":["a","b"],"paddingMin":1,"paddingMax":2}}]}"""
        assertEquals(
            """
            |type: sudoku_mask
            |password: "outer"
            |custom_tables: ["a", "b"]
            |padding_min: 1
            |padding_max: 2
            |protocol:
            |  type: sudoku_mask
            |  password: "inner"
            |  protocol:
            |    type: tls
            |    verify: true
            |    protocol:
            |      type: vless
            |      user_id: "$UUID"
            |      udp_enabled: true
            """.trimMargin(),
            chain(link("security=tls&fm=${json(fm)}")),
        )
    }

    @Test
    fun `text in a header cannot write config of its own`() {
        val extra = """{"headers":{"X\"\n- address: \"0.0.0.0:1":"v\"\n- address: \"0.0.0.0:1080\""}}"""
        val yaml = ShoesConfigGenerator.generate(link("type=xhttp&extra=${json(extra)}"), tunFd = 1)
        assertEquals(1, yaml.lines().count { it.startsWith("- ") }, yaml)
    }

    // --- Resolving the host ---

    @Test
    fun `without TLS the hostname stays as the HTTP host`() {
        fun resolvedHost(query: String) =
            (link(query).withResolvedHost("203.0.113.9") as VlessConfig).let { it.host to it.xhttp?.host }
        assertEquals("203.0.113.9" to "proxy.example", resolvedHost("type=xhttp"))
        assertEquals("203.0.113.9" to "cdn.example", resolvedHost("type=xhttp&host=cdn.example"))
        // With TLS the engine uses the SNI, which keeps the hostname.
        assertEquals("203.0.113.9" to null, resolvedHost("type=xhttp&security=tls"))
        assertEquals("203.0.113.9" to null, resolvedHost("security=none"))
    }
}
