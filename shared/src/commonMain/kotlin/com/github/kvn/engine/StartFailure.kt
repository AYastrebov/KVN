package com.github.kvn.engine

/**
 * A missing prerequisite for a session, such as VPN consent on Android or
 * the system helper on desktop, which can also go missing while one runs.
 * Each surface translates the failure when it displays it. [message] is the
 * English fallback for logs and surfaces without a string bundle.
 */
enum class StartFailure {
    /** The saved list has no server to connect to. */
    NO_SERVER,

    /** The app no longer holds the VPN consent: another app took it, or the user withdrew it. */
    NO_VPN_CONSENT,

    /** Desktop: no system helper is listening, so nothing here can carry a tunnel. */
    NO_HELPER,

    /** Desktop: the helper stopped answering while a session ran, so the tunnel may be up or gone. */
    HELPER_LOST,

    /** The user declined Android's VPN connection request in the app. */
    VPN_CONSENT_DENIED,
    ;

    fun message(): String =
        when (this) {
            NO_SERVER -> "There is no server to connect to. Open KVN and add one."
            NO_VPN_CONSENT -> "KVN is no longer allowed to set up a VPN. Open KVN and connect once to allow it again."
            VPN_CONSENT_DENIED -> "VPN permission denied."
            NO_HELPER ->
                "KVN's system helper is not running, and KVN cannot connect without it. Restart KVN and accept " +
                    "its offer to install the helper, or reinstall KVN."
            HELPER_LOST -> "KVN lost contact with its system helper, so the VPN may be off. Connect again."
        }
}

/** An engine's way to hand a [StartFailure] to the controller, which publishes it on the error. */
class StartFailureException(
    val failure: StartFailure,
) : Exception(failure.message())
