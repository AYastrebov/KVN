package com.github.kvn.engine

/**
 * Why a start the system made without the app — Android's always-on VPN,
 * or a restart after the process died — could not begin a session.
 * Structured rather than a sentence for the reason [ResolverRefusal] is:
 * each surface that shows it says it in the user's language. [message] is
 * the English form for logs and for a surface without a string bundle.
 */
enum class StartFailure {
    /** The saved list has no server to connect to. */
    NO_SERVER,

    /** The app no longer holds the VPN consent: another app took it, or the user withdrew it. */
    NO_VPN_CONSENT,
    ;

    fun message(): String =
        when (this) {
            NO_SERVER -> "There is no server to connect to. Open KVN and add one."
            NO_VPN_CONSENT -> "KVN is no longer allowed to set up a VPN. Open KVN and connect once to allow it again."
        }
}
