package io.github.onlinemo.meloxwatch.ui.themes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onlinemo.meloxwatch.data.local.DirectPlaybackMetadata
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.data.themes.BackgroundViewport
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundImageKey
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundOptions
import io.github.onlinemo.meloxwatch.data.themes.ThemeBackgroundMode
import io.github.onlinemo.meloxwatch.data.themes.ThemeSnapshot
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntime
import io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackVisualMemory
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlassBackdrop
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchGlassBackdrop
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPowerSnapshot
import kotlin.math.roundToInt

/** The actual Page/Window identity owns work; this surface has no independent lifecycle owner. */
@Composable
internal fun PlaybackBackgroundSurface(
    model: PlaybackBackgroundViewModel,
    snapshot: ThemeSnapshot,
    options: PlaybackBackgroundOptions,
    customKey: PlaybackBackgroundImageKey.Custom?,
    playingTrack: LibraryTrack?,
    artworkPath: ArtworkReadPath,
    artworkRevision: Long,
    pageBinding: ProbePageRuntime.PageBinding?,
    physicalRoundClipInWindow: BackgroundRoundClip?,
    modifier: Modifier = Modifier,
    visualMemory: WatchPlaybackVisualMemory? = null,
    directMetadata: DirectPlaybackMetadata? = null,
    coverSourceFailed: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val actualRound = LocalConfiguration.current.isScreenRound
    val readingMask = remember(snapshot.effectiveManifest.palette) { readingMaskForPalette(snapshot.effectiveManifest.palette) }
    var position by remember { mutableStateOf<PlaybackSurfacePosition?>(null) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val app = LocalContext.current.applicationContext as? MeloXApplication
    val parentScope = rememberCoroutineScope()
    val glass = remember(app, model, visualMemory) {
        if (app == null || visualMemory == null) null else
            WatchGlassBackdrop(app.localProviderIo, app.themeBitmaps, parentScope, visualMemory::canDraw)
    }
    val glassEnabled = LocalWatchAppearance.current.dynamicBlurEnabled && LocalWatchPowerSnapshot.current.powerSaveMode != true
    val glassSigma = with(LocalDensity.current) { 10.dp.toPx() }
    SideEffect {
        glass?.updateEnabled(glassEnabled)
        if (visualMemory?.canDraw() == false) glass?.hide()
    }
    DisposableEffect(glass, visualMemory) {
        glass?.let { visualMemory?.attachGlass(it) }
        onDispose { glass?.close(); glass?.let { visualMemory?.detachGlass(it) } }
    }
    val composedPosition = position
    val viewport = composedPosition?.let { playbackBackgroundViewport(it.width, it.height, it.originX, it.originY,
        actualRound, physicalRoundClipInWindow) }
    var surfaceBinding by remember(model, pageBinding) {
        mutableStateOf<ProbePageRuntime.BackgroundBinding?>(null)
    }
    DisposableEffect(model, pageBinding, viewport, visualMemory) {
        visualMemory?.awaitBackground(viewport)
        // Model identity is checked before retiring any existing slot or claiming resource work.
        val exact = if (viewport != null) pageBinding?.bindBackground(model) else null
        surfaceBinding = exact
        onDispose {
            exact?.close()
            if (surfaceBinding === exact) surfaceBinding = null
        }
    }
    val exact = surfaceBinding
    LaunchedEffect(model, exact, snapshot, options, customKey, playingTrack, directMetadata, artworkPath, artworkRevision, viewport) {
        val current = viewport
        // Queued work reads the real Page/Window/media/selection gates again at admission.
        if (exact?.isCurrent != true || current == null || position != composedPosition) return@LaunchedEffect
        exact.updateScene(ProbePageRuntime.BackgroundScene(snapshot, options, customKey,
            playingTrack, artworkPath, artworkRevision, current, directMetadata))
    }
    val base = remember(snapshot, options, viewport) {
        PlaybackBackgroundDisplay(request = PlaybackBackgroundRequest(snapshot, options, null,
            viewport ?: BackgroundViewport(1, 1)))
    }
    val active = exact?.isCurrent == true && position == composedPosition && viewport != null
    val resolutionIssue = if (active) model.resolutionIssue.collectAsStateWithLifecycle().value else null
    // Hidden or rejected pages do not keep a background StateFlow observer alive.
    val shown = if (active) {
        val display by model.display.collectAsStateWithLifecycle()
        if (exact?.isPresented(display, viewport) == true) display else base
    } else base
    val mode = if (options.mode == ThemeBackgroundMode.DEFAULT) snapshot.effectiveManifest.background.mode else options.mode
    val needsCover = mode == ThemeBackgroundMode.COVER_BLUR || mode == ThemeBackgroundMode.FLUID
    val resolvingCover = needsCover &&
        shown.request?.image == null && resolutionIssue == null && !coverSourceFailed
    Box(modifier.fillMaxSize().onGloballyPositioned { placed ->
        coordinates = placed
        val size = placed.size
        val origin = placed.positionInWindow()
        val measured = playbackSurfacePosition(size.width, size.height, origin.x, origin.y)
        if (measured != position) position = measured
    }) {
        WatchPlaybackBackground(shown, Modifier.matchParentSize().drawWithContent {
            if (visualMemory != null && !visualMemory.canDraw()) {
                drawWatchPlaybackBackground(base, readingMask)
                glass?.hide()
                return@drawWithContent
            }
            if (coverSourceFailed && needsCover) {
                visualMemory?.clearBackground()
                drawWatchPlaybackBackground(base, readingMask)
                glass?.noteBackground(base, readingMask, coordinates, glassSigma)
                return@drawWithContent
            }
            // Retired work still cancels; the same visual scope keeps only its already drawn pixels.
            val current = position == composedPosition && exact?.isPresented(shown, viewport) == true
            val previous = visualMemory?.backgroundFor(viewport)
            val retained = previous?.takeUnless { mode == ThemeBackgroundMode.CUSTOM_IMAGE &&
                options.mode != ThemeBackgroundMode.DEFAULT && it.request?.image != customKey }
            if (previous != null && retained == null) visualMemory?.clearBackground()
            if (current && shown.canReplaceBackground(resolvingCover)) {
                drawContent()
                glass?.noteBackground(shown, readingMask, coordinates, glassSigma)
                if (shown.issue == null) visualMemory?.noteBackground(shown) else visualMemory?.clearBackground()
            } else if (retained != null) {
                drawWatchPlaybackBackground(retained, readingMask)
                glass?.noteBackground(retained, readingMask, coordinates, glassSigma)
            } else if (shown === base || current) {
                drawContent()
                glass?.noteBackground(shown, readingMask, coordinates, glassSigma)
            } else {
                drawWatchPlaybackBackground(base, readingMask)
                glass?.noteBackground(base, readingMask, coordinates, glassSigma)
            }
        }, minimumReadingMask = readingMask, content = {})
        CompositionLocalProvider(LocalWatchGlassBackdrop provides glass) { content() }
    }
}

/** NO_IMAGE before cover resolution is a loading frame; the same result after resolution is terminal. */
internal fun PlaybackBackgroundDisplay.canReplaceBackground(resolvingCover: Boolean): Boolean =
    visible && frame != null && !loading && !resolvingCover

internal data class PlaybackSurfacePosition(val width: Int, val height: Int, val originX: Float, val originY: Float)

/** Subpixel layout noise must not retire the image owner for an unchanged physical viewport. */
internal fun playbackSurfacePosition(width: Int, height: Int, originX: Float, originY: Float): PlaybackSurfacePosition? {
    if (width <= 0 || height <= 0 || !originX.isFinite() || !originY.isFinite()) return null
    return PlaybackSurfacePosition(width, height, originX.roundToInt().toFloat(), originY.roundToInt().toFloat())
}

/** The parent supplies the unshrunk physical circle in window coordinates, independent of IME. */
internal fun playbackBackgroundViewport(
    widthPx: Int,
    heightPx: Int,
    originX: Float,
    originY: Float,
    actualRound: Boolean,
    physicalRoundClipInWindow: BackgroundRoundClip?,
): BackgroundViewport? {
    if (widthPx <= 0 || heightPx <= 0 || !originX.isFinite() || !originY.isFinite()) return null
    if (actualRound && physicalRoundClipInWindow == null) return null
    val local = physicalRoundClipInWindow?.takeIf { actualRound }?.let {
        val centerX = it.centerX - originX
        val centerY = it.centerY - originY
        if (!centerX.isFinite() || !centerY.isFinite()) return null
        BackgroundRoundClip(centerX, centerY, it.radius)
    }
    return BackgroundViewport(widthPx, heightPx, local)
}
