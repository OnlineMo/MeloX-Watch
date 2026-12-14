package io.github.onlinemo.meloxwatch.ui

import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropFailure
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLease
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLimits
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** 正常帧只登记一个提供者；claim 在页面退休前 pin 最后成功呈现的资源。 */
internal interface ProbeEdgeBackRecordedProvider {
    fun pin(): ProbeEdgeBackRecordedHold?
}

internal interface ProbeEdgeBackRecordedHold : AutoCloseable {
    val valid: Boolean
    fun releaseUnadmitted()
    fun retainAfterParentClearFailure()
}

/** A drawing resource belongs to the existing Visit; it does not own navigation or busy state. */
internal interface ProbeEdgeBackSurfaceLease : AutoCloseable {
    val valid: Boolean
    fun matches(scope: ProbeEdgeBackScope, selection: ProbePageRuntime.SelectionBinding,
        geometry: WatchEdgeBackGeometry?): Boolean
}

/** One current native display list keeps drawing while its page's observers and controls retire. */
@MainThread
internal class ProbeEdgeBackDrawing(
    private var layer: GraphicsLayer?,
    private val readScope: () -> ProbeEdgeBackScope?,
    private val isDrawingOnly: () -> Boolean = { false },
) : AutoCloseable {
    internal class Frame(val scope: ProbeEdgeBackScope, val selection: ProbePageRuntime.SelectionBinding,
        val geometry: WatchEdgeBackGeometry, val density: Density, val layoutDirection: LayoutDirection,
        val size: IntSize) {
        var reRecordRejected = false
        var provider: ProbeEdgeBackRecordedProvider? = null
        var playbackProvider: ProbeEdgeBackRecordedProvider? = null
        val artwork = ArrayList<ArtworkLease>()
    }
    private var frame: Frame? = null
    private var recording: Frame? = null
    private var presented: ProbePageRuntime.PageBinding? = null
    private var claimed: Lease? = null
    private var copyingPreview = false
    private var clearAfterPreview = false
    private var closed = false
    private var releaseOwnedLayer: ((GraphicsLayer) -> Unit)? = null
    private var quarantinedLayer: GraphicsLayer? = null

    fun ownsLayer(release: (GraphicsLayer) -> Unit): ProbeEdgeBackDrawing = apply { releaseOwnedLayer = release }

    /** Only a genuinely presented page can record or transfer its last normal drawing. */
    fun notePresented(page: ProbePageRuntime.PageBinding?) { presented = page }

    fun noteProviderForRecording(provider: ProbeEdgeBackRecordedProvider) {
        val exact = recording ?: return
        if (frame !== exact || claimed != null || exact.reRecordRejected) return
        if (exact.provider == null || exact.provider === provider) exact.provider = provider
        else exact.reRecordRejected = true
    }

    /** The fixed second slot belongs to the whole playback surface, not an adjacent pager page. */
    fun notePlaybackProviderForRecording(provider: ProbeEdgeBackRecordedProvider) {
        val exact = recording ?: return
        if (frame !== exact || claimed != null || exact.reRecordRejected) return
        if (exact.playbackProvider == null || exact.playbackProvider === provider) exact.playbackProvider = provider
        else exact.reRecordRejected = true
    }

    /** Only an actual image draw records a reference; retaining waits for synchronous claim. */
    fun noteArtworkForRecording(lease: ArtworkLease) {
        val exact = recording ?: return
        if (frame !== exact || claimed != null || exact.reRecordRejected || exact.artwork.any { it === lease }) return
        if (exact.artwork.size >= ArtworkLimits.LIVE_LEASES || lease.bitmap.isRecycled) {
            exact.reRecordRejected = true
        } else exact.artwork += lease
    }

    fun claim(selection: ProbePageRuntime.SelectionBinding, geometry: WatchEdgeBackGeometry,
        eligible: () -> Boolean): Lease? {
        val captured = frame ?: return null
        val actual = readScope() ?: return null
        if (claimed != null || layer?.isReleased != false || captured.reRecordRejected || !eligible() ||
            presented?.visibleNow != true || presented?.selection !== selection ||
            captured.selection !== selection || captured.geometry != geometry || !captured.scope.matches(actual) ||
            !selection.selectedNow(actual.route)) return null
        if (actual.route.isPlaybackPager() && captured.playbackProvider == null) return null
        val pinned = pinRecordedProviders(captured.provider, captured.playbackProvider, captured.artwork)
        if (pinned == null && (captured.provider != null || captured.playbackProvider != null || captured.artwork.isNotEmpty())) return null
        return Lease(captured, eligible, pinned).also { claimed = it }
    }

    /** Copy once while the real parent remains visible, before navigation can retire its graph. */
    suspend fun capturePreview(): ImageBitmap? {
        val captured = frame ?: return null
        val actual = readScope() ?: return null
        val exactLayer = layer ?: return null
        if (closed || copyingPreview || claimed != null || exactLayer.isReleased || captured.reRecordRejected ||
            presented?.visibleNow != true || !captured.scope.matches(actual) ||
            !captured.selection.selectedNow(actual.route) ||
            captured.size.width !in 1..ProbeBackPreviewCache.MAX_SIDE ||
            captured.size.height !in 1..ProbeBackPreviewCache.MAX_SIDE ||
            captured.size.width.toLong() * captured.size.height > ProbeBackPreviewCache.MAX_PIXELS) return null
        val held = pinRecordedProviders(captured.provider, captured.playbackProvider, captured.artwork)
        if (held == null && (captured.provider != null || captured.playbackProvider != null || captured.artwork.isNotEmpty())) return null
        copyingPreview = true
        try {
            // Cancellation cannot release native dependencies before the platform copy has returned.
            val bitmap = withContext(NonCancellable) { exactLayer.toImageBitmap() }
            val now = readScope()
            return bitmap.takeIf { frame === captured && layer === exactLayer && !exactLayer.isReleased &&
                !captured.reRecordRejected && held?.valid != false && presented?.visibleNow == true &&
                now != null && captured.scope.matches(now) && captured.selection.selectedNow(now.route) }
        } finally {
            copyingPreview = false
            val retiring = clearAfterPreview
            clearAfterPreview = false
            try {
                if (retiring) clear() else held?.releaseUnadmitted()
                if (closed) releaseLayer()
            } finally { held?.close() }
        }
    }

    inner class Lease internal constructor(private val captured: Frame,
        private val eligible: () -> Boolean,
        private var pinned: ProbeEdgeBackRecordedHold?) : ProbeEdgeBackSurfaceLease {
        override val valid: Boolean get() {
            val actual = readScope() ?: return false
            return claimed === this && frame === captured && layer?.isReleased == false &&
                !captured.reRecordRejected && pinned?.valid != false && captured.selection.isCurrent && captured.scope.matches(actual) && eligible()
        }
        override fun matches(scope: ProbeEdgeBackScope, selection: ProbePageRuntime.SelectionBinding,
            geometry: WatchEdgeBackGeometry?): Boolean = valid && captured.scope.matches(scope) &&
                captured.selection === selection && captured.geometry == geometry

        /** Admission rejection keeps the untouched normal drawing available to its visible page. */
        fun releaseUnadmitted() {
            if (claimed === this) {
                val actual = readScope()
                if (actual == null || frame !== captured || !captured.scope.matches(actual) ||
                    presented?.visibleNow != true || !captured.selection.selectedNow(actual.route)) {
                    clear()
                    return
                }
                try { pinned?.releaseUnadmitted() } catch (failure: Throwable) {
                    try { clear() } catch (closing: Throwable) { failure.addSuppressed(closing) }
                    throw failure
                }
                claimed = null
                releasePinned()
            }
        }

        internal fun releasePinned() { val exact = pinned; pinned = null; exact?.close() }
        internal fun retainFailedPin() {
            val exact = pinned; pinned = null
            if (exact == null) WatchHeaderBackdropFailure.retain(null)
            else exact.retainAfterParentClearFailure()
        }

        override fun close() { if (claimed === this) clear() }
    }

    fun draw(scope: ContentDrawScope, selection: ProbePageRuntime.SelectionBinding?,
        geometry: WatchEdgeBackGeometry?, holding: Boolean, offsetPx: Float,
        onLost: (ProbeEdgeBackSurfaceLease) -> Unit) {
        val exactLayer = layer
        val hardware = scope.drawContext.canvas.nativeCanvas.isHardwareAccelerated
        if (holding) {
            val lease = claimed
            if (lease == null) {
                val actual = readScope()
                if (actual != null && selection?.selectedNow(actual.route) == true) scope.drawContent()
                return
            }
            if (exactLayer == null || !hardware || !offsetPx.isFinite() || !lease.valid) {
                val original = frame
                onLost(lease)
                val actual = readScope()
                // Only cancellation restored this same route; a replacement or hidden Window cannot draw.
                if (!isDrawingOnly() && actual != null && original?.scope?.matches(actual) == true &&
                    selection?.selectedNow(actual.route) == true) scope.drawContent()
                return
            }
            exactLayer.translationX = offsetPx
            with(scope) { drawLayer(exactLayer) }
            // Native re-recording has returned before cancellation clears its dependencies.
            if (!lease.valid) onLost(lease)
            return
        }
        val actual = readScope()
        val ready = presented
        val size = scope.size
        if (exactLayer == null || exactLayer.isReleased || !hardware || geometry == null || !geometry.isValid ||
            actual == null || selection == null || !selection.selectedNow(actual.route) || ready == null || !ready.visibleNow ||
            ready.selection !== selection || geometry.widthPx != size.width.toDouble() ||
            geometry.heightPx != size.height.toDouble()) {
            clear()
            scope.drawContent()
            return
        }
        val captured = Frame(actual, selection, geometry, Density(scope.density, scope.fontScale),
            scope.layoutDirection, IntSize(size.width.toInt(), size.height.toInt()))
        frame = captured
        recording = captured
        var failed = false
        try {
            exactLayer.translationX = 0f
            with(scope) {
                // DrawScope's overload retargets the canvas and preserves the current draw node.
                exactLayer.record(size = captured.size) {
                    val now = readScope()
                    val exactClaim = claimed
                    val retained = exactClaim != null && isDrawingOnly() &&
                        exactClaim.matches(captured.scope, selection, captured.geometry)
                    if (frame === captured && now != null && captured.scope.matches(now) &&
                        (retained || exactClaim == null && ready.visibleNow && selection.selectedNow(now.route))) {
                        // HWUI can re-record the original draw-only tree after its Page work retires.
                        // The exact held surface still validates source, Window, selection and pinned resources.
                        val previousRecording = recording
                        recording = captured
                        try { scope.drawContent() }
                        finally { if (recording === captured) recording = previousRecording }
                    } else if (frame === captured) {
                        // An unmatched or retired display list cannot traverse replacement UI.
                        captured.reRecordRejected = true
                    }
                }
            }
        } catch (_: RuntimeException) {
            failed = true
        } finally {
            recording = null
        }
        if (failed || captured.reRecordRejected) {
            clear()
            val now = readScope()
            if (ready.visibleNow && now != null && captured.scope.matches(now) && selection.selectedNow(now.route)) {
                scope.drawContent()
            }
            return
        }
        with(scope) { drawLayer(exactLayer) }
        if (captured.reRecordRejected) {
            clear()
            val now = readScope()
            if (ready.visibleNow && now != null && captured.scope.matches(now) && selection.selectedNow(now.route)) {
                scope.drawContent()
            }
        }
    }

    private fun clear() {
        if (copyingPreview) {
            presented = null
            clearAfterPreview = true
            return
        }
        val captured = frame
        val exactClaim = claimed
        frame = null
        recording = null
        presented = null
        claimed = null
        val exactLayer = layer ?: run {
            exactClaim?.retainFailedPin()
            return
        }
        var cleared = captured == null || exactLayer.isReleased
        if (captured != null && !exactLayer.isReleased) {
            try {
                exactLayer.translationX = 0f
                // Replacing the commands removes native child dependencies and the old draw lambda.
                exactLayer.record(captured.density, captured.layoutDirection, captured.size) { }
                cleared = true
            } catch (_: RuntimeException) {
                // The invalidated layer cannot be drawn; its composition owner still releases it.
                if (releaseOwnedLayer != null) quarantinedLayer = exactLayer
                layer = null
            }
        }
        if (cleared) exactClaim?.releasePinned()
        else if (exactClaim != null) exactClaim.retainFailedPin()
        else WatchHeaderBackdropFailure.retain(null)
    }

    override fun close() {
        closed = true
        clear()
        if (!copyingPreview) releaseLayer()
    }

    private fun releaseLayer() {
        val exact = layer ?: quarantinedLayer ?: return
        val release = releaseOwnedLayer
        if (release == null) { layer = null; return }
        try { if (!exact.isReleased) release(exact); layer = null; quarantinedLayer = null }
        catch (_: RuntimeException) {
            WatchHeaderBackdropFailure.retain(null)
            failedGraph = this
        }
    }

    companion object { private var failedGraph: ProbeEdgeBackDrawing? = null }
}

