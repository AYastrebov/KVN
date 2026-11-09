package com.github.kvn.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals

/** How known values and patterns meet in one text: order, numbering and the limits. */
class RedactorTest {
    private fun fixture(link: String) = SavedFixture(name = "config", link = link, secrets = emptyList())

    private fun redactorFor(vararg links: String) = Redactor(saved(links.map(::fixture)))

    @Test
    fun `one value keeps one placeholder through the text`() {
        val redactor = redactorFor("hy2://hy2-Passw0rd@vpn.example.com:443")
        val log =
            """
            Failed to connect to 142.250.74.14:443: TCP connect to vpn.example.com:443 timed out after 10s
            Failed to connect to 151.101.1.69:443: TCP connect to vpn.example.com:443 timed out after 10s
            Failed to connect to 142.250.74.14:80: TCP connect to VPN.example.com:443 timed out after 10s
            """.trimIndent()

        assertEquals(
            """
            Failed to connect to <ip-1>:443: TCP connect to <server-1>:443 timed out after 10s
            Failed to connect to <ip-2>:443: TCP connect to <server-1>:443 timed out after 10s
            Failed to connect to <ip-1>:80: TCP connect to <server-1>:443 timed out after 10s
            """.trimIndent(),
            redactor.redact(log),
        )
    }

    @Test
    fun `numbers follow the first appearance in the text and not the order of the saved configs`() {
        val redactor =
            redactorFor("hy2://password-one@first.example.com:443", "hy2://password-two@second.example.com:443")

        assertEquals(
            "<server-1> then <server-2> then <server-1>",
            redactor.redact("second.example.com then first.example.com then second.example.com"),
        )
    }

    @Test
    fun `a value shorter than four characters is not replaced by value`() {
        val redactor =
            redactorFor(
                "openconnect://bob:pw1@vpn.example.org/?group=vpn",
                "mierus://abcd:pw2@mieru.example.org?port=5000&protocol=TCP",
            )

        // "bob", "pw1", "vpn", "/" and "pw2" stay; "abcd" is four characters and goes.
        assertEquals(
            "user bob password pw1 group vpn path / password pw2 user <user-1>",
            redactor.redact("user bob password pw1 group vpn path / password pw2 user abcd"),
        )
    }

    @Test
    fun `a saved link that no longer parses is still replaced as a whole`() {
        val redactor =
            redactorFor(
                "trojan://old-Passw0rd@gone.example.com:443#old",
                "vmess://eyJhZGQiOiJnb25lLmV4YW1wbGUuY29tIn0=",
            )

        assertEquals(
            "first <link-1> second <link-2> and its server <host-1>",
            redactor.redact(
                "first trojan://old-Passw0rd@gone.example.com:443#old " +
                    "second vmess://eyJhZGQiOiJnb25lLmV4YW1wbGUuY29tIn0= and its server gone.example.com",
            ),
        )
    }

    @Test
    fun `the address and the name and the path of a custom resolver go`() {
        val redactor = Redactor(saved(emptyList(), customDns = customResolver))

        assertEquals(
            "DNS lookup failed via https://<dns-1>:443<path-1> (a1b2c3 is <dns-2>): timed out",
            redactor.redact(
                "DNS lookup failed via https://45.90.28.77:443/a1b2c3 (a1b2c3 is A1B2C3.dns.example.net): timed out",
            ),
        )
    }

    @Test
    fun `the path every resolver shares stays`() {
        val shared = customResolver.copy(dohPath = "/dns-query")

        assertEquals(
            "via https://<dns-1>:443/dns-query",
            Redactor(saved(emptyList(), customDns = shared)).redact("via https://45.90.28.77:443/dns-query"),
        )
    }

    @Test
    fun `a hostname is replaced in any case and a credential only as it is written`() {
        val redactor = redactorFor("naive+https://info:naive-Pa55@Naive.Example.com:443")

        // A user named "info" must not cost every line its level.
        assertEquals(
            "[2026-11-09T11:45:03.123 INFO shoes::tun] user <user-1> at <server-1> and <server-1>",
            redactor.redact(
                "[2026-11-09T11:45:03.123 INFO shoes::tun] user info at naive.example.com and NAIVE.EXAMPLE.COM",
            ),
        )
    }

    @Test
    fun `a server name inside a longer name is the longer name`() {
        val redactor = redactorFor("hy2://hy2-Passw0rd@example.com:443")

        assertEquals(
            "<host-1> and <server-1> and <server-1>. and <host-2>",
            redactor.redact("api.example.com and example.com and example.com. and example.com.evil.net"),
        )
    }

    @Test
    fun `a longer value is replaced before a shorter one inside it`() {
        val redactor = redactorFor("sstp://alice:alice-Pa55word@vpn.example.org")

        // The user name first would leave "-Pa55word" of the password behind.
        assertEquals("password <secret-1> of <user-1>", redactor.redact("password alice-Pa55word of alice"))
    }

    @Test
    fun `a tunnel address and a home network keep the prefix length`() {
        val redactor = Redactor(saved(tenConfigs))

        assertEquals(
            "address <addr-1>/32 and <addr-1> and <addr-2>/128 home <net-1>/24 and <net-1>",
            redactor.redact(
                "address 10.66.66.2/32 and 10.66.66.2 and fd42:42:42::2/128 home 192.168.50.0/24 and 192.168.50.0",
            ),
        )
    }

    @Test
    fun `line breaks stay where they were`() {
        val redactor = redactorFor("hy2://hy2-Passw0rd@vpn.example.com:443")

        assertEquals("<server-1>\n\n<ip-1>\n", redactor.redact("vpn.example.com\n\n203.0.113.5\n"))
    }
}
