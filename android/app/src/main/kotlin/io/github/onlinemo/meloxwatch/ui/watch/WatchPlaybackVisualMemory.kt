package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Bitmap
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLease
import io.github.onlinemo.meloxwatch.data.themes.BackgroundViewport
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapLease
import io.github.onlinemo.meloxwatch.data.themes.ThemeIconImage
import io.github.onlinemo.meloxwatch.data.themes.ThemeIconRole
import io.github.onlinemo.meloxwatch.ui.lyrics.LyricsFonts
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.themes.PlaybackBackgroundDisplay
import kotlin.math.min
import kotlin.math.roundToInt

/** 只保留已绘制背景、播放封面与固定图标/字体；无读取、定时器、播放器或导航所有权。 */
@MainThread
internal class WatchPlaybackVisualMemory(private val canPresent: () -> Boolean) : AutoCloseable {
    private var closed = false
    private var moving = false
    private var awaitingBackground = false
    private var awaitingArtwork = false
    private var background: PlaybackBackgroundDisplay? = null
    private var backgroundPin: AutoCloseable? = null
    private var artwork: Bitmap? = null
    private var artworkIdentity: Any? = null
    private var artworkPin: AutoCloseable? = null
    private var lyrics: WatchLyricsMotionDrawing? = null
    private var fonts: LyricsFonts? = null
    private val icons = mutableMapOf<ThemeIconRole, ThemeIconImage>()

    fun attachLyrics(drawing: WatchLyricsMotionDrawing) { lyrics = drawing }
    fun detachLyrics(drawing: WatchLyricsMotionDrawing) { if (lyrics === drawing) lyrics = null }

    private fun current(): Boolean {
        if (!closed && canPresent()) return true
        hide()
        return false
    }
    fun canDraw(): Boolean = current()

    fun noteFonts(value: LyricsFonts) { if (current() && !moving) fonts = value }
    fun fontsForMotion(): LyricsFonts? = if (current() && (moving || awaitingBackground || awaitingArtwork)) fonts else null

    fun noteIcon(role: ThemeIconRole, acquire: () -> ThemeIconImage?) {
        if (current() && !moving && role !in icons) acquire()?.let { icons[role] = it }
    }
    fun iconForMotion(role: ThemeIconRole): ThemeIconImage? =
        if (current() && (moving || awaitingBackground || awaitingArtwork)) icons[role] else null

    fun beginMotion() {
        if (current()) { lyrics?.beginMotion(); moving = true }
    }

    fun settle(page: ProbePage) {
        if (!current()) { hide(); return }
        if (moving) {
            lyrics?.settle(page)
            moving = false
            awaitingBackground = background != null
            awaitingArtwork = page == ProbePage.PLAYBACK && artwork != null
        }
    }

    fun noteBackground(display: PlaybackBackgroundDisplay) {
        if (!current() || moving || !display.visible || display.frame == null) return
        if (background !== display) {
            val image = display.frame.image
            val nextPin = image?.retain()
            if (image != null && nextPin == null) return
            val previous = backgroundPin
            background = display
            backgroundPin = nextPin
            previous?.close()
        }
        awaitingBackground = false
    }

    fun backgroundFor(viewport: BackgroundViewport?): PlaybackBackgroundDisplay? {
        if (!current() || !moving && !awaitingBackground || viewport == null) return null
        return background?.takeIf { it.request?.viewport == viewport }
    }

    private fun noteArtwork(identity: Any, bitmap: Bitmap, retain: () -> AutoCloseable?) {
        if (!current() || moving) return
        if (artworkIdentity === identity) { awaitingArtwork = false; return }
        val next = retain() ?: return
        val previous = artworkPin
        artwork = bitmap
        artworkIdentity = identity
        artworkPin = next
        awaitingArtwork = false
        previous?.close()
    }

    fun noteArtwork(lease: ArtworkLease) = noteArtwork(lease, lease.bitmap, lease::retain)
    fun noteArtwork(lease: ThemeBitmapLease) = noteArtwork(lease, lease.bitmap, lease::retain)

    fun artworkForMotion(): Bitmap? = if (current() && (moving || awaitingArtwork)) artwork else null

    private fun clearArtwork() {
        val previous = artworkPin
        artworkPin = null; artwork = null; artworkIdentity = null; awaitingArtwork = false
        previous?.close()
    }

    fun hide() {
        lyrics?.clear()
        moving = false; awaitingBackground = false; awaitingArtwork = false
        fonts = null
        icons.values.forEach { it.close() }
        icons.clear()
        val previous = backgroundPin
        backgroundPin = null; background = null
        try { previous?.close() } finally { clearArtwork() }
    }

    override fun close() {
        closed = true
        hide()
    }
}

internal val LocalWatchPlaybackVisualMemory = staticCompositionLocalOf<WatchPlaybackVisualMemory?> { null }
internal val LocalWatchPlaybackDrawing = staticCompositionLocalOf { false }

/** 仅播放封面使用此保帧；普通曲库与在线列表不登记额外资源。 */
@Composable
internal fun Modifier.watchPlaybackArtwork(lease: ArtworkLease?, visible: Boolean): Modifier =
    playbackArtworkModifier(visible, lease != null) { memory -> lease?.let(memory::noteArtwork) }

@Composable
internal fun Modifier.watchPlaybackArtwork(lease: ThemeBitmapLease?, visible: Boolean): Modifier =
    playbackArtworkModifier(visible, lease != null) { memory -> lease?.let(memory::noteArtwork) }

@Composable
private fun Modifier.playbackArtworkModifier(visible: Boolean, hasImage: Boolean,
    note: (WatchPlaybackVisualMemory) -> Unit): Modifier {
    val memory = LocalWatchPlaybackVisualMemory.current ?: return this
    return drawWithContent {
        if (!memory.canDraw()) return@drawWithContent
        val held = memory.artworkForMotion()
        if (visible && hasImage) {
            drawContent()
            note(memory)
        } else if (held == null) drawContent() else {
            val side = min(held.width, held.height)
            drawImage(held.asImageBitmap(),
                srcOffset = IntOffset((held.width - side) / 2, (held.height - side) / 2),
                srcSize = IntSize(side, side),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
        }
    }
}
