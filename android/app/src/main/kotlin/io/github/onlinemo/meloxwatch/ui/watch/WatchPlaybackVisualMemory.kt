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
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedProvider
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedHold
import io.github.onlinemo.meloxwatch.ui.themes.PlaybackBackgroundDisplay
import kotlin.math.min
import kotlin.math.roundToInt

/** 只保留已绘制背景、播放封面与固定图标/字体；无读取、定时器、播放器或导航所有权。 */
@MainThread
internal class WatchPlaybackVisualMemory(private val canPresent: () -> Boolean) : AutoCloseable, ProbeEdgeBackRecordedProvider {
    private var closed = false
    private var moving = false
    private var awaitingBackground = false
    private var awaitingArtwork = false
    private var awaitingFonts = false
    private var awaitingIcons = false
    private var background: PlaybackBackgroundDisplay? = null
    private var backgroundPin: AutoCloseable? = null
    private var artwork: Bitmap? = null
    private var artworkIdentity: Any? = null
    private var artworkPin: AutoCloseable? = null
    private var lyrics: WatchLyricsMotionDrawing? = null
    private var fonts: LyricsFonts? = null
    private var fontScope: Any? = null
    private var iconScope: Any? = null
    private val icons = mutableMapOf<ThemeIconRole, ThemeIconImage>()
    private val replacingIcons = mutableSetOf<ThemeIconRole>()
    private var edgeHold: EdgeHold? = null
    private var glass: WatchGlassBackdrop? = null

    fun attachGlass(drawing: WatchGlassBackdrop) { glass = drawing; if (moving) drawing.freeze() }
    fun detachGlass(drawing: WatchGlassBackdrop) { if (glass === drawing) glass = null }

    fun attachLyrics(drawing: WatchLyricsMotionDrawing) { lyrics = drawing }
    fun detachLyrics(drawing: WatchLyricsMotionDrawing) { if (lyrics === drawing) lyrics = null }

    private fun current(): Boolean {
        if (!closed && canPresent()) return true
        hide()
        return false
    }
    fun canDraw(): Boolean = current()

    /** Each foreground resource settles independently of the background and artwork. */
    fun fontScope(scope: Any, pending: Boolean) {
        if (!current()) return
        if (fontScope != scope) { fonts = null; fontScope = scope }
        awaitingFonts = pending
    }

    fun iconScope(scope: Any, pending: Boolean, ready: Boolean = false) {
        if (!current()) return
        if (iconScope != scope || !pending && !ready) {
            icons.values.forEach { it.close() }
            icons.clear()
            replacingIcons.clear()
        } else if (awaitingIcons && !pending) {
            // A ready atlas replaces each old pin only after that role's actual draw.
            replacingIcons.addAll(icons.keys)
        }
        iconScope = scope
        awaitingIcons = pending
    }

    fun noteFonts(scope: Any, value: LyricsFonts) {
        if (current() && !moving && fontScope == scope) { fonts = value; awaitingFonts = false }
    }
    fun fontsForMotion(): LyricsFonts? = if (current() && (moving || awaitingFonts)) fonts else null

    fun noteIcon(role: ThemeIconRole, acquire: () -> ThemeIconImage?) {
        if (current() && !moving && (role !in icons || role in replacingIcons)) acquire()?.let {
            val previous = icons.put(role, it)
            replacingIcons.remove(role)
            previous?.close()
        }
    }
    fun iconForMotion(role: ThemeIconRole): ThemeIconImage? =
        if (current() && (moving || awaitingIcons)) icons[role] else null

    fun beginMotion() {
        if (current()) {
            lyrics?.beginMotion(); moving = true
            glass?.freeze()
            awaitingFonts = fonts != null; awaitingIcons = icons.isNotEmpty()
        }
    }

    fun settle(page: ProbePage) {
        if (!current()) { hide(); return }
        if (moving) {
            lyrics?.settle(page)
            moving = false
            awaitingBackground = background != null
            awaitingArtwork = page == ProbePage.PLAYBACK && artwork != null
            glass?.resume()
        }
    }

