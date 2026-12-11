package com.github.kvn.screenshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.kvn.screen.EditConfigScreen
import com.github.kvn.screen.MainScreen
import com.github.kvn.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import kotlin.test.Test

private const val DIR_ENV = "KVN_SCREENSHOTS_DIR"
private val PHONE_SCREEN = DpSize(400.dp, 820.dp)
private val DESKTOP_SCREEN = DpSize(1080.dp, 700.dp)

/** On the phone's node bar, which opens the server list. */
private val NODE_BAR = Offset(120f, 780f)

/**
 * Draws the README's pictures from the app's real screens and made-up servers
 * (docs/build.md, "Screenshots"). Does nothing unless [DIR_ENV] names the
 * directory to write them to.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadmeScreenshots {
    private val scheduler = TestCoroutineScheduler()

    @Test
    fun draw() {
        val out = System.getenv(DIR_ENV)?.let(::File) ?: return
        out.mkdirs()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        try {
            val light = Shots(ThemeMode.Light)
            val dark = Shots(ThemeMode.Dark)
            listOf("light" to light, "dark" to dark).forEach { (name, shots) ->
                framed(shots.home).writeTo(out.resolve("connected-$name.png"))
                framed(shots.servers).writeTo(out.resolve("servers-$name.png"))
                framed(shots.hidden).writeTo(out.resolve("hidden-$name.png"))
                framed(shots.edit).writeTo(out.resolve("edit-$name.png"))
            }
            // The phone in the other theme, so it stands out from the window behind it.
            picture(HERO_SIZE) { Hero(light.desktop, dark.home) }.writeTo(out.resolve("hero-light.png"))
            picture(HERO_SIZE) { Hero(dark.desktop, light.home) }.writeTo(out.resolve("hero-dark.png"))
            val logo = out.resolve("../kvn-logo.svg")
            if (logo.exists()) {
                picture(SOCIAL_SIZE, density = 1f) { SocialPreview(logo, dark.home, light.servers) }
                    .writeTo(out.resolve("social-preview.png"))
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private inner class Shots(
        theme: ThemeMode,
    ) {
        val desktop =
            ScreenRender(scheduler, DESKTOP_SCREEN, theme, connected = true, density = 2f).draw { it.Main() }
        val home = ScreenRender(scheduler, PHONE_SCREEN, theme, connected = true).draw { it.Main() }
        val servers = ScreenRender(scheduler, PHONE_SCREEN, theme, connected = true).draw(NODE_BAR) { it.Main() }
        val hidden =
            ScreenRender(scheduler, PHONE_SCREEN, theme, connected = true, hideAddresses = true)
                .draw(NODE_BAR) { it.Main() }
        val edit =
            ScreenRender(scheduler, PHONE_SCREEN, theme, connected = false)
                .draw { EditConfigScreen(it.viewModel, "ams", onBack = {}) }
    }
}

private fun framed(screen: ImageBitmap) =
    picture(DpSize(300.dp, 640.dp)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Phone(screen, 272.dp) }
    }

@Composable
private fun Demo.Main() {
    MainScreen(viewModel, controller, onAddConfig = {}, onEditConfig = {}, onOpenSettings = {})
}

private fun ImageBitmap.writeTo(file: File) {
    val data = checkNotNull(Image.makeFromBitmap(asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG))
    file.writeBytes(data.bytes)
}