/** Header, playback and bounded drawn artwork share one parent graph and failure-retention object. */
private fun pinRecordedProviders(header: ProbeEdgeBackRecordedProvider?, playback: ProbeEdgeBackRecordedProvider?,
    artwork: List<ArtworkLease>): ProbeEdgeBackRecordedHold? {
    if (header == null && playback == null && artwork.isEmpty()) return null
    val images = if (artwork.isEmpty()) null else object : ProbeEdgeBackRecordedProvider {
        override fun pin() = pinDrawnArtwork(artwork)
    }
    val holds = ArrayList<ProbeEdgeBackRecordedHold>(3)
    try {
        for (provider in listOfNotNull(header, playback, images)) {
            val hold = provider.pin()
            if (hold == null || !hold.valid) {
                hold?.let { try { it.releaseUnadmitted() } finally { it.close() } }
                for (captured in holds.asReversed()) try { captured.releaseUnadmitted() } finally { captured.close() }
                return null
            }
            holds += hold
        }
    } catch (failure: Throwable) {
        for (hold in holds.asReversed()) try { hold.releaseUnadmitted() } catch (closing: Throwable) {
            failure.addSuppressed(closing)
        } finally { try { hold.close() } catch (closing: Throwable) { failure.addSuppressed(closing) } }
        throw failure
    }
    var open = true
    return object : ProbeEdgeBackRecordedHold {
        override val valid: Boolean get() = open && holds.all { it.valid }
        override fun releaseUnadmitted() { if (open) closeEach { it.releaseUnadmitted() } }
        override fun retainAfterParentClearFailure() { if (open) WatchHeaderBackdropFailure.retain(this) }
        override fun close() {
            if (!open) return
            open = false
            closeEach { it.close() }
        }
        private fun closeEach(action: (ProbeEdgeBackRecordedHold) -> Unit) {
            var failure: Throwable? = null
            for (hold in holds.asReversed()) try { action(hold) } catch (closing: Throwable) {
                if (failure == null) failure = closing else if (failure !== closing) failure?.addSuppressed(closing)
            }
            failure?.let { throw it }
        }
    }
}

