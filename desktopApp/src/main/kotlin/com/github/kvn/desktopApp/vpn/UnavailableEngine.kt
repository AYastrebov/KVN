package com.github.kvn.desktopApp.vpn

import com.github.kvn.session.EngineEvent
import com.github.kvn.session.TunnelEngine
import com.github.kvn.session.TunnelPlan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The engine where nothing can carry a tunnel: every start fails with
 * [failure]. The app still opens, so the user can read why, reach the logs and
 * edit servers, and is never shown a connection that does not exist.
 */
class UnavailableEngine(
    private val failure: () -> Exception,
) : TunnelEngine {
    override val events: Flow<EngineEvent> = emptyFlow()

    /** Nothing is dialled, and a failed lookup would hide the real reason. */
    override val resolvesProxy: Boolean = false

    override suspend fun start(plan: TunnelPlan): Unit = throw failure()

    /** Nothing ever started, so it is down. */
    override suspend fun stop() = Unit
}
