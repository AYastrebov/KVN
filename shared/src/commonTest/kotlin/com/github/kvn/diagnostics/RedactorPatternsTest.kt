package com.github.kvn.diagnostics

import com.github.kvn.viewmodel.ConfigSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the redactor catches without knowing it: the line shapes and token
 * kinds of the shoes log inventory, each with the exact text that must come
 * out, so a test states both what goes and what stays.
 */
class RedactorPatternsTest {
    private val redactor = Redactor(ConfigSnapshot())

    private fun assertRedacts(vararg lines: Pair<String, String>) {
        lines.forEach { (raw, expected) ->
            assertEquals(engineLine(expected), redactor.redact(engineLine(raw)), raw)
        }
    }

    private fun assertUntouched(vararg lines: String) = assertRedacts(*lines.map { it to it }.toTypedArray())

    @Test
    fun `destination lines lose the address and keep the port`() =
        assertRedacts(
            "Failed to connect to 142.250.74.14:443: TCP connect to 203.0.113.5:443 timed out after 10s" to
                "Failed to connect to <ip-1>:443: TCP connect to <ip-2>:443 timed out after 10s",
            "Failed to listen on socket for 142.250.74.14:443: Unaddressable" to
                "Failed to listen on socket for <ip-1>:443: Unaddressable",
            "Non-fatal error while trying to match mask for example.org:443: failed to lookup address information" to
                "Non-fatal error while trying to match mask for <host-1>:443: failed to lookup address information",
            "server refused to connect to 142.250.74.14:443" to "server refused to connect to <ip-1>:443",
        )

    @Test
    fun `DNS lines lose the names and the resolver and keep the presets`() =
        assertRedacts(
            "DNS lookup failed via https://dns.example.com/dns-query: vpn.example.com:443 in 5.002s: timed out" to
                "DNS lookup failed via https://<host-1>/dns-query: <host-2>:443 in 5.002s: timed out",
            "slow DNS lookup via https://1.1.1.1: vpn.example.com:443 -> " +
                "[203.0.113.5:443, [2001:db8::5]:443] in 812.4ms" to
                "slow DNS lookup via https://1.1.1.1: <host-1>:443 -> [<ip-1>:443, [<ip-2>]:443] in 812.4ms",
            "CompositeResolver: resolved vpn.example.com:443 via resolver #1 " +
                "(tls://9.9.9.9:853#dns.quad9.net) after 2 failures" to
                "CompositeResolver: resolved <host-1>:443 via resolver #1 " +
                "(tls://9.9.9.9:853#<host-2>) after 2 failures",
            "RefreshingResolver (https://8.8.8.8/dns-query): refresh-on-error (reset) for vpn.example.com:443" to
                "RefreshingResolver (https://8.8.8.8/dns-query): refresh-on-error (reset) for <host-1>:443",
            "DNS upstream connect to 45.90.28.77:443 failed in 3.0s: Connection refused (os error 111)" to
                "DNS upstream connect to <ip-1>:443 failed in 3.0s: Connection refused (os error 111)",
            "DNS upstream connect to [2a07:a8c0::12:3456]:443 timed out in 5s" to
                "DNS upstream connect to [<ip-1>]:443 timed out in 5s",
            "DNS resolution for vpn.example.com:443 timed out after 5s" to
                "DNS resolution for <host-1>:443 timed out after 5s",
            "could not resolve location: vpn.example.com:443" to "could not resolve location: <host-1>:443",
            "pool[https://dns.example.com/dns-query, tls://149.112.112.112:853]" to
                "pool[https://<host-1>/dns-query, tls://149.112.112.112:853]",
        )

