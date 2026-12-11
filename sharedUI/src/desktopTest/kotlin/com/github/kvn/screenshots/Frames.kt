package com.github.kvn.screenshots

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.decodeToSvgPainter
import java.io.File

/*
 * What goes around a screenshot: a phone, a desktop window, and the two
 * pictures made of them. Nothing in here is the app.
 */

private const val OUTPUT_DENSITY = 2f
private val BEZEL = Color(0xFF15171A)
private val BEZEL_EDGE = Color(0xFF4A4F55)
private val SHADOW = Color(0xFF000000)

internal fun picture(
    size: DpSize,
    density: Float = OUTPUT_DENSITY,
    content: @Composable () -> Unit,
): ImageBitmap {
    val scene =
        ImageComposeScene(
            width = (size.width.value * density).toInt(),
            height = (size.height.value * density).toInt(),
            density = Density(density),
            content = content,
        )
    return scene.render().toComposeImageBitmap().also { scene.close() }
}

/** The colour the screen has at its top edge, for the bar that continues it. */
private fun ImageBitmap.topColor(): Color = toPixelMap(0, 0, 1, 1)[0, 0]

private fun inkOn(color: Color): Color = if (color.luminance() > 0.5f) Color(0xFF1A1C1C) else Color(0xFFF1F1F2)

/** [screen] on a phone [width] wide, under a status bar with the usual 9:41. */
@Composable
internal fun Phone(
    screen: ImageBitmap,
    width: Dp,
    modifier: Modifier = Modifier,
) {
    val unit = width / 100
    val outer = RoundedCornerShape(unit * 13)
    val top = screen.topColor()
    Column(
        modifier
            .width(width)
            .shadow(unit * 5, outer, ambientColor = SHADOW, spotColor = SHADOW)
            .background(BEZEL, outer)
            .border(1.dp, BEZEL_EDGE, outer)
            .padding(unit * 2.5f)
            .clip(RoundedCornerShape(unit * 10.5f))
            .background(top),
    ) {
        Box(Modifier.fillMaxWidth().height(unit * 10).padding(horizontal = unit * 8)) {
            BasicText(
                text = "9:41",
                style = TextStyle(inkOn(top), (unit.value * 4).sp, FontWeight.SemiBold),
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Box(Modifier.align(Alignment.Center).size(unit * 4.6f).background(Color.Black, CircleShape))
        }
        Image(screen, contentDescription = null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
    }
}

/** [screen] in a desktop window [width] wide, with a title bar. */
@Composable
internal fun DesktopWindow(
    screen: ImageBitmap,
    width: Dp,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val top = screen.topColor()
    val ink = inkOn(top)
    Column(
        modifier
            .width(width)
            .shadow(24.dp, shape, ambientColor = SHADOW, spotColor = SHADOW)
            .background(top, shape)
            .border(1.dp, ink.copy(alpha = 0.18f), shape)
            .clip(shape),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(ink.copy(alpha = 0.05f))
                .padding(horizontal = 14.dp),
        ) {
            Row(Modifier.align(Alignment.CenterStart), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0xFFFF5F57, 0xFFFEBC2E, 0xFF28C840).forEach {
                    Box(Modifier.size(12.dp).background(Color(it), CircleShape))
                }
            }
            BasicText(
                text = "KVN",
                style = TextStyle(ink.copy(alpha = 0.7f), 13.sp, FontWeight.SemiBold),
                modifier = Modifier.align(Alignment.Center),
            )
        }
        Image(screen, contentDescription = null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
    }
}

internal val HERO_SIZE = DpSize(1260.dp, 760.dp)

/** The picture at the top of the README, on a transparent background. */
@Composable
internal fun Hero(
    desktop: ImageBitmap,
    phone: ImageBitmap,
) {
    Box(Modifier.fillMaxSize().padding(start = 32.dp, top = 24.dp, end = 32.dp, bottom = 44.dp)) {
        DesktopWindow(desktop, 980.dp, Modifier.align(Alignment.TopStart))
        Phone(phone, 246.dp, Modifier.align(Alignment.BottomEnd))
    }
}

/** What GitHub asks a social preview to be. */
internal val SOCIAL_SIZE = DpSize(1280.dp, 640.dp)

@Composable
internal fun SocialPreview(
    logo: File,
    left: ImageBitmap,
    right: ImageBitmap,
) {
    val painter = logo.readBytes().decodeToSvgPainter(Density(OUTPUT_DENSITY))
    Row(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(Color(0xFF0E1A2B), Color(0xFF15304F), Color(0xFF10202F))))
            .padding(start = 72.dp, end = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Image(painter, contentDescription = null, Modifier.height(230.dp))
            Spacer(Modifier.height(28.dp))
            BasicText(
                text = "A VPN client with\nno open proxy on localhost",
                style = TextStyle(Color.White, 40.sp, FontWeight.Bold, lineHeight = 48.sp),
            )
            Spacer(Modifier.height(16.dp))
            BasicText(
                text = "Android · iOS · macOS · Linux · Windows",
                style = TextStyle(Color(0xFFB9CBE0), 22.sp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Phone(left, 250.dp, Modifier.padding(top = 40.dp))
            Phone(right, 250.dp)
        }
    }
}
