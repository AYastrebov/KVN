package com.github.kvn.session

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.StartFailure

/** What a start connects to, found when it runs: a session's link and DNS choice, or why there is none. */
sealed interface StartTarget {
    data class Session(
        val shareLink: String,
        val dns: DnsChoice,
    ) : StartTarget

    data class Refused(
        val failure: StartFailure,
    ) : StartTarget
}
