package com.github.kvn.engine

/**
 * The user's home network on an SSTP or OpenConnect server: one IPv4 subnet
 * the generated config carves out of its private-range block list
 * ([carveOut]), so the router and the devices behind it are reached through
 * the tunnel. Every other private address stays blocked.
 *
 * The value is the one rule the form, the link parser and the generator
 * share: an IPv4 CIDR entirely inside `10.0.0.0/8`, `172.16.0.0/12` or
 * `192.168.0.0/16`, no wider than `/16`, and not overlapping `10.0.0.0/24`,
 * the tunnel's own addresses on every platform. Host bits are cleared; a bare
 * address is a `/32`. See
 * `docs/superpowers/specs/2026-11-03-home-network-access-design.md`.
 */
class HomeNetwork private constructor(
    private val cidr: Cidr,
) {
    /** The first address, as an unsigned 32-bit value. */
    val network: Long get() = cidr.network

    /** How many addresses the subnet holds. */
    val size: Long get() = cidr.size

    val prefix: Int get() = cidr.prefix

    /**
     * [cidrs] with each IPv4 entry that contains this network replaced, in
     * place, by the fewest CIDRs that cover the entry without it, in address
     * order. Every other entry, IPv6 included, is kept as it is and where it
     * is. An entry equal to this network disappears.
     */
    fun carveOut(cidrs: List<String>): List<String> =
        cidrs.flatMap { entry ->
            val parent = if (':' in entry) null else Cidr.parseOrNull(entry)
            if (parent != null && parent.containsAll(cidr)) {
                parent.without(cidr).map(Cidr::toString)
            } else {
                listOf(entry)
            }
        }

    override fun equals(other: Any?): Boolean = other is HomeNetwork && other.cidr == cidr

    override fun hashCode(): Int = cidr.hashCode()

    override fun toString(): String = cidr.toString()

    companion object {
        /** What the form offers when the switch is turned on. */
        const val DEFAULT: String = "192.168.1.0/24"

        private const val WIDEST_PREFIX = 16

        private const val NOT_A_SUBNET = "Home network must be an IPv4 subnet such as 192.168.1.0/24"
        private const val NOT_PRIVATE = "Home network must lie inside 10.0.0.0/8, 172.16.0.0/12 or 192.168.0.0/16"
        private const val TOO_WIDE = "Home network must be no wider than /16"
        private const val TUNNEL_OVERLAP = "Home network must not overlap 10.0.0.0/24, the tunnel's own addresses"

        private val PRIVATE_RANGES = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16").map(Cidr::parse)
        private val TUNNEL_SUBNET = Cidr.parse("10.0.0.0/24")

        /** The value for [text], or a throw with the message the form and the link parser show. */
        fun parse(text: String): HomeNetwork {
            val cidr = Cidr.parseOrNull(text.trim()) ?: throw IllegalArgumentException(NOT_A_SUBNET)
            require(PRIVATE_RANGES.any { it.containsAll(cidr) }) { NOT_PRIVATE }
            require(cidr.prefix >= WIDEST_PREFIX) { TOO_WIDE }
            require(!cidr.overlaps(TUNNEL_SUBNET)) { TUNNEL_OVERLAP }
            return HomeNetwork(cidr)
        }

        fun parseOrNull(text: String): HomeNetwork? = runCatching { parse(text) }.getOrNull()
    }
}

/**
 * An IPv4 CIDR with its host bits cleared. Internal arithmetic for
 * [HomeNetwork]; addresses are unsigned 32-bit values held in a Long, so no
 * sign games.
 */
internal data class Cidr(
    val network: Long,
    val prefix: Int,
) {
    val size: Long get() = 1L shl (BITS - prefix)

    fun contains(address: Long): Boolean = address >= network && address < network + size

    fun containsAll(other: Cidr): Boolean = other.prefix >= prefix && contains(other.network)

    fun overlaps(other: Cidr): Boolean = containsAll(other) || other.containsAll(this)

    /**
     * The fewest CIDRs covering this one without [inner], which it must
     * contain: at each prefix length from this one's down to [inner]'s, the
     * half that does not hold [inner]. Sorted by address.
     */
    fun without(inner: Cidr): List<Cidr> =
        (prefix + 1..inner.prefix)
            .map { length ->
                val half = 1L shl (BITS - length)
                val holding = inner.network and mask(length)
                Cidr(holding xor half, length)
            }.sortedBy { it.network }

    override fun toString(): String = "${format(network)}/$prefix"

    companion object {
        private const val BITS = 32
        private const val OCTETS = 4
        private const val OCTET_MAX = 255
        private const val OCTET_DIGITS = 3
        private const val PREFIX_DIGITS = 2
        private const val OCTET_BITS = 8
        private const val ALL_ONES = 0xFFFF_FFFFL

        private fun mask(prefix: Int): Long = if (prefix == 0) 0L else (ALL_ONES shl (BITS - prefix)) and ALL_ONES

        fun parse(text: String): Cidr = requireNotNull(parseOrNull(text)) { "Not an IPv4 CIDR: $text" }

        /**
         * `a.b.c.d/p` or a bare `a.b.c.d` (a `/32`), strictly: four decimal
         * octets of at most three digits each, nothing signed, no IPv6.
         */
        fun parseOrNull(text: String): Cidr? {
            val parts = text.split('/')
            val prefix =
                (if (parts.size == 1) BITS.toString() else parts.getOrNull(1))
                    ?.takeIf { parts.size <= 2 && it.isDigits(PREFIX_DIGITS) }
                    ?.toInt()
                    ?.takeIf { it in 0..BITS }
            val octets =
                parts[0]
                    .split('.')
                    .takeIf { it.size == OCTETS }
                    ?.mapNotNull(::octetOrNull)
                    ?.takeIf { it.size == OCTETS }
            return if (prefix == null || octets == null) {
                null
            } else {
                val address = octets.fold(0L) { acc, octet -> (acc shl OCTET_BITS) or octet }
                Cidr(address and mask(prefix), prefix)
            }
        }

        fun format(address: Long): String =
            (OCTETS - 1 downTo 0).joinToString(".") { octet ->
                ((address shr (octet * OCTET_BITS)) and OCTET_MAX.toLong()).toString()
            }

        private fun octetOrNull(text: String): Long? =
            text.takeIf { it.isDigits(OCTET_DIGITS) }?.toLong()?.takeIf { it <= OCTET_MAX }

        private fun String.isDigits(max: Int): Boolean = length in 1..max && all { it in '0'..'9' }
    }
}