    fun noteBackground(display: PlaybackBackgroundDisplay) {
        if (!current() || moving || !display.visible || display.loading || display.issue != null || display.frame == null) return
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

    /** Only an actual surface rebind can extend the existing frame through its pending admission. */
    fun awaitBackground(viewport: BackgroundViewport?) {
        if (current() && viewport != null && background?.request?.viewport == viewport) awaitingBackground = true
    }

    /** A terminal replacement failure or a changed image scope cannot keep an old ready frame. */
    fun clearBackground() {
        val previous = backgroundPin
        backgroundPin = null
        background = null
        awaitingBackground = false
        previous?.close()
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

    /** Existing pins transfer before page retirement; no image, font or lyrics work starts here. */
    override fun pin(): ProbeEdgeBackRecordedHold? {
        if (!current() || edgeHold != null || moving) return null
        val recordedLyrics = lyrics?.hasRecordedFrameForEdgeBack == true
        val lyricsHold = lyrics?.pinForEdgeBack()
        if (recordedLyrics && lyricsHold == null) return null
        val glassOwner = glass
        val glassHold = glassOwner?.pin()
        val hold = EdgeHold(background, backgroundPin, artwork, artworkIdentity, artworkPin, fonts,
            fontScope, iconScope, icons.toMap(), awaitingBackground, awaitingArtwork, awaitingFonts, awaitingIcons,
            lyricsHold, glassOwner, glassHold)
        background = null; backgroundPin = null; artwork = null; artworkIdentity = null; artworkPin = null
        fonts = null; fontScope = null; iconScope = null; icons.clear(); replacingIcons.clear()
        awaitingBackground = false; awaitingArtwork = false; awaitingFonts = false; awaitingIcons = false
        edgeHold = hold
        return hold
    }

    private inner class EdgeHold(
        private val savedBackground: PlaybackBackgroundDisplay?, private var savedBackgroundPin: AutoCloseable?,
        private val savedArtwork: Bitmap?, private val savedArtworkIdentity: Any?, private var savedArtworkPin: AutoCloseable?,
        private var savedFonts: LyricsFonts?, private val savedFontScope: Any?, private val savedIconScope: Any?,
        private val savedIcons: Map<ThemeIconRole, ThemeIconImage>,
        private val savedAwaitingBackground: Boolean, private val savedAwaitingArtwork: Boolean,
        private val savedAwaitingFonts: Boolean, private val savedAwaitingIcons: Boolean,
        private var savedLyrics: ProbeEdgeBackRecordedHold?,
        private val savedGlassOwner: WatchGlassBackdrop?, private var savedGlass: WatchGlassBackdrop.Hold?,
    ) : ProbeEdgeBackRecordedHold {
        private var open = true
        private var restored = false
        override val valid: Boolean get() = open && !closed && edgeHold === this &&
            savedArtwork?.isRecycled != true && savedBackground?.frame?.image?.bitmap?.isRecycled != true &&
            savedIcons.values.none { it.bitmap.isRecycled } && savedLyrics?.valid != false && savedGlass?.valid != false

        override fun releaseUnadmitted() {
            if (!open || restored || closed || edgeHold !== this || !canPresent()) return
            savedLyrics?.releaseUnadmitted()
            savedGlass?.releaseUnadmitted(); savedGlassOwner?.resume()
            background = savedBackground; backgroundPin = savedBackgroundPin; savedBackgroundPin = null
            artwork = savedArtwork; artworkIdentity = savedArtworkIdentity; artworkPin = savedArtworkPin; savedArtworkPin = null
            fonts = savedFonts; savedFonts = null; icons.putAll(savedIcons)
            fontScope = savedFontScope; iconScope = savedIconScope
            awaitingBackground = savedAwaitingBackground || savedBackground != null
            awaitingArtwork = savedAwaitingArtwork || savedArtwork != null
            awaitingFonts = savedAwaitingFonts || fonts != null
            awaitingIcons = savedAwaitingIcons || icons.isNotEmpty()
            restored = true
            edgeHold = null
        }

        override fun retainAfterParentClearFailure() { if (open) WatchHeaderBackdropFailure.retain(this) }

        override fun close() {
            if (!open) return
            var failure: Throwable? = null
            // The parent has retired its commands. Reuse the unchanged source while visible
            // owners reacquire, so a canceled edge drag preserves its first returned frame.
            try { if (!restored && valid) releaseUnadmitted() } catch (closing: Throwable) { failure = closing }
            open = false
            if (edgeHold === this) edgeHold = null
            fun release(resource: AutoCloseable?) { try { resource?.close() } catch (closing: Throwable) {
                if (failure == null) failure = closing else if (failure !== closing) failure?.addSuppressed(closing)
            } }
            release(savedLyrics); savedLyrics = null
            release(savedBackgroundPin); savedBackgroundPin = null
            release(savedArtworkPin); savedArtworkPin = null
            release(savedGlass); savedGlass = null
            if (!restored) savedIcons.values.forEach(::release)
            savedFonts = null
            failure?.let { throw it }
        }
    }

    private fun clearArtwork() {
        val previous = artworkPin
        artworkPin = null; artwork = null; artworkIdentity = null; awaitingArtwork = false
        previous?.close()
    }

    fun hide() {
        lyrics?.clear()
        glass?.hide()
        moving = false; awaitingBackground = false; awaitingArtwork = false; awaitingFonts = false; awaitingIcons = false
        fonts = null; fontScope = null; iconScope = null
        icons.values.forEach { it.close() }
        icons.clear()
        replacingIcons.clear()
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