private fun pinDrawnArtwork(leases: List<ArtworkLease>): ProbeEdgeBackRecordedHold? {
    if (leases.size > ArtworkLimits.LIVE_LEASES) return null
    val pins = ArrayList<AutoCloseable>(leases.size)
    try {
        for (lease in leases) {
            val pin = if (lease.bitmap.isRecycled) null else lease.retain()
            if (pin == null) {
                closeArtworkPins(pins)
                return null
            }
            pins += pin
        }
    } catch (failure: Throwable) {
        try { closeArtworkPins(pins) } catch (closing: Throwable) { failure.addSuppressed(closing) }
        throw failure
    }
    var open = true
    return object : ProbeEdgeBackRecordedHold {
        override val valid: Boolean get() = open && leases.none { it.bitmap.isRecycled }
        override fun releaseUnadmitted() = Unit
        override fun retainAfterParentClearFailure() { if (open) WatchHeaderBackdropFailure.retain(this) }
        override fun close() {
            if (!open) return
            open = false
            closeArtworkPins(pins)
        }
    }
}

private fun closeArtworkPins(pins: List<AutoCloseable>) {
    var failure: Throwable? = null
    for (pin in pins.asReversed()) try { pin.close() } catch (closing: Throwable) {
        if (failure == null) failure = closing else if (failure !== closing) failure?.addSuppressed(closing)
    }
    failure?.let { throw it }
}

internal val LocalWatchEdgeBackDrawing = staticCompositionLocalOf<ProbeEdgeBackDrawing?> { null }

/** No prefetch or file permission is granted: the existing image simply records its drawn lease. */
@Composable
internal fun Modifier.watchEdgeBackArtwork(lease: ArtworkLease?): Modifier {
    val drawing = LocalWatchEdgeBackDrawing.current ?: return this
    return drawWithContent {
        lease?.let(drawing::noteArtworkForRecording)
        drawContent()
    }
}
