package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.LocaleList
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.rotary.RotaryScrollEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntime
import io.github.onlinemo.meloxwatch.ui.ProbePageSelectionSnapshot
import io.github.onlinemo.meloxwatch.ui.lyrics.LyricsDisplayOptions
import io.github.onlinemo.meloxwatch.ui.lyrics.lyricsViewportGeometry
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.BuildConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlin.math.abs

private data class WatchPagerPosition(val settled: Int, val current: Int, val scrolling: Boolean)

/** Match the caption's resolved face and shaping inputs; fallback glyphs remain native Paint work. */
internal fun watchHeroTextPaint(style: TextStyle, typeface: Typeface, density: Density, locales: LocaleList): TextPaint =
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = with(density) { style.fontSize.toPx() }
        textLocales = locales
        fontFeatureSettings = style.fontFeatureSettings
        style.textGeometricTransform?.let { textScaleX = it.scaleX; textSkewX = it.skewX }
        letterSpacing = when {
            style.letterSpacing.isSp -> with(density) { style.letterSpacing.toPx() } / (textSize * textScaleX)
            style.letterSpacing.isEm -> style.letterSpacing.value
            else -> 0f
        }
    }

/** Visible glyph ink and a fixed line baseline are measured once per caption/font/window change. */
internal fun watchHeroTextMeasurement(text: String, layout: TextLayoutResult, paint: TextPaint,
    pixelsPerDp: Float, lineHeight: Float, baselinePaint: TextPaint = paint): HeroTextMeasurement {
    val end = layout.getLineEnd(0, visibleEnd = true).coerceIn(0, text.length)
    val visible = text.substring(0, end) + if (layout.isLineEllipsized(0)) "\u2026" else ""
    val bounds = Rect()
    paint.getTextBounds(visible, 0, visible.length, bounds)
    val baseline = layout.firstBaseline / pixelsPerDp
    val metrics = baselinePaint.fontMetrics
    // The extra pixel covers offset rounding and antialiased edges, not paragraph leading.
    return HeroTextMeasurement(layout.size.height / pixelsPerDp, baseline,
        (lineHeight - (metrics.ascent + metrics.descent) / pixelsPerDp) / 2f,
        baseline + (bounds.top - 1f) / pixelsPerDp, baseline + (bounds.bottom + 1f) / pixelsPerDp)
}

