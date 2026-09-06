package com.github.kvn.desktopApp.daemon

import io.grpc.Status
import io.grpc.StatusException

/**
 * A daemon call that failed, classified so the UI can say something useful.
 *
 * The daemon's own message is preserved for [Kind.INVALID_CONFIG] because it
 * is shoes' parse or validation error verbatim — the most useful sentence
 * available and one this app could not reconstruct.
 */
class DaemonFailure(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind {
        ALREADY_RUNNING,
        NOT_RUNNING,
        INVALID_CONFIG,
        DEVICE,
        NETWORK,
        UNAUTHORIZED,
        UNAVAILABLE,
        INTERNAL,
    }

    companion object {
        fun from(e: StatusException): DaemonFailure {
            val description = e.status.description.orEmpty()
            val kind = kindFor(e.status.code)
            return DaemonFailure(kind, messageFor(kind, description), e)
        }

        private fun kindFor(code: Status.Code): Kind =
            when (code) {
                Status.Code.ALREADY_EXISTS -> Kind.ALREADY_RUNNING
                Status.Code.NOT_FOUND -> Kind.NOT_RUNNING
                Status.Code.INVALID_ARGUMENT -> Kind.INVALID_CONFIG
                Status.Code.FAILED_PRECONDITION -> Kind.DEVICE
                Status.Code.UNAVAILABLE -> Kind.UNAVAILABLE
                Status.Code.PERMISSION_DENIED -> Kind.UNAUTHORIZED
                else -> Kind.INTERNAL
            }

        private fun messageFor(
            kind: Kind,
            description: String,
        ): String =
            when (kind) {
                Kind.INVALID_CONFIG -> description
                Kind.ALREADY_RUNNING -> "A tunnel is already running."
                Kind.NOT_RUNNING -> "No tunnel is running."
                Kind.DEVICE -> "Could not create the network interface."
                Kind.NETWORK -> "Could not configure routes or DNS."
                Kind.UNAUTHORIZED -> "This account is not allowed to control the VPN daemon."
                Kind.UNAVAILABLE -> "The VPN daemon is not reachable."
                Kind.INTERNAL -> description.ifBlank { "The VPN daemon reported an internal error." }
            }
    }
}