    @Test
    fun `server lines lose the server and the addresses it assigned`() =
        assertRedacts(
            "AmneziaWG 2.0: initializing tunnel to vpn.example.com:51820" to
                "AmneziaWG 2.0: initializing tunnel to <host-1>:51820",
            "AmneziaWG tunnel started, endpoint=203.0.113.5:51820" to "AmneziaWG tunnel started, endpoint=<ip-1>:51820",
            "AmneziaWG endpoint rebound to 192.168.1.23:49152 -> 203.0.113.5:51820" to
                "AmneziaWG endpoint rebound to <ip-1>:49152 -> <ip-2>:51820",
            "SSTP: connected to vpn.example.com:443: address 10.8.0.2, MTU 1400, DNS [10.8.0.1, 192.168.1.1]" to
                "SSTP: connected to <host-1>:443: address <ip-1>, MTU 1400, DNS [<ip-2>, <ip-3>]",
            "OpenConnect: connected to vpn.example.com:443: 10.8.0.2/32, MTU 1400, DNS [10.8.0.1]" to
                "OpenConnect: connected to <host-1>:443: <ip-1>/32, MTU 1400, DNS [<ip-2>]",
            "SSTP: the session to vpn.example.com:443 ended; reconnecting" to
                "SSTP: the session to <host-1>:443 ended; reconnecting",
            "OpenConnect: vpn.example.com:443 refused the session cookie; authenticating again" to
                "OpenConnect: <host-1>:443 refused the session cookie; authenticating again",
            "outbound 203.0.113.5:443 is named \"proxy\" in one chain and unnamed in another" to
                "outbound <ip-1>:443 is named \"proxy\" in one chain and unnamed in another",
            "QUIC connect to 203.0.113.5:443 failed: timed out" to "QUIC connect to <ip-1>:443 failed: timed out",
            "QUIC handshake with [2001:db8::5]:443 failed: aborted by peer" to
                "QUIC handshake with [<ip-1>]:443 failed: aborted by peer",
            "SSTP: connecting to vpn.example.com:443: Connection refused (os error 61)" to
                "SSTP: connecting to <host-1>:443: Connection refused (os error 61)",
            "OpenConnect: the server sent split routes [\"10.20.0.0/16\", \"192.168.77.0/24\"]; they are not applied" to
                "OpenConnect: the server sent split routes [\"<ip-1>/16\", \"<ip-2>/24\"]; they are not applied",
        )

    @Test
    fun `a dependency line loses both ends of the datagram`() =
        assertRedacts(
            "sendmsg error: Os { code: 65, kind: HostUnreachable, message: \"No route to host\" }, " +
                "Transmit: { destination: 203.0.113.5:443, src_ip: Some(192.168.1.23), ecn: None, len: 1200 }" to
                "sendmsg error: Os { code: 65, kind: HostUnreachable, message: \"No route to host\" }, " +
                "Transmit: { destination: <ip-1>:443, src_ip: Some(<ip-2>), ecn: None, len: 1200 }",
        )

    @Test
    fun `an IPv6 address goes in every form shoes prints`() =
        assertRedacts(
            // NetLocation prints address:port without brackets. A last group
            // of digits behind a whole address is the port, and stays.
            "Failed to connect to 2a00:1450:4001:82b::200e:443: Connection refused (os error 111)" to
                "Failed to connect to <ip-1>:443: Connection refused (os error 111)",
            "the same destination on 2a00:1450:4001:82b::200e:443 and on 2a00:1450:4001:82b::200e:80" to
                "the same destination on <ip-1>:443 and on <ip-1>:80",
            "Failed to connect to 2a00:1450:4001:82b:0:0:0:200e:443: timed out" to
                "Failed to connect to <ip-1>:443: timed out",
            "bare 2001:db8::5 and cidr 2001:db8::/32 and Some(fe80::1c2b:3aff:fe4d:5e6f)" to
                "bare <ip-1> and cidr <ip-2>/32 and Some(<ip-3>)",
            // In its own brackets and in a CIDR the address is whole, digits at its end or not.
            "socket [2001:db8::1:5]:443 and cidr 2001:db8::1:5/64" to "socket [<ip-1>]:443 and cidr <ip-1>/64",
            // The bracket that closes a list is not the address's own.
            "destinations [203.0.113.5:443, 2a00:1450:4001:82b:0:0:0:200e:443]" to
                "destinations [<ip-1>:443, <ip-2>:443]",
            "destinations [203.0.113.5:443, 2a00:1450:4001:82b::200e:443]" to
                "destinations [<ip-1>:443, <ip-2>:443]",
            // A port read off the end of a run never makes the rest a kept address:
            // the run may as well be another address that begins like the tunnel's own.
            "bare fd00::2:1234 and ::1:853 beside the tunnel's own fd00::2 and [::1]:853" to
                "bare <ip-1>:1234 and <ip-2>:853 beside the tunnel's own fd00::2 and [::1]:853",
            "mapped ::ffff:203.0.113.5 and zoned fe80::1%en0" to "mapped <ip-1> and zoned <ip-2>%en0",
            "route [\"add\", \"-inet6\", \"2001:db8::/32\", \"-interface\", \"utun7\"] failed (1): File exists" to
                "route [\"add\", \"-inet6\", \"<ip-1>/32\", \"-interface\", \"utun7\"] failed (1): File exists",
        )