/** Only a presented, settled route owns visual work; the operation lock only disables swiping. */
@Composable
internal fun WatchPlaybackPages(
    page: ProbePage,
    enabled: Boolean,
    onPage: (ProbePage) -> Unit,
    presented: Boolean = true,
    selected: Boolean = true,
    queueAfterLyrics: Boolean = false,
    onQueueDrawing: (Boolean) -> Unit = {},
    presentationOwner: Any? = null,
    bindPresentation: ((() -> ProbePageSelectionSnapshot) -> ProbePageRuntime.SelectionBinding?)? = null,
    onPresentationBound: (ProbePageRuntime.SelectionBinding) -> Unit = {},
    onPresentationRetired: (ProbePageRuntime.SelectionBinding) -> Unit = {},
    isExternalMotion: () -> Boolean = { false },
    onMotionStarted: () -> Unit = {},
    onMotionSettled: (ProbePage) -> Unit = {},
    content: @Composable (ProbePage, Boolean) -> Unit,
) {
    val pages = remember(queueAfterLyrics) {
        if (queueAfterLyrics) listOf(ProbePage.PLAYBACK, ProbePage.LYRICS, ProbePage.QUEUE)
        else listOf(ProbePage.QUEUE, ProbePage.PLAYBACK, ProbePage.LYRICS)
    }
    val currentPages by rememberUpdatedState(pages)
    val currentOnPage by rememberUpdatedState(onPage)
    val currentRoute by rememberUpdatedState(page)
    val currentPresented by rememberUpdatedState(presented && selected)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentExternalMotion by rememberUpdatedState(isExternalMotion)
    val currentMotionStarted by rememberUpdatedState(onMotionStarted)
    val currentMotionSettled by rememberUpdatedState(onMotionSettled)
    val currentBindPresentation by rememberUpdatedState(bindPresentation)
    val currentOnBound by rememberUpdatedState(onPresentationBound)
    val currentOnRetired by rememberUpdatedState(onPresentationRetired)
    val pageStates = rememberSaveableStateHolder()
    val pager = rememberPagerState(initialPage = pages.indexOf(page).coerceAtLeast(0), pageCount = { pages.size })
    var synchronizedRoute by remember(pages) { mutableStateOf<ProbePage?>(null) }
    var placedOrder by remember(pager) { mutableStateOf(pages) }
    var selectionBinding by remember(pager) { mutableStateOf<ProbePageRuntime.SelectionBinding?>(null) }
    if (!presented || page !in pages) {
        // Retain pager position, but remove observers, adjacent layouts and accessibility nodes.
        Box(Modifier.fillMaxSize().clearAndSetSemantics { })
        return
    }
    DisposableEffect(pager, presentationOwner, selected, pages) {
        val exact = if (selected) currentBindPresentation?.invoke {
            val currentIndex = pager.currentPage
            ProbePageSelectionSnapshot(
                route = pages.getOrNull(currentIndex) ?: ProbePage.HOME,
                current = currentIndex in pages.indices && currentPresented && currentPages == pages && placedOrder == pages &&
                    synchronizedRoute == currentRoute && pages.getOrNull(currentIndex) == currentRoute,
                settled = pager.settledPage == currentIndex,
                scrolling = pager.isScrollInProgress && (pager.currentPageOffsetFraction != 0f ||
                    pager.currentPage != pager.settledPage) || currentExternalMotion(),
            )
        } else null
        val retiredCallback = currentOnRetired
        selectionBinding = exact
        exact?.let(currentOnBound)
        // Resuming the same route must first synchronize the retained pager position.
        // A previous hidden window's settlement cannot publish another navigation.
        onDispose {
            exact?.close()
            if (selectionBinding === exact) selectionBinding = null
            exact?.let(retiredCallback)
            synchronizedRoute = null
        }
    }
    SideEffect {
        if (selected && placedOrder != pages) {
            // Dataset reordering keeps the route key and its saved scroll state. Reposition in
            // the next measure, before any old physical index can publish another route.
            currentMotionStarted()
            selectionBinding?.invalidate()
            pager.requestScrollToPage(pages.indexOf(page).coerceAtLeast(0))
            placedOrder = pages
        }
    }
    val motion = remember(pager, selectionBinding, pages) {
        WatchPagerMotionRetirement(selectionBinding,
            canSwipe = { currentPresented && currentEnabled && currentPages == pages && placedOrder == pages && !currentExternalMotion() },
            onMotionStarted = { currentMotionStarted() },
            onMotionFinished = {
                if (currentPages == pages && placedOrder == pages && !pager.isScrollInProgress && !currentExternalMotion()) {
                    pages.getOrNull(pager.settledPage)?.let(currentMotionSettled)
                }
            })
    }
    LaunchedEffect(page, pager, selectionBinding, selected, pages) {
        if (!selected) return@LaunchedEffect
        val exactSelection = selectionBinding
        val target = pages.indexOf(page)
        if (target < 0) return@LaunchedEffect
        try {
            if (pager.settledPage != target || pager.currentPage != target || pager.isScrollInProgress) {
                // This exact pager request retires memory before stopping/jumping the old motion.
                currentMotionStarted()
                exactSelection?.invalidate()
                // External navigation retires a gesture that started under the old route.
                // A later gesture may still interrupt the following programmatic scroll.
                pager.stopScroll(MutatePriority.PreventUserInput)
                pager.scrollToPage(target)
            }
        } finally {
            // A real user gesture can cancel a programmatic scroll. Its later settlement remains
            // navigable; a route/window replacement cannot acknowledge this abandoned request.
            if (currentCoroutineContext().isActive && currentPresented && currentRoute == page &&
                selectionBinding === exactSelection && currentPages == pages && placedOrder == pages) synchronizedRoute = page
        }
    }
    LaunchedEffect(pager, selectionBinding, selected, pages) {
        if (!selected) return@LaunchedEffect
        val exactSelection = selectionBinding
        snapshotFlow { synchronizedRoute to WatchPagerPosition(pager.settledPage, pager.currentPage, pager.isScrollInProgress || currentExternalMotion()) }
            .distinctUntilChanged().collect { (acknowledgedRoute, position) ->
                // Read actual state again; a queued observation cannot restore an old epoch.
                exactSelection?.refresh()
                motion.recheckIdle(pager.isScrollInProgress)
                // A queued observation may predate external navigation. Recheck current intent
                // and actual pager state before publishing a route, rather than undo that request.
                if (!currentPresented || currentExternalMotion() || currentPages != pages || placedOrder != pages || currentRoute !in pages || acknowledgedRoute != synchronizedRoute ||
                    synchronizedRoute != currentRoute ||
                    position.scrolling || position.current != position.settled ||
                    pager.isScrollInProgress || pager.currentPage != position.current || pager.settledPage != position.settled) {
                    return@collect
                }
                val settled = pages.getOrNull(position.settled) ?: return@collect
                currentMotionSettled(settled)
                if (settled != currentRoute) currentOnPage(settled)
            }
    }
    val currentQueueDrawing by rememberUpdatedState(onQueueDrawing)
    LaunchedEffect(pager, selectionBinding, selected, pages) {
        if (!selected) return@LaunchedEffect
        try {
            snapshotFlow {
                currentPresented && currentPages == pages && placedOrder == pages && !currentExternalMotion() && pager.isScrollInProgress &&
                    abs(pages.indexOf(ProbePage.QUEUE) - pager.currentPage - pager.currentPageOffsetFraction) < 1f
            }.distinctUntilChanged().collect { currentQueueDrawing(it) }
        } finally { currentQueueDrawing(false) }
    }
    HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().nestedScroll(motion), userScrollEnabled = selected && enabled && !currentExternalMotion(),
        beyondViewportPageCount = 0, key = { pages[it] }) { index ->
        val current = pages[index]
        val moving = pager.isScrollInProgress && (pager.currentPageOffsetFraction != 0f || pager.currentPage != pager.settledPage)
        val active = presented && selected && current == page && pager.settledPage == index && pager.currentPage == index &&
            !moving && !currentExternalMotion()
        val drawing = presented && !currentExternalMotion() &&
            abs(index - pager.currentPage - pager.currentPageOffsetFraction) < 1f
        // The selected input host survives its own edge claim. Its owners are inactive while
        // the parent replays the pinned graph, so this declares no additional reads or ticks.
        if (drawing || current == page && currentExternalMotion()) {
            // Conditional drawing can retire a child before its pager key moves. Preserve only
            // its saveable UI values under the semantic route; hidden owners remain disposed.
            pageStates.SaveableStateProvider(current.name) {
                val glassMotion = remember(pager, index) {
                    { index - pager.currentPage - pager.currentPageOffsetFraction }
                }
                CompositionLocalProvider(LocalWatchPlaybackDrawing provides
                    (LocalWatchPlaybackDrawing.current || !active),
                    LocalWatchGlassMotion provides glassMotion) { content(current, active) }
            }
        } else Box(Modifier.fillMaxSize().clearAndSetSemantics { })
    }
}

