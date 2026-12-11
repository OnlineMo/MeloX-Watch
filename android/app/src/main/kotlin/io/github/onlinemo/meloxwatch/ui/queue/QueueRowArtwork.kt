package io.github.onlinemo.meloxwatch.ui.queue

import io.github.onlinemo.meloxwatch.ui.watch.watchHeaderBackdropChanges

import androidx.annotation.MainThread
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLease
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLimits
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkPriority
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkException
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.watchEdgeBackArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One cell per exact display request. Retiring a row also rejects a provider's late result. */
internal class QueueArtworkPresentation {
    private var retired = false
    private var started = true
    var lease by mutableStateOf<ArtworkLease?>(null)
        private set

    @MainThread
    fun publish(candidate: ArtworkLease): Boolean {
        if (retired || !started) {
            candidate.close()
            return false
        }
        val previous = lease
        lease = candidate
        if (previous !== candidate) previous?.close()
        return true
    }

    @MainThread
    fun release(candidate: ArtworkLease) {
        if (lease === candidate) lease = null
        candidate.close()
    }

    @MainThread
    fun clear() {
        val previous = lease
        lease = null
        previous?.close()
    }

    @MainThread
    fun setStarted(value: Boolean) {
        started = value && !retired
        if (!started) clear()
    }

    @MainThread
    fun retire() {
        retired = true
        started = false
        clear()
    }
}

@Composable
internal fun QueueRowArtwork(
    entry: QueueEntry,
    rowsIdentity: Any?,
    generationId: String,
    visible: Boolean,
    path: ArtworkReadPath,
    size: Dp,
) {
    val app = LocalContext.current.applicationContext as MeloXApplication
    val owner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val targetPx = with(density) { size.roundToPx() }.coerceIn(1, ArtworkLimits.OUTPUT_EDGE)
    val location = entry.location
    val canRead = visible && rowsIdentity != null && entry.trackKey.providerId == TrackKey.LOCAL_PROVIDER && location != null
    // Reader admission can change while this exact row still draws its verified image.
    val presentation = remember(app, owner, generationId, entry.queueEntryId, entry.trackKey,
        location, path, targetPx) { QueueArtworkPresentation() }
    DisposableEffect(presentation, owner) {
        presentation.setStarted(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> presentation.setStarted(true)
                Lifecycle.Event.ON_STOP -> presentation.setStarted(false)
                Lifecycle.Event.ON_DESTROY -> presentation.retire()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); presentation.retire() }
    }
    LaunchedEffect(presentation, canRead, rowsIdentity) {
        if (!canRead) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var held: ArtworkLease? = null
            try {
                // Cached artist text is not authorization: resolve the exact location/content again for images.
                val selected = checkNotNull(location)
                val descriptor = app.resolvePlaybackRead(entry.trackKey, selected.locationId, selected.contentRevision)
                currentCoroutineContext().ensureActive()
                held = app.artworks.acquire(descriptor, path, targetPx, ArtworkPriority.VISIBLE)
                currentCoroutineContext().ensureActive()
                val acquired = held
                if (acquired == null) presentation.clear()
                else if (presentation.publish(acquired)) held = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // A busy reader can keep already verified pixels; a terminal source failure cannot.
                val busy = error is ArtworkException && error.issue == ArtworkIssue.BUSY ||
                    error is LibraryException && error.issue == LibraryIssue.BUSY ||
                    error is SourceReadException && error.issue == SourceReadIssue.BUSY
                if (!busy) presentation.clear()
            } finally {
                // Publication transfers the lease to the row, independently of its issuing read.
                held?.close()
            }
        }
    }
    val colors = LocalWatchThemeColors.current
    val lease = presentation.lease
    val modifier = Modifier.size(size).clip(RoundedCornerShape(4.dp)).watchHeaderBackdropChanges()
        .background(colors.raised).watchEdgeBackArtwork(lease)
    if (lease != null) {
        Image(lease.bitmap.asImageBitmap(), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Canvas(modifier) {
            val x = this.size.width * 0.58f
            val top = this.size.height * 0.26f
            val bottom = this.size.height * 0.65f
            val stroke = 1.5.dp.toPx()
            drawLine(colors.secondary, Offset(x, top), Offset(x, bottom), strokeWidth = stroke)
            drawLine(colors.secondary, Offset(x, top), Offset(this.size.width * 0.76f, this.size.height * 0.22f), strokeWidth = stroke)
            drawCircle(colors.secondary, this.size.minDimension * 0.09f, Offset(x - this.size.width * 0.08f, bottom))
        }
    }
}
