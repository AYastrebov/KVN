package com.github.kvn.engine

/**
 * Why a start could not begin a session, where the reason is KVN's own state
 * and not the server or the engine: a start Android made without the app
 * (always-on VPN, or a restart after the process died), or a desktop with no
 * helper to run the tunnel.
 * Structured rather than a sentence for the reason [ResolverRefusal] is:
 * each surface that shows it says it in the user's language. [message] is
 * the English form for logs and for a surface without a string bundle.
 */
enum class StartFailure {
    /** The saved list has no server to connect to. */
    NO_SERVER,

    /** The app no longer holds the VPN consent: another app took it, or the user withdrew it. */
    NO_VPN_CONSENT,

    /** Desktop: no system helper is listening, so nothing here can carry a tunnel. */
    NO_HELPER,
    ;

    fun message(): String =
        when (this) {
            NO_SERVER -> "There is no server to connect to. Open KVN and add one."
            NO_VPN_CONSENT -> "KVN is no longer allowed to set up a VPN. Open KVN and connect once to allow it again."
            NO_HELPER ->
                "KVN's system helper is not running, and KVN cannot connect without it. Restart KVN and accept " +
                    "its offer to install the helper, or reinstall KVN."
        }
}

/** An engine's way to hand a [StartFailure] to the controller, which publishes it on the error. */
class StartFailureException(
    val failure: StartFailure,
) : Exception(failure.message())