/** The first horizontal input retires before pager offset consumption; it consumes no gesture. */
private class WatchPagerMotionRetirement(
    private val exact: ProbePageRuntime.SelectionBinding?,
    private val canSwipe: () -> Boolean,
    private val onMotionStarted: () -> Unit,
    private val onMotionFinished: () -> Unit,
) : NestedScrollConnection {
    private var retiringMotion = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.x.isFinite() && available.x != 0f) beginMotion()
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (available.x.isFinite() && available.x != 0f) beginMotion()
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        retiringMotion = false
        onMotionFinished()
        exact?.refresh()
        return Velocity.Zero
    }

    fun recheckIdle(actualScrolling: Boolean) {
        if (!actualScrolling) retiringMotion = false
    }

    private fun beginMotion() {
        if (retiringMotion || !canSwipe()) return
        retiringMotion = true
        onMotionStarted()
        exact?.invalidate()
    }
}

/**
 * Compact geometry reserves measured glyphs and independent targets before cover art. The
 * scrolling fallback preserves full controls and text; only decorative dp spacing is scaled.
 * Root places the transparent page above the same validated, lifecycle-owned background.
 */
@Composable
internal fun WatchNowPlayingPage(
    screenShape: ScreenShape,
    title: String,
    artist: String?,
    menuLabel: String,
    onMenu: () -> Unit,
    volumeLabel: String,
    onVolume: () -> Unit,
    artwork: @Composable (Dp) -> Unit,
    transport: @Composable (Dp, Boolean, HeroTransport?) -> Unit,
    visible: Boolean = true,
    isPresentedNow: () -> Boolean = { visible },
    onInputFocus: (Boolean, Boolean) -> Unit = { _, _ -> },
    onListPriority: (Boolean) -> Unit = {},
    onRotaryPlayback: (RotaryScrollEvent) -> Boolean = { false },
    scrollRequest: String? = null,
    isScrollRequestCurrent: (String) -> Boolean = { false },
    progressFraction: Double? = null,
    volumeControlsLabel: String = volumeLabel,
    onVolumeControls: () -> Unit = onVolume,
    volumeMode: Boolean = false,
    volumeFraction: Double? = null,
    statusText: String? = null,
    showVolumeButton: Boolean = true,
    hasCrown: Boolean = true,
    volumeRail: @Composable (Modifier, Dp, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
    physicalCircle: BackgroundRoundClip? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val listState = rememberLazyListState()
    var appliedScrollRequest by rememberSaveable { mutableStateOf<String?>(null) }
    if (!visible && !LocalWatchPlaybackDrawing.current) {
        // Keep scroll position, not text measurement, image content, focus or progress observers.
        Box(Modifier.fillMaxSize().clearAndSetSemantics { })
        return
    }
    // The exact accepted request may override the old key once; ordinary returns keep their position.
    SideEffect {
        val request = scrollRequest
        if (visible && request != null && request != appliedScrollRequest && isScrollRequestCurrent(request)) {
            listState.requestScrollToItem(0)
            appliedScrollRequest = request
        }
    }
    val colors = LocalWatchThemeColors.current
    val appearance = LocalWatchAppearance.current
    val fonts = LocalWatchThemeFonts.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val windowSize = LocalWindowInfo.current.containerSize
    val drawingInsets = WindowInsets.safeDrawing.union(WindowInsets.ime).asPaddingValues()
    val windowWidth = with(density) { windowSize.width.toDp().value }
    val windowHeight = with(density) { windowSize.height.toDp().value }
    val leftInset = drawingInsets.calculateLeftPadding(layoutDirection).value
    val topInset = drawingInsets.calculateTopPadding().value
    val round = protectsPhysicalRoundBounds(screenShape, configuration.isScreenRound)
    val displayTitle = compactPlaybackTitle(title, appearance.compactPlaybackTitle)
    val displayedArtist = artist?.let { statusText ?: it }
    val statusActive = artist != null && statusText != null
    val titleStyle = TextStyle(color = colors.text, fontSize = 15.5.sp, lineHeight = 19.5.sp,
        fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None)
    val artistStyle = TextStyle(color = colors.secondary,
        fontSize = if (round) 14.sp else 14.5.sp, lineHeight = 17.sp,
        fontFamily = fonts.translationFamily, fontWeight = fonts.translationWeight,
        platformStyle = PlatformTextStyle(includeFontPadding = false), fontSynthesis = FontSynthesis.None)
    val statusStyle = artistStyle.copy(color = colors.text, fontFamily = fonts.originalFamily,
        fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val displayedArtistStyle = if (statusActive) statusStyle else artistStyle
    val fontResolver = LocalFontFamilyResolver.current
    val resolvedTitleTypeface by fontResolver.resolve(fonts.originalFamily, fonts.originalWeight,
        FontStyle.Normal, FontSynthesis.None)
    val resolvedArtistTypeface by fontResolver.resolve(fonts.translationFamily, fonts.translationWeight,
        FontStyle.Normal, FontSynthesis.None)
    val titleTypeface = resolvedTitleTypeface as Typeface
    val artistTypeface = resolvedArtistTypeface as Typeface
    val localeTags = androidx.compose.ui.text.intl.LocaleList.current.joinToString(",") { it.toLanguageTag() }
    val textLocales = remember(localeTags) { LocaleList.forLanguageTags(localeTags) }
    val titlePaint = remember(titleStyle, titleTypeface, density, textLocales) {
        watchHeroTextPaint(titleStyle, titleTypeface, density, textLocales)
    }
    val artistPaint = remember(artistStyle, artistTypeface, density, textLocales) {
        watchHeroTextPaint(artistStyle, artistTypeface, density, textLocales)
    }
    val captionHorizontal = watchSpacing(4.dp)
    val captionVertical = watchSpacing(2.dp)
    val captionShape = RoundedCornerShape(watchSpacing(4.dp))
    val measurer = rememberTextMeasurer()
    // Include opaque caption padding in the actual measured reservation. sp/fontScale stay intact.
    val titleHeight = with(density) {
        measurer.measure(AnnotatedString(displayTitle), style = titleStyle, maxLines = 1,
            overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = windowSize.width.coerceAtLeast(1)))
            .size.height.toDp().value
    }
    // Temporary volume/progress text occupies the existing subtitle line. Its localized text and
    // alternate weight must not select a different player layout before or during volume mode.
    val artistHeight = if (artist != null || statusActive) with(density) {
        measurer.measure(AnnotatedString(artist ?: "00:00"), style = artistStyle, maxLines = 1,
            overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = windowSize.width.coerceAtLeast(1)))
            .size.height.toDp().value
    } else null
    val scrollRotary = rememberWatchRotaryScroll(listState, visible)
    val currentPriorityCallback by rememberUpdatedState(onListPriority)
    val gap = watchSpacing(10.dp)
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        contentAlignment = AbsoluteAlignment.TopLeft) {
        if (!maxWidth.value.isFinite() || !maxHeight.value.isFinite() || maxWidth.value <= 0f || maxHeight.value <= 0f) {
            return@BoxWithConstraints
        }
        val margins = watchPageMargins(maxWidth.value, maxHeight.value,
            appearance.horizontalMarginDp.toFloat(), appearance.verticalMarginDp.toFloat())
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = margins.horizontalDp.dp,
            vertical = margins.verticalDp.dp), contentAlignment = AbsoluteAlignment.TopLeft) {
            val titleConstraints = Constraints(maxWidth = with(density) {
                (maxWidth - if (round) 60.dp else 24.dp).roundToPx().coerceAtLeast(1)
            })
            val artistConstraints = Constraints(maxWidth = with(density) {
                (maxWidth - if (round) 76.dp else 24.dp).roundToPx().coerceAtLeast(1)
            })
            val titleMeasurement = remember(measurer, displayTitle, titleStyle, titlePaint, density, titleConstraints) {
                val layout = measurer.measure(AnnotatedString(displayTitle), titleStyle, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, constraints = titleConstraints)
                watchHeroTextMeasurement(displayTitle, layout, titlePaint, density.density, 19.5f)
            }
            // Temporary volume/seek text paints into this slot; only the original artist shapes hero geometry.
            val artistMeasurement = if (artist != null) remember(measurer, artist,
                artistStyle, artistPaint, density, artistConstraints) {
                val layout = measurer.measure(AnnotatedString(artist), artistStyle, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, constraints = artistConstraints)
                watchHeroTextMeasurement(artist, layout, artistPaint, density.density, 17f)
            } else null
            val reference = referenceNowPlayingGeometry(maxWidth.value, maxHeight.value, windowWidth, windowHeight,
                leftInset + margins.horizontalDp, topInset + margins.verticalDp, round, titleMeasurement.height, artistMeasurement?.height,
                spacingScale = appearance.scale, fontScale = density.fontScale,
                titleMeasurement = titleMeasurement, artistMeasurement = artistMeasurement)
            val geometry = reference ?: nowPlayingGeometry(maxWidth.value, maxHeight.value, windowWidth, windowHeight,
                leftInset + margins.horizontalDp, topInset + margins.verticalDp, round, titleHeight, artistHeight,
                spacingScale = appearance.scale)
            val referenceRailHeight = reference?.let { fixed ->
                val room = fixed.referenceTransport?.next?.top?.let { it - fixed.menuTop - 4f } ?: 48f
                minOf(if (round) 140f else 125f, room).coerceAtLeast(48f).dp
            } ?: 48.dp
            val referenceRailFrame = remember(referenceRailHeight, round) { watchVolumeRailGeometry(referenceRailHeight, round) }
            val volumeScrollFallback = reference != null && !referenceRailFrame.hasSlider
            if (BuildConfig.DEBUG && (visible || LocalWatchPlaybackDrawing.current)) {
                val lastLayout = remember { arrayOfNulls<String>(1) }
                val sample = "reference=${reference != null} round=$round presented=$visible viewport=${maxWidth.value},${maxHeight.value}" +
                    " window=$windowWidth,$windowHeight inset=$leftInset,$topInset" +
                    " margin=${margins.horizontalDp},${margins.verticalDp}" +
                    " text=$titleHeight,${artistHeight ?: 0f} scale=${appearance.scale}"
                SideEffect {
                    // A single anonymous sample per geometry change; no text, resource identifiers or UI clock.
                    if (lastLayout[0] != sample) {
                        lastLayout[0] = sample
                        android.util.Log.d("MeloXWatchLayout", sample)
                    }
                }
            }
            // Reuse the existing fixed central reading band for scrolling metadata/actions. Insets
            // and app margins translate its origin; they do not replace the physical circle.
            val reading = lyricsViewportGeometry(maxWidth.value, maxHeight.value, windowWidth, windowHeight,
                leftInset + margins.horizontalDp, topInset + margins.verticalDp, round, toolbarControls = 0,
                options = LyricsDisplayOptions(), spacingScale = appearance.scale)
            val desiredWidth = if (round) maxWidth.value * 0.78f else maxWidth.value - watchSpacing(24.dp).value
            val contentWidth = maxOf(minOf(48f, maxWidth.value),
                minOf(desiredWidth, reading?.lineWidthDp ?: maxWidth.value)).coerceAtMost(maxWidth.value)
            val contentLeft = ((reading?.lineLeftDp ?: 0f) +
                ((reading?.lineWidthDp ?: maxWidth.value) - contentWidth) / 2f).coerceIn(0f, maxWidth.value - contentWidth)
            val scrollingArtworkEdge = minOf(contentWidth.dp, maxHeight, watchSpacing(82.dp))
            val before = ((reading?.beforePaddingDp ?: maxHeight.value / 2f) - 24f).coerceAtLeast(0f).dp
            val after = (reading?.afterPaddingDp ?: maxHeight.value / 2f).coerceAtLeast(0f).dp + watchSpacing(12.dp)
            val detailsPadding = watchSpacing(8.dp)
            val detailsHorizontal = minOf(detailsPadding, ((contentWidth - minOf(48f, contentWidth)) / 2f).dp)
            val listHasPriority by remember(listState, geometry != null) {
                derivedStateOf {
                    geometry == null || listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0
                }
            }
            LaunchedEffect(listState, geometry != null, visible) {
                if (!visible) return@LaunchedEffect
                snapshotFlow { geometry == null || listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0 }
                    .distinctUntilChanged().collect { currentPriorityCallback(it) }
            }
            // This playback scope contains buttons/sliders and no editable text. Child focus
            // keeps page rotary ownership; a rejected playback intent must not move the list.
            val pageWidth = maxWidth
            val pageHeight = maxHeight
            Box(Modifier.fillMaxSize().watchRotaryInput(visible, "playback", onInputFocus,
                nonTextPlayback = true) { event ->
                if (!isPresentedNow()) false
                else if (listHasPriority) scrollRotary(event) else onRotaryPlayback(event)
            }) {
                LazyColumn(Modifier.fillMaxSize().watchToastBackdropChanges().watchIdleBodyDraw(visible), state = listState,
                    contentPadding = PaddingValues(top = if (geometry == null) before else 0.dp,
                        bottom = if (reference != null) 0.dp else after),
                    verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = AbsoluteAlignment.Left) {
                    item(key = "playback:hero") {
                        if (geometry != null) {
                            Box(Modifier.fillMaxWidth().height(pageHeight), contentAlignment = AbsoluteAlignment.TopLeft) {
                                WatchPlaybackProgressTrace(progressFraction, round, geometry, physicalCircle,
                                    windowWidth, windowHeight, leftInset + margins.horizontalDp, topInset + margins.verticalDp,
                                    volumeMode = hasCrown && volumeMode, volumeFraction = volumeFraction)
                                if (reference == null) WatchCircleButton(menuLabel, WatchGlyph.QUEUE,
                                    modifier = Modifier.absoluteOffset(geometry.menuLeft.dp, geometry.menuTop.dp), onClick = onMenu)
                                geometry.artwork?.let { cover ->
                                    Box(Modifier.absoluteOffset((geometry.centerX - cover.size / 2f).dp, cover.top.dp)
                                        .width(cover.size.dp).height(cover.size.dp)) { artwork(cover.size.dp) }
                                }
                                BasicText(displayTitle,
                                    Modifier.absoluteOffset((geometry.centerX - geometry.title.width / 2f).dp, geometry.title.top.dp)
                                        .width(geometry.title.width.dp).then(if (reference == null) Modifier.clip(captionShape)
                                            .background(colors.surface) else Modifier),
                                    style = titleStyle.copy(textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                geometry.artist?.let { slot ->
                                    BasicText(displayedArtist.orEmpty(),
                                        Modifier.absoluteOffset((geometry.centerX - slot.width / 2f).dp, slot.top.dp)
                                            .width(slot.width.dp).then(if (reference == null) Modifier.clip(captionShape)
                                                .background(colors.surface) else Modifier)
                                            .then(if (statusActive) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                                        style = displayedArtistStyle.copy(textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (reference != null) Box(Modifier.fillMaxSize()) {
                                    transport(geometry.centerSize.dp, true, geometry.referenceTransport)
                                } else Box(Modifier.absoluteOffset((geometry.centerX - geometry.transportWidth / 2f).dp, geometry.transportTop.dp)
                                    .width(geometry.transportWidth.dp)) { transport(geometry.centerSize.dp, true, null) }
                            }
                        } else {
                            Column(Modifier.absoluteOffset(x = contentLeft.dp).width(contentWidth.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(gap)) {
                                val topLabel = stringResource(R.string.watch_scroll_to_top)
                                WatchScrollingHeader(null, menuLabel, WatchGlyph.QUEUE, onMenu,
                                    clockDescription = { "$it, $topLabel" }, onScrollToTop = { if (isPresentedNow()) listState.requestScrollToItem(0) },
                                    visible = visible)
                                WatchNavigationRow(volumeLabel, WatchGlyph.VOLUME, onClick = onVolume)
                                transport(maxOf(48.dp, watchSpacing(56.dp)), false, null)
                                BasicText(displayTitle, Modifier.fillMaxWidth().clip(captionShape).background(colors.surface)
                                    .padding(horizontal = captionHorizontal, vertical = captionVertical),
                                    style = titleStyle.copy(textAlign = TextAlign.Center))
                                if (displayedArtist != null) BasicText(displayedArtist, Modifier.fillMaxWidth().clip(captionShape).background(colors.surface)
                                    .padding(horizontal = captionHorizontal, vertical = captionVertical)
                                    .then(if (statusActive) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                                    style = displayedArtistStyle.copy(textAlign = TextAlign.Center))
                                volumeRail(Modifier.align(Alignment.CenterHorizontally), 125.dp, false, false)
                            }
                        }
                    }
                    if (geometry?.artwork == null) item(key = "playback:artwork") {
                        val coverVisible by remember(listState) {
                            derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == "playback:artwork" } }
                        }
                        // A fixed-size lane keeps the placeholder stable; lazy prefetch owns no image work.
                        Box(Modifier.absoluteOffset(x = contentLeft.dp).width(contentWidth.dp).height(scrollingArtworkEdge),
                            contentAlignment = Alignment.Center) {
                            if (coverVisible) artwork(scrollingArtworkEdge)
                        }
                    }
                    if (reference == null || volumeScrollFallback) item(key = "playback:details-and-actions") {
                        Column(Modifier.absoluteOffset(x = contentLeft.dp).width(contentWidth.dp)
                            .padding(horizontal = detailsHorizontal, vertical = detailsPadding),
                            verticalArrangement = Arrangement.spacedBy(gap)) {
                            if (reference == null) content()
                            if (reference != null || geometry != null)
                                volumeRail(Modifier.align(Alignment.CenterHorizontally), 125.dp, false, true)
                        }
                    }
                }
                if (reference != null) {
                    val topLabel = stringResource(R.string.watch_scroll_to_top)
                    WatchReferenceHeader(null, round, visible, menuLabel, leftGlyph = WatchGlyph.QUEUE,
                        onLeft = onMenu, clockDescription = { "$it, $topLabel" },
                        onScrollToTop = { if (isPresentedNow()) listState.requestScrollToItem(0) },
                        centeredClock = showVolumeButton || volumeMode)
                    // Both shapes retain the original volume-button origin; only the capsule extends down.
                    volumeRail(
                        Modifier.absoluteOffset((pageWidth.value - reference.menuLeft - 48f).dp, reference.menuTop.dp),
                        referenceRailHeight, round, true)
                }
            }
        }
    }
}

/** Snapshot decoration only: the existing 48dp progress control owns every seek intent. */
@Composable
private fun WatchPlaybackProgressTrace(
    value: Double?,
    round: Boolean,
    geometry: NowPlayingGeometry,
    physicalCircle: BackgroundRoundClip?,
    windowWidth: Float,
    windowHeight: Float,
    leftInset: Float,
    topInset: Float,
    volumeMode: Boolean = false,
    volumeFraction: Double? = null,
) {
    // 无表冠在独立音量轨调整音量，歌曲进度保持原值；有表冠保留既有模式反馈。
    val volumeShown = round && volumeMode
    val fraction = (if (volumeShown) volumeFraction else value)?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: return
    if (!round && geometry.artwork == null) return
    val colors = LocalWatchThemeColors.current
    var originInWindow by remember { mutableStateOf<Offset?>(null) }
    Canvas(Modifier.fillMaxSize().watchToastBackdropChanges().clearAndSetSemantics { }
        .onGloballyPositioned { coordinates ->
            val origin = coordinates.positionInWindow()
            if (origin != originInWindow) originInWindow = origin
        }) {
        val stroke = (if (volumeShown) 3.5.dp else 2.dp).toPx()
        val foreground = if (volumeShown) watchVolumeAccent(colors.accent, colors.text, colors.background) else colors.text
        val outline = Stroke(stroke, cap = StrokeCap.Round)
        if (round) {
            // 真实圆心使用窗口坐标；IME与应用边距仅平移原点，不生成新的小圆。
            val origin = originInWindow
            val center = if (physicalCircle != null) {
                if (origin == null) return@Canvas
                Offset(physicalCircle.centerX - origin.x, physicalCircle.centerY - origin.y)
            } else Offset((windowWidth / 2f - leftInset).dp.toPx(), (windowHeight / 2f - topInset).dp.toPx())
            val radius = (physicalCircle?.radius ?: (minOf(windowWidth, windowHeight) / 2f).dp.toPx()) - 4.dp.toPx()
            if (!radius.isFinite() || radius <= stroke || !center.x.isFinite() || !center.y.isFinite()) return@Canvas
            val topLeft = Offset(center.x - radius, center.y - radius)
            val bounds = Size(radius * 2f, radius * 2f)
            drawArc(colors.background, -90f, 360f, false, topLeft, bounds, style = Stroke(stroke * 2f))
            drawArc(colors.text.copy(alpha = 0.2f), -90f, 360f, false, topLeft, bounds, style = outline)
            if (fraction > 0.0) drawArc(foreground, -90f, (360.0 * fraction).toFloat(), false,
                topLeft, bounds, style = outline)
        } else {
            val cover = geometry.artwork ?: return@Canvas
            val edge = 4.dp.toPx()
            val centerX = geometry.centerX.dp.toPx()
            val half = cover.size.dp.toPx() / 2f + edge
            val left = centerX - half
            val right = centerX + half
            val top = cover.top.dp.toPx() - edge
            val bottom = top + half * 2f
            val corner = minOf(10.dp.toPx(), half)
            val path = Path().apply {
                moveTo(centerX, top); lineTo(right - corner, top)
                quadraticTo(right, top, right, top + corner); lineTo(right, bottom - corner)
                quadraticTo(right, bottom, right - corner, bottom); lineTo(left + corner, bottom)
                quadraticTo(left, bottom, left, bottom - corner); lineTo(left, top + corner)
                quadraticTo(left, top, left + corner, top); lineTo(centerX, top); close()
            }
            drawPath(path, colors.background, style = Stroke(stroke * 2f))
            drawPath(path, colors.text.copy(alpha = 0.2f), style = outline)
            if (fraction > 0.0) {
                val measure = PathMeasure().apply { setPath(path, true) }
                val filled = Path()
                if (measure.getSegment(0f, measure.length * fraction.toFloat(), filled, true)) {
                    drawPath(filled, colors.text, style = outline)
                }
            }
        }
    }
}
