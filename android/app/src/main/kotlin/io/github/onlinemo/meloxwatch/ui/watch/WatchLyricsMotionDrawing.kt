package io.github.onlinemo.meloxwatch.ui.watch

import androidx.annotation.MainThread
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.onlinemo.meloxwatch.data.fonts.LyricsFontSettings
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayState
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsClockMapping
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntime
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedHold
import io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsDrawingSource

internal data class WatchLyricsMotionScope(val identity: LyricsDrawingSource, val display: LyricsDisplayState,
    val appearance: AppearanceOptions, val fontSettings: LyricsFontSettings?, val backendGeneration: Long?, val backupEpoch: Any,
    val mapping: LyricsClockMapping?, val powerSaveMode: Boolean?) {
    /** Retirement makes the power observation unknown; a newly observed value still revokes an old frame. */
    fun matches(other: WatchLyricsMotionScope?): Boolean = other != null &&
        identity == other.identity && display == other.display && appearance == other.appearance &&
        fontSettings == other.fontSettings && backendGeneration == other.backendGeneration &&
        backupEpoch === other.backupEpoch && (other.mapping == null || mapping == other.mapping) &&
        (other.powerSaveMode == null || powerSaveMode == other.powerSaveMode)
}

/** One actually drawn native viewport; it owns no document, observer, clock, control or file read. */
@MainThread
internal class WatchLyricsMotionDrawing(private var layer: GraphicsLayer?, private val canPresent: () -> Boolean,
    private val readScope: () -> WatchLyricsMotionScope?) : AutoCloseable {
    private class Frame(val source: WatchLyricsMotionScope, val page: ProbePageRuntime.PageBinding,
        val density: Density, val direction: LayoutDirection, val size: IntSize) { var rejected = false }
    private var frame: Frame? = null
    private var recording: Frame? = null
    private var moving = false
    private var awaiting = false
    private var closed = false
    private var edgeHold: EdgeHold? = null
    internal val hasRecordedFrameForEdgeBack: Boolean get() = frame != null
    internal val hasRetainedFrame: Boolean get() {
        val saved = frame ?: return false
        return !saved.rejected && layer?.isReleased == false && canPresent() && saved.source.matches(readScope())
    }

    fun beginMotion() {
        if (!hasRetainedFrame) { clear(); return }
        moving = true
    }

    fun settle(page: ProbePage) {
        if (!moving) return
        moving = false
        awaiting = page == ProbePage.LYRICS && frame != null
    }

    /** The parent edge graph owns this exact child until its commands have been cleared. */
    fun pinForEdgeBack(): ProbeEdgeBackRecordedHold? {
        val saved = frame ?: return null
        val exact = layer ?: return null
        if (closed || edgeHold != null || !hasRetainedFrame) return null
        return EdgeHold(saved, exact, moving, awaiting).also {
            frame = null; recording = null; moving = false; awaiting = false; edgeHold = it
        }
    }

    private inner class EdgeHold(private val saved: Frame, private val exact: GraphicsLayer,
        private val wasMoving: Boolean, private val wasAwaiting: Boolean) : ProbeEdgeBackRecordedHold {
        private var open = true
        private var restored = false
        override val valid: Boolean get() = open && !closed && edgeHold === this && !saved.rejected &&
            !exact.isReleased && saved.source.matches(readScope())
        override fun releaseUnadmitted() {
            if (!valid || !canPresent() || frame != null) return
            frame = saved; moving = wasMoving; awaiting = wasAwaiting
            edgeHold = null; restored = true
        }
        override fun retainAfterParentClearFailure() { if (open) WatchHeaderBackdropFailure.retain(this) }
        override fun close() {
            if (!open) return
            open = false
            if (edgeHold === this) edgeHold = null
            if (!restored && !exact.isReleased) try {
                exact.record(saved.density, saved.direction, saved.size) { }
            } catch (_: RuntimeException) {
                if (layer === exact) layer = null
            }
        }
    }

    fun draw(scope: ContentDrawScope, page: ProbePageRuntime.PageBinding?, normalReady: Boolean, staticDrawing: Boolean = false) {
        val exact = layer
        val source = readScope()
        val size = IntSize(scope.size.width.toInt(), scope.size.height.toInt())
        val hardware = scope.drawContext.canvas.nativeCanvas.isHardwareAccelerated
        if (!canPresent()) { clear(); return }
        if (source == null) {
            clear()
            if (staticDrawing || page?.visibleNow == true) scope.drawContent()
            return
        }
        if (exact == null || exact.isReleased || !hardware || size.width !in 1..2048 || size.height !in 1..2048 ||
            size.width.toLong() * size.height > 2L * 1024L * 1024L) {
            clear()
            if (staticDrawing || page?.visibleNow == true) scope.drawContent()
            return
        }
        val saved = frame
        if ((moving || awaiting || staticDrawing && !normalReady) && saved != null && (!saved.source.matches(source) || saved.size != size ||
                saved.density.density != scope.density || saved.density.fontScale != scope.fontScale || saved.direction != scope.layoutDirection)) {
            clear()
        }
        // An admitted selector may still await its new Page/Entry; prefer the same-source frame.
        if (moving || !normalReady && (awaiting || staticDrawing)) {
            val held = frame
            if (held != null && !held.rejected) {
                with(scope) { drawLayer(exact) }
                if (held.rejected) clear()
            } else if (staticDrawing) scope.drawContent()
            return
        }
        if (!normalReady || page?.visibleNow != true) {
            if (page?.visibleNow == true) { clear(); scope.drawContent() }
            else if (staticDrawing) scope.drawContent()
            return
        }
        // A newly ready page owns live recording; awaiting belongs only to retained commands.
        awaiting = false
        val captured = Frame(source, page, Density(scope.density, scope.fontScale), scope.layoutDirection, size)
        frame = captured
        recording = captured
        var failed = false
        try {
            with(scope) {
                exact.record(size = size) {
                    if (frame === captured && !closed && edgeHold == null && !moving && !awaiting && page.visibleNow &&
                        canPresent() && source.matches(readScope())) {
                        // Native display-list recreation may run after the original draw returns.
                        val previousRecording = recording
                        recording = captured
                        try { scope.drawContent() }
                        finally { if (recording === captured) recording = previousRecording }
                    } else captured.rejected = true
                }
            }
        } catch (_: RuntimeException) { failed = true }
        finally { recording = null }
        if (failed || captured.rejected || !canPresent() || !captured.source.matches(readScope()) || !page.visibleNow) {
            clear()
            if (canPresent() && captured.source.matches(readScope()) && page.visibleNow) scope.drawContent()
            return
        }
        with(scope) { drawLayer(exact) }
        if (captured.rejected) clear()
    }

    fun clear() {
        val captured = frame
        frame = null; recording = null; moving = false; awaiting = false
        val exact = layer ?: return
        if (captured != null && !exact.isReleased) try {
            // As in edge-return retention, replacing commands releases the retired child graph.
            exact.record(captured.density, captured.direction, captured.size) { }
        } catch (_: RuntimeException) { layer = null }
    }

    override fun close() { closed = true; clear(); layer = null }
}

internal val LocalWatchLyricsMotionDrawing = staticCompositionLocalOf<WatchLyricsMotionDrawing?> { null }
