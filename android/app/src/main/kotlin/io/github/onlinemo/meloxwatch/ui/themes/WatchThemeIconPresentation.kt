package io.github.onlinemo.meloxwatch.ui.themes

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.themes.AppliedThemeResources
import io.github.onlinemo.meloxwatch.data.themes.ThemeException
import io.github.onlinemo.meloxwatch.data.themes.ThemeIconAtlas
import io.github.onlinemo.meloxwatch.data.themes.ThemeIconImage
import io.github.onlinemo.meloxwatch.data.themes.ThemeIconRole
import io.github.onlinemo.meloxwatch.data.themes.ThemeIssue
import io.github.onlinemo.meloxwatch.data.themes.ThemeSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal val LocalWatchThemeIcons = staticCompositionLocalOf<WatchThemeIconPresentation?> { null }

/** A page owns one atlas and one captured load; delayed retirement cannot target its successor. */
internal class WatchThemeIconPresentation(
    private val resources: AppliedThemeResources,
    private val io: LocalProviderIo,
    private val snapshot: ThemeSnapshot,
    private val targetPx: Int,
    private val readCurrent: () -> Boolean,
) {
    private val lock = Any()
    private val image = mutableStateOf<ThemeIconAtlas?>(null)
    private val settled = mutableStateOf(false)
    private var currentRegistration: (() -> Boolean)? = null
    private var retired = false
    private var load: Job? = null
    private var retiredLoad: Job? = null

    fun bind(current: () -> Boolean) = synchronized(lock) {
        if (!retired) currentRegistration = current
    }

    private fun current(): Boolean = !retired && currentRegistration?.invoke() == true && readCurrent()
    val displaySettled: Boolean get() = synchronized(lock) { settled.value }
    val displayReady: Boolean get() = synchronized(lock) { settled.value && current() && image.value != null }

    fun contains(role: ThemeIconRole): Boolean = synchronized(lock) {
        current() && image.value?.contains(role) == true
    }

    fun retain(role: ThemeIconRole): ThemeIconImage? = synchronized(lock) {
        if (current()) image.value?.retain(role) else null
    }

    suspend fun load() {
        val job = checkNotNull(currentCoroutineContext()[Job])
        synchronized(lock) {
            if (!current() || load != null) return
            load = job
        }
        var delivered: ThemeIconAtlas? = null
        var completed = false
        try {
            delivered = readAtlas(job)
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                if (load === job && current()) {
                    image.value = delivered
                    delivered = null
                    completed = true
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { completed = true }
        catch (_: OutOfMemoryError) { completed = true }
        finally {
            delivered?.close()
            synchronized(lock) {
                if (load === job) {
                    load = null
                    if (current()) settled.value = completed
                }
            }
        }
    }

    private suspend fun readAtlas(job: Job): ThemeIconAtlas? {
        try { return resources.loadIcons(snapshot, targetPx) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: ThemeException) {
            if (error.issue != ThemeIssue.BUSY) throw error
            synchronized(lock) { if (load !== job || !current()) throw CancellationException("Icon page retired") }
            val idle = withTimeoutOrNull(3_000L) { io.awaitIdle(); true } ?: false
            currentCoroutineContext().ensureActive()
            synchronized(lock) { if (load !== job || !current()) throw CancellationException("Icon page retired") }
            if (!idle) throw error
        }
        // Exactly one retry follows physical channel retirement; it cannot outlive its Page/Window.
        return resources.loadIcons(snapshot, targetPx)
    }

    fun releaseMemory() {
        val previous = synchronized(lock) {
            if (retired) return
            retired = true
            settled.value = true
            currentRegistration = null
            retiredLoad = load
            load = null
            image.value.also { image.value = null }
        }
        previous?.close()
    }

    fun cancelRetiredWork() {
        val previous = synchronized(lock) { retiredLoad.also { retiredLoad = null } }
        previous?.cancel()
    }
}