    @Test
    fun `an IPv4 address goes bare and in a CIDR and inside an Option`() =
        assertRedacts(
            "bare 10.8.0.2 cidr 10.8.0.2/32 option Some(192.168.1.23) end 203.0.113.5." to
                "bare <ip-1> cidr <ip-1>/32 option Some(<ip-2>) end <ip-3>.",
        )

    @Test
    fun `a hostname goes quoted and fully qualified and inside a URL`() =
        assertRedacts(
            "quoted 'doh.example.com' and Name(\"vpn.example.com.\")" to "quoted '<host-1>' and Name(\"<host-2>.\")",
            "via https://dns.example.com and tls://1.1.1.1:853#one.one.one.one" to
                "via https://<host-1> and tls://1.1.1.1:853#<host-2>",
            "UPPER.Example.COM is upper.example.com" to "<host-1> is <host-1>",
            "punycode xn--80aswg.xn--p1ai:443 and a long name a.b.c.d.example.co.uk" to
                "punycode <host-1>:443 and a long name <host-2>",
        )

    @Test
    fun `keys and identifiers go where no config names them`() =
        assertRedacts(
            "uuid 3f2a8c1e-7b4d-4e6f-9a1b-2c3d4e5f6a7b" to "uuid <uuid-1>",
            "Reality client short_id is not valid: '0123abcd'" to "Reality client short_id is not valid: '<secret-1>'",
            "key Zk9xV1h2bG5rUjN0eUxwQ2RzTWFIYjdLZTJXcTR1Rmc= and d2dQcml2YXRl+S2V5V2ly/ZUd1YXJkMDAw" to
                "key <secret-1> and <secret-2>",
            "pin 3b7f2a9c5d1e8f4061a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f701" to "pin <secret-1>",
            "fingerprint 3B:7F:2A:9C:5D:1E:8F:40:61:A2:B3:C4:D5:E6:F7:08" to "fingerprint <secret-1>",
            // A key need not hold digits and both cases: 32 bytes of one value, and one without a digit.
            "key AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE= and kXvBnQwErTyUiOpAsDfGhJ" to
                "key <secret-1> and <secret-2>",
        )

    @Test
    fun `a long run is a key unless it is the path of a source location`() =
        assertRedacts(
            "panic at src/amneziawg/connector.rs:224:9: no handshake" to
                "panic at src/amneziawg/connector.rs:224:9: no handshake",
            // What cannot be told from a key goes: an error's long name, a long directory path.
            "PeerIncompatible(NoCipherSuitesInCommon)" to "PeerIncompatible(<secret-1>)",
            "Log file set to: /private/var/mobile/Containers/Shared/AppGroup/shoes.log" to
                "Log file set to: <secret-1>.log",
        )

    @Test
    fun `the home directory in a path is replaced`() =
        assertRedacts(
            "Log file set to: /Users/alice/Library/Logs/shoes.log" to
                "Log file set to: <home>/Library/Logs/shoes.log",
            "Log file set to: /home/alice/.local/state/kvn/shoes.log" to
                "Log file set to: <home>/.local/state/kvn/shoes.log",
            "Log file set to: C:\\Users\\Alice Liddell\\AppData\\Local\\KVN\\shoes.log" to
                "Log file set to: <home>\\AppData\\Local\\KVN\\shoes.log",
            "panic at /Users/runner/.cargo/registry/src/quinn-proto-0.11.9/src/connection/mod.rs:1234:9: overflow" to
                "panic at <home>/.cargo/registry/src/quinn-proto-0.11.9/src/connection/mod.rs:1234:9: overflow",
        )

