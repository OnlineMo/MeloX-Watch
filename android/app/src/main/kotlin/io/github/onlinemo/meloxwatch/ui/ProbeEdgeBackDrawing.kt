package io.github.onlinemo.meloxwatch.ui

import androidx.annotation.MainThread
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropFailure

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
) : AutoCloseable {
    internal class Frame(val scope: ProbeEdgeBackScope, val selection: ProbePageRuntime.SelectionBinding,
        val geometry: WatchEdgeBackGeometry, val density: Density, val layoutDirection: LayoutDirection,
        val size: IntSize) {
        var reRecordRejected = false
        var provider: ProbeEdgeBackRecordedProvider? = null
    }
    private var frame: Frame? = null
    private var recording: Frame? = null
    private var presented: ProbePageRuntime.PageBinding? = null
    private var claimed: Lease? = null

    /** Only a genuinely presented page can record or transfer its last normal drawing. */
    fun notePresented(page: ProbePageRuntime.PageBinding?) { presented = page }

    fun noteProviderForRecording(provider: ProbeEdgeBackRecordedProvider) {
        val exact = recording ?: return
        if (frame !== exact || claimed != null || exact.reRecordRejected) return
        if (exact.provider == null || exact.provider === provider) exact.provider = provider
        else exact.reRecordRejected = true
    }

    fun claim(selection: ProbePageRuntime.SelectionBinding, geometry: WatchEdgeBackGeometry,
        eligible: () -> Boolean): Lease? {
        val captured = frame ?: return null
        val actual = readScope() ?: return null
        if (claimed != null || layer?.isReleased != false || captured.reRecordRejected || !eligible() ||
            presented?.visibleNow != true || presented?.selection !== selection ||
            captured.selection !== selection || captured.geometry != geometry || !captured.scope.matches(actual) ||
            !selection.selectedNow(actual.route)) return null
        val pinned = captured.provider?.pin()
        if (captured.provider != null && pinned == null) return null
        return Lease(captured, eligible, pinned).also { claimed = it }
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
                claimed = null
                try { pinned?.releaseUnadmitted() } finally { releasePinned() }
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
            val lease = claimed ?: return
            if (exactLayer == null || !hardware || !offsetPx.isFinite() || !lease.valid) {
                onLost(lease)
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
                    if (recording === captured && frame === captured && ready.visibleNow &&
                        now != null && captured.scope.matches(now) && selection.selectedNow(now.route)) {
                        scope.drawContent()
                    } else if (frame === captured) {
                        // HWUI trim or software replay cannot traverse a retired or replacement body.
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
        var cleared = captured == null
        if (captured != null && !exactLayer.isReleased) {
            try {
                exactLayer.translationX = 0f
                // Replacing the commands removes native child dependencies and the old draw lambda.
                exactLayer.record(captured.density, captured.layoutDirection, captured.size) { }
                cleared = true
            } catch (_: RuntimeException) {
                // The invalidated layer cannot be drawn; its composition owner still releases it.
                layer = null
            }
        }
        if (cleared) exactClaim?.releasePinned()
        else if (exactClaim != null) exactClaim.retainFailedPin()
        else WatchHeaderBackdropFailure.retain(null)
    }

    override fun close() {
        clear()
        layer = null
    }
}
