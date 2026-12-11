package com.github.kvn.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import com.github.kvn.component.LocalTunnelChecks
import com.github.kvn.engine.VpnState
import com.github.kvn.theme.AppTheme
import com.github.kvn.theme.ThemeMode
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.VpnViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler

internal const val SCREEN_DENSITY = 3f
private const val FRAME_MILLIS = 16L
private const val SETTLE_FRAMES = 120
private const val SECOND_MILLIS = 1_000L

/** 1 h 24 min 7 s: what the timer reads. Virtual time, so it costs nothing. */
private const val SESSION_MILLIS = 5_047_000L
private const val BYTES_UP = 48_300_000L
private const val BYTES_DOWN = 1_270_000_000L
private const val RATE_UP = 412_000L
private const val RATE_DOWN = 8_640_000L

/** What a screen is drawn from: the app's own view model over demo data. */
internal class Demo(
    val viewModel: VpnViewModel,
    val controller: DemoVpnController,
)

/**
 * Draws one screen of the app to an image.
 *
 * The scene runs on [scheduler]'s virtual time, so animations settle and the
 * connection timer reads an hour without waiting for it. The traffic rates
 * are the exception: they divide by a monotonic clock, so the one second they
 * are measured over is slept.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalComposeUiApi::class)
internal class ScreenRender(
    private val scheduler: TestCoroutineScheduler,
    private val size: DpSize,
    private val theme: ThemeMode,
    private val connected: Boolean,
    private val density: Float = SCREEN_DENSITY,
    private val hideAddresses: Boolean = false,
) {
    private var nanos = 0L

    fun draw(
        tap: Offset? = null,
        content: @Composable (Demo) -> Unit,
    ): ImageBitmap {
        val demo =
            Demo(
                viewModel =
                    VpnViewModel(
                        store = DemoConfigStore(ConfigSnapshot(demoServers, "ams", hideAddresses = hideAddresses)),
                        vpnController = disconnected,
                        probeServer = { host, _, _ -> demoProbe(host) },
                    ),
                controller = DemoVpnController(if (connected) VpnState.Connected() else VpnState.Disconnected),
            )
        scheduler.runCurrent()
        val scene =
            ImageComposeScene(
                width = (size.width.value * density).toInt(),
                height = (size.height.value * density).toInt(),
                density = Density(density),
                coroutineContext = StandardTestDispatcher(scheduler),
            ) {
                CompositionLocalProvider(LocalTunnelChecks provides DemoChecks) {
                    AppTheme(mode = theme, onThemeChanged = {}) { content(demo) }
                }
            }
        try {
            settle(scene)
            if (connected) run(scene, demo.controller)
            if (tap != null) {
                val at = tap * density
                scene.sendPointerEvent(PointerEventType.Press, at)
                scene.sendPointerEvent(PointerEventType.Release, at)
                // Off the screen, or the row that opens under the pointer is drawn hovered.
                scene.sendPointerEvent(PointerEventType.Exit, Offset(-1f, -1f))
                settle(scene)
            }
            return scene.render(nanos).toComposeImageBitmap()
        } finally {
            scene.close()
        }
    }

    private fun settle(scene: ImageComposeScene) =
        repeat(SETTLE_FRAMES) {
            scheduler.advanceTimeBy(FRAME_MILLIS)
            scheduler.runCurrent()
            nanos += FRAME_MILLIS * 1_000_000
            scene.render(nanos)
        }

    /** An hour of session, then one real second with traffic in it. */
    private fun run(
        scene: ImageComposeScene,
        controller: DemoVpnController,
    ) {
        controller.state.value = VpnState.Connected(BYTES_UP, BYTES_DOWN)
        settle(scene)
        scheduler.advanceTimeBy(SESSION_MILLIS)
        scheduler.runCurrent()
        controller.state.value = VpnState.Connected(BYTES_UP + RATE_UP, BYTES_DOWN + RATE_DOWN)
        scene.render(nanos)
        Thread.sleep(SECOND_MILLIS)
        scheduler.advanceTimeBy(SECOND_MILLIS)
        scheduler.runCurrent()
        repeat(2) {
            nanos += FRAME_MILLIS * 1_000_000
            scene.render(nanos)
        }
    }

    private companion object {
        /** The list is measured only while disconnected, and a screenshot wants both. */
        val disconnected = DemoVpnController(VpnState.Disconnected)
    }
}
