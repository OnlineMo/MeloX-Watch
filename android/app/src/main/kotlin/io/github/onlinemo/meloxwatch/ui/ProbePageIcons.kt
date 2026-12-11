package io.github.onlinemo.meloxwatch.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.themes.ThemeLimits
import io.github.onlinemo.meloxwatch.data.themes.ThemeSnapshot
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeIcons
import io.github.onlinemo.meloxwatch.ui.themes.WatchThemeIconPresentation
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackVisualMemory

/** Application resource reads start only after the actual Page/Window has registered retirement. */
@Composable
internal fun ProbePageIcons(
    app: MeloXApplication,
    page: ProbePageRuntime.PageBinding?,
    snapshot: ThemeSnapshot,
    content: @Composable () -> Unit,
) {
    val targetPx = with(LocalDensity.current) { 32.dp.roundToPx() }.coerceIn(1, ThemeLimits.VALIDATION_IMAGE_EDGE)
    val iconScope = remember(snapshot, targetPx) { PlaybackIconScope(snapshot, targetPx) }
    val visible = page?.visibleNow == true
    val icons = remember(app, page, visible, snapshot, targetPx) {
        if (page == null || !visible || snapshot.effectiveManifest.icons.isEmpty()) null else
            WatchThemeIconPresentation(app.appliedThemeResources, app.localProviderIo, snapshot, targetPx) {
                page.visibleNow && app.themes.state.value === snapshot
            }
    }
    LocalWatchPlaybackVisualMemory.current?.iconScope(iconScope,
        pending = snapshot.effectiveManifest.icons.isNotEmpty() && icons?.displaySettled != true,
        ready = icons?.displayReady == true)
    DisposableEffect(page, icons) {
        val registration = icons?.let { page?.installIcons(it::releaseMemory, it::cancelRetiredWork) }
        if (registration != null) icons?.bind { registration.isCurrent }
        else icons?.releaseMemory()
        onDispose { registration?.close() }
    }
    LaunchedEffect(icons) { icons?.load() }
    CompositionLocalProvider(LocalWatchThemeIcons provides icons, content = content)
}

private data class PlaybackIconScope(val snapshot: ThemeSnapshot, val targetPx: Int)