    @Test
    fun `what a reader needs stays as it was`() =
        assertUntouched(
            // Ports, durations, error words and OS error numbers.
            "TCP connect timed out after 10s; retry in 1.5s; took 812.4ms: Connection refused (os error 111)",
            "TUN config: fd=87, mtu=9000, tcp=true, udp=true, icmp=true",
            "Created TUN device utun7",
            "Parsing config for TUN server",
            // Source file names with their line and column.
            "panic at src/tun/stack_common.rs:789:5: called `Option::unwrap()` on a `None` value",
            "smoltcp stack thread PANICKED: index out of bounds at src/tun/mod.rs:630",
            "shoesd listening on /var/run/kvn/shoesd.sock for 501 (group staff)",
            // Loopback, the tunnel's own addresses, and the built-in DNS presets.
            "listening on 127.0.0.1:53 and [::1]:853 and localhost:5353",
            "Connection limit reached (1024), resetting SYN from 10.0.0.2:53124",
            "wintun adapter 'KVN' up: 10.0.0.2/255.255.255.0, mtu=9000, ring=4 MiB",
            "tunnel addresses 10.0.0.1 10.0.0.2 fd00::2 and unspecified 0.0.0.0 ::",
            "resolvers 1.1.1.1 1.0.0.1 8.8.8.8 8.8.4.4 9.9.9.9 149.112.112.112",
            // Rust paths and times hold colons and are not addresses.
            "std::io::Error at 11:45:03 in core::f64::consts and fd::AsRawFd",
        )

    /**
     * From the log of one session on the Android emulator, shoes 0.9.5, on
     * 9 November 2026: VLESS to a server that does not answer. Every shape
     * the session wrote that the inventory does not list.
     */
    @Test
    fun `the lines of a real log that the inventory missed stay readable`() {
        assertUntouched(
            "TCP stack: buffer=32768 B/direction, max_connections=256 (worst case 32 MiB)",
            "Starting TUN server from device FD 113",
            "Starting TUN server (direct mode): mtu=9000, tcp=true, udp=true, icmp=true",
            "Using provided raw FD: 113",
            "smoltcp stack thread initializing...",
            "smoltcp stack thread started, entering main loop",
            "network change: notified 0 tunnel(s)",
            "TUN service started successfully as session 2",
            "TUN service stopped after 4ms",
        )
        assertRedacts(
            // Android asks the advertised resolvers for DNS over TLS. They are presets and stay.
            "Failed to connect to 1.1.1.1:853: TCP connect to 203.0.113.5:443 timed out after 10s" to
                "Failed to connect to 1.1.1.1:853: TCP connect to <ip-1>:443 timed out after 10s",
            // The app's own package reads as a hostname. It is the same on every install, so nothing is lost.
            "Log file set to: /data/user/0/com.github.kvn.androidApp/files/logs/shoes.log" to
                "Log file set to: /data/user/0/<host-1>/files/logs/shoes.log",
        )
    }

    @Test
    fun `the time and the level and the module path of an engine line survive`() {
        val prefix = "[2026-11-09T11:45:09.871 WARN shoes::dns::hickory_resolver]"

        assertEquals(
            "$prefix DNS lookup failed via https://<host-1>",
            redactor.redact("$prefix DNS lookup failed via https://dns.example.com"),
        )
    }

    @Test
    fun `a line KVN writes on desktop keeps its time`() {
        val line = "2026-11-09T10:45:09.871234Z [kvn] engine failed to start: could not resolve vpn.example.com"

        assertEquals(
            "2026-11-09T10:45:09.871234Z [kvn] engine failed to start: could not resolve <host-1>",
            redactor.redact(line),
        )
    }
}
