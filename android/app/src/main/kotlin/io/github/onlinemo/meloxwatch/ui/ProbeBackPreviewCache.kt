package io.github.onlinemo.meloxwatch.ui

import androidx.annotation.MainThread
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.Bitmap
import io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor

/** Only already drawn app pixels are retained; this cache owns no page, loader or navigation stack. */
@MainThread
internal class ProbeBackPreviewCache {
    class Frame internal constructor(
        val parent: ProbePage,
        val child: ProbePage,
        initialBitmap: ImageBitmap,
        val anchor: WatchListAnchor?,
        internal val context: Any,
        internal val parentPane: ProbePaneVisit? = null,
        internal var childVisit: ProbePaneVisit? = null,
        sourceWidth: Int = initialBitmap.width,
        sourceHeight: Int = initialBitmap.height,
    ) {
        var bitmap: ImageBitmap = initialBitmap
            private set
        val viewportWidth: Int = sourceWidth
        val viewportHeight: Int = sourceHeight
        internal var childPane: Any? = null
        internal var paneKnown = false
        val bytes: Long get() = bitmap.width.toLong() * bitmap.height * 4L
        internal fun reduce(): Boolean {
            if (bitmap.width <= MIN_SIDE && bitmap.height <= MIN_SIDE) return false
            val ratio = maxOf(MIN_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height), 0.5f)
            val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
            val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
            if (width == bitmap.width && height == bitmap.height) return false
            bitmap = Bitmap.createScaledBitmap(bitmap.asAndroidBitmap(), width, height, true).asImageBitmap()
            return true
        }
    }

    private var context: Any? = null
    private val frames = LinkedHashMap<ProbePage, Frame>()
    private data class PaneKey(val page: ProbePage, val key: Any)
    private val paneFrames = LinkedHashMap<PaneKey, Frame>()
    private var bytes = 0L

    fun setContext(next: Any?) {
        if (context === next) return
        clear()
        context = next
    }

    fun put(parent: ProbePage, child: ProbePage, bitmap: ImageBitmap, anchor: WatchListAnchor?): Frame? {
        val current = context ?: return null
        if (parent == child || bitmap.width !in 1..MAX_SIDE || bitmap.height !in 1..MAX_SIDE ||
            bitmap.width.toLong() * bitmap.height > MAX_PIXELS) return null
        val next = Frame(parent, child, bitmap, anchor, current)
        val previous = frames.remove(child)
        if (previous != null) bytes -= previous.bytes
        if (!makeRoom(next)) {
            if (previous != null) { frames[child] = previous; bytes += previous.bytes }
            return null
        }
        frames[child] = next
        bytes += next.bytes
        return next
    }

    private fun makeRoom(next: Frame): Boolean {
        if (frames.size + paneFrames.size >= MAX_FRAMES) return false
        while (bytes + next.bytes > MAX_BYTES) {
            val older = (frames.values + paneFrames.values).filter { it.bitmap.width > MIN_SIDE || it.bitmap.height > MIN_SIDE }
                .maxByOrNull { it.bytes } ?: next
            val previous = older.bytes
            try { if (!older.reduce()) return false }
            catch (_: RuntimeException) { return false }
            catch (_: OutOfMemoryError) { return false }
            if (older !== next) bytes -= previous - older.bytes
        }
        return true
    }

    /** The first actual child pane binds the entry; an inner editor cannot preview its outer parent. */
    fun notePane(page: ProbePage, pane: Any) {
        frames[page]?.takeIf { !it.paneKnown }?.let { it.childPane = pane; it.paneKnown = true }
    }
    fun rebindOuterPane(page: ProbePage, pane: Any) {
        frames[page]?.let { it.childPane = pane; it.paneKnown = true }
    }

    fun read(child: ProbePage, parent: ProbePage, pane: Any?): Frame? = frames[child]?.takeIf {
        it.context === context && it.parent == parent && it.paneKnown && it.childPane == pane
    }

    fun isCurrent(frame: Frame): Boolean = frame.context === context &&
        (frames[frame.child] === frame || paneFrames.values.any { it === frame })

    fun readPane(page: ProbePage, visit: ProbePaneVisit): Frame? = paneFrames[PaneKey(page, visit.key)]?.takeIf {
        it.context === context && it.childVisit?.token === visit.token
    }

    fun putPane(page: ProbePage, from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
        bitmap: ImageBitmap?, anchor: WatchListAnchor?): Frame? {
        val current = context ?: return null
        val knownParent: Frame?
        if (from.key == parentKey) knownParent = null
        else knownParent = paneFrames.values.firstOrNull {
            it.context === current && it.parent == page && it.parentPane?.key == parentKey
        } ?: return null
        val image = knownParent?.bitmap ?: bitmap ?: return null
        val parent = knownParent?.parentPane ?: from
        val next = Frame(page, page, image, if (knownParent != null) knownParent.anchor else anchor,
            current, parent, target, knownParent?.viewportWidth ?: image.width, knownParent?.viewportHeight ?: image.height)
        val key = PaneKey(page, target.key)
        val previous = paneFrames.remove(key)
        if (previous != null) bytes -= previous.bytes
        if (!makeRoom(next)) {
            if (previous != null) { paneFrames[key] = previous; bytes += previous.bytes }
            return null
        }
        paneFrames[key] = next
        bytes += next.bytes
        return next
    }

    fun returnedPane(page: ProbePage, from: ProbePaneVisit, target: ProbePaneVisit) {
        val exact = readPane(page, from) ?: return
        val parent = exact.parentPane ?: return
        if (parent.key != target.key) return
        paneFrames.remove(PaneKey(page, from.key))
        bytes -= exact.bytes
        paneFrames[PaneKey(page, target.key)]?.takeIf { it.childVisit?.token === parent.token }
            ?.let { it.childVisit = target }
    }

    fun returned(from: ProbePage, to: ProbePage) {
        frames[from]?.takeIf { it.parent == to }?.let { bytes -= it.bytes; frames.remove(from) }
    }

    fun clear() { frames.clear(); paneFrames.clear(); bytes = 0L }

    companion object {
        const val MAX_FRAMES = 128
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_SIDE = 2048
        const val MAX_PIXELS = 2L * 1024 * 1024
        const val MIN_SIDE = 64
    }
}
