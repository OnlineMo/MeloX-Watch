package io.github.onlinemo.meloxwatch.ui.library

import io.github.onlinemo.meloxwatch.ui.watch.watchHeaderBackdropChanges
import io.github.onlinemo.meloxwatch.ui.watch.watchPlaybackArtwork

import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLease
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshPhase
import io.github.onlinemo.meloxwatch.data.library.LibraryAvailability
import io.github.onlinemo.meloxwatch.data.library.LibraryGroupKind
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.LibraryLayout
import io.github.onlinemo.meloxwatch.model.LibrarySortField
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryStatus
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryUiState
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryViewModel
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistTrackControls
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchContentRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsControls
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileSelectionTrackChoice
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileTrackActions
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.libraryContent(
    state: LibraryUiState,
    model: LibraryViewModel,
    sources: SourcesUiState,
    sourceModel: SourcesViewModel,
    commandPending: Boolean,
    onPlay: (LibraryQueueCommand) -> Unit,
    onPlayPreview: (QueueEntry) -> Unit,
    onChooseFile: () -> Unit,
    onChooseTree: () -> Unit,
    onMediaStore: (Boolean) -> Unit,
    listening: ListeningUiState,
    listeningModel: ListeningViewModel,
    onPermissionSettings: () -> Unit,
    playlistEntry: PlaylistEntryUiState,
    playlistEntryModel: PlaylistEntryViewModel,
    onPlaylists: () -> Unit,
    onAddToPlaylist: (LibraryViewToken, TrackKey?, String?) -> Unit,
    onSourceHelp: () -> Unit,
    onSourceTransfer: () -> Unit,
    onOnline: () -> Unit,
) {
    if (state.level == LibraryLevel.ROOT) {
        libraryRootContent(state, model, onOnline)
        return
    }
    if (state.level == LibraryLevel.LOCAL_HOME) {
        libraryLocalHomeContent(state, model, commandPending, onPlay, onPlaylists, onSourceHelp, listening, listeningModel)
        return
    }
    if (state.screen == LibraryScreen.DETAIL) {
        if (libraryHasStatus(state)) item(key = "library:state") { LibraryStatus(state, model, showOverview = false) }
        if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
            item(key = "library:play-confirmation") { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
        }
        detailContent(state, model, sourceModel, commandPending, onPlay, playlistEntry, playlistEntryModel, onPlaylists, onAddToPlaylist)
        item(key = "library:navigation") {
            LibraryNavigation(state, model)
            WatchNavigationRow(stringResource(R.string.playlist_entry_browse), WatchGlyph.QUEUE, onClick = onPlaylists)
            PlaylistEntryStatus(playlistEntry, playlistEntryModel)
            FileOperationsControls(if (state.canPlay && state.screen !in setOf(LibraryScreen.SOURCES, LibraryScreen.HISTORY,
                LibraryScreen.STATISTICS)) state.page?.view?.viewId else null)
        }
        if (!libraryHasStatus(state)) item(key = "library:reload") {
            LibraryButton(stringResource(R.string.library_reload), state.canReload, model::reload)
        }
        if (state.screen !in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS)) {
            stickyHeader(key = "library:refresh-action") {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                    LibraryButton(stringResource(R.string.library_refresh_visible_artwork, state.visibleArtworkCount),
                        !state.artworkPreparing && state.visibleArtworkCount in 1..32 && !state.loading, model::prepareArtworkRefresh)
                }
            }
            item(key = "library:refresh-artwork") { ArtworkRefreshControls(state, model) }
        }
        return
    }
    item(key = "library:navigation") {
        LibraryNavigation(state, model)
        WatchNavigationRow(stringResource(R.string.playlist_entry_browse), WatchGlyph.QUEUE, onClick = onPlaylists)
        PlaylistEntryStatus(playlistEntry, playlistEntryModel)
        FileOperationsControls(if (state.canPlay && state.screen !in setOf(LibraryScreen.SOURCES, LibraryScreen.HISTORY,
            LibraryScreen.STATISTICS)) state.page?.view?.viewId else null)
    }
    if (state.screen == LibraryScreen.SOURCES) {
        sourcesContent(sources, sourceModel, commandPending, onPlayPreview, onChooseFile, onChooseTree, onMediaStore,
            onPermissionSettings, onSourceHelp, onSourceTransfer)
        return
    }
    if (state.screen in setOf(LibraryScreen.HISTORY, LibraryScreen.STATISTICS)) {
        listeningContent(state.screen, listening, listeningModel, model::openTrackFromHistory)
        return
    }
    item(key = "library:state") { LibraryStatus(state, model) }
    if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
        item(key = "library:play-confirmation") { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
    }
    if (state.screen !in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS)) {
        stickyHeader(key = "library:refresh-action") {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                LibraryButton(stringResource(R.string.library_refresh_visible_artwork, state.visibleArtworkCount),
                    !state.artworkPreparing && state.visibleArtworkCount in 1..32 && !state.loading, model::prepareArtworkRefresh)
            }
        }
        item(key = "library:refresh-artwork") { ArtworkRefreshControls(state, model) }
    }
    if (state.screen == LibraryScreen.ALBUMS || state.screen == LibraryScreen.ARTISTS) {
        val kind = if (state.screen == LibraryScreen.ALBUMS) LibraryGroupKind.ALBUM else LibraryGroupKind.ARTIST
        items(state.groupPage?.groups.orEmpty(), key = { "group:${it.key}" }) { group ->
            WatchNavigationRow(
                pluralStringResource(R.plurals.library_group_count, libraryPluralQuantity(group.trackCount),
                    group.title ?: stringResource(R.string.library_unknown), group.trackCount),
                if (kind == LibraryGroupKind.ALBUM) WatchGlyph.ALBUM else WatchGlyph.ARTIST,
                enabled = !state.loading && !state.showingPreviousData,
            ) { model.openGroup(group, kind) }
            group.subtitle?.let { LibraryText(it) }
        }
        item { LibraryButton(stringResource(R.string.library_next_page), !state.loading && state.groupPage?.nextKey != null, model::nextGroups) }
        return
    }
    if (state.screen == LibraryScreen.FOLDERS) {
        state.folder?.let { folder ->
            item {
                LibraryText(folder.name ?: stringResource(R.string.library_unnamed_folder), primary = true)
                LibraryButton(stringResource(R.string.library_parent_folder), !state.loading, model::upFolder)
                LibraryButton(stringResource(R.string.library_exclude_folder), !sources.working) { sourceModel.excludeFolder(folder) }
            }
        }
        items(state.folderPage?.folders.orEmpty(), key = { "folder:${it.nodeId}" }) { folder ->
            WatchNavigationRow(folder.name ?: stringResource(R.string.library_unnamed_folder), WatchGlyph.FOLDER,
                enabled = !state.loading) { model.openFolder(folder) }
        }
        item { LibraryButton(stringResource(R.string.library_more_folders), !state.loading && state.folderPage?.nextNodeId != null, model::nextFolders) }
    }
    val page = state.page
    if (page != null) {
        item(key = "library:play-all") {
            LibraryButton(stringResource(R.string.library_play_all, page.view.totalCount), state.canPlay && !commandPending) {
                model.preparePlay(null, onCommit = onPlay)
            }
            LibraryButton(pluralStringResource(R.plurals.library_insert_all_next,
                libraryPluralQuantity(page.view.totalCount), page.view.totalCount), state.canPlay && !commandPending) {
                model.preparePlay(null, LibraryQueueAction.INSERT_NEXT, onPlay)
            }
            LibraryButton(pluralStringResource(R.plurals.playlist_entry_add_all, libraryPluralQuantity(page.view.totalCount),
                page.view.totalCount), state.canPlay && !playlistEntry.addPreparing) {
                onAddToPlaylist(page.view, null, null)
            }
            LibraryButton(stringResource(R.string.library_sort), state.preferencesWritable && !state.loading, model::beginSort)
        }
        state.sortEdit?.let { item(key = "library:sort-editor") { SortEditor(state, model) } }
        if (state.sections.isNotEmpty()) item(key = "library:index") { Sections(state, model) }
        if (page.tracks.isEmpty() && !state.loading && state.issue == null) item {
            LibraryText(stringResource(if (state.screen == LibraryScreen.SEARCH) R.string.library_search_no_results else R.string.library_empty))
        }
        if (state.layout == LibraryLayout.GRID) {
            items(page.tracks.chunked(2), key = { "pair:${it.first().trackKey.trackId}" }) { pair ->
                TrackPair(pair, state, model, pair.first() == page.tracks.firstOrNull(), commandPending, onPlay)
            }
        } else {
            items(page.tracks, key = { "track:${it.trackKey.providerId}:${it.trackKey.trackId}" }) { track ->
                TrackCard(track, state.preferences.artworkReadPath, state.canPlay && !commandPending,
                    artworkRevision = state.artworkRevision, onDetail = { model.openDetail(track) }) {
                    model.preparePlay(track.trackKey, onCommit = onPlay)
                }
            }
        }
        item(key = "library:page-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (page.tracks.isNotEmpty()) LibraryText(stringResource(
                    R.string.library_page_range, state.pageStart + 1L, state.pageStart + page.tracks.size, page.view.totalCount,
                ))
                LibraryButton(stringResource(R.string.library_previous_page), state.hasPrevious, model::previousPage)
                LibraryButton(stringResource(R.string.library_next_page), state.hasNext, model::nextPage)
            }
        }
    }
}

/** The unified search uses the same durable view and queue confirmation, with a compact result surface. */
internal fun LazyListScope.librarySearchResults(
    state: LibraryUiState,
    model: LibraryViewModel,
    commandPending: Boolean,
    onPlay: (LibraryQueueCommand) -> Unit,
    onDetail: (LibraryTrack) -> Unit,
    onSources: () -> Unit,
) {
    item(key = "library:state") { LibraryStatus(state, model, showOverview = false, onSources = onSources) }
    if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
        item(key = "library:play-confirmation") { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
    }
    val page = state.page ?: return
    if (page.tracks.isEmpty() && !state.loading && state.issue == null) item {
        LibraryText(stringResource(R.string.library_search_no_results))
    }
    items(page.tracks, key = { "track:${it.trackKey.providerId}:${it.trackKey.trackId}" }) { track ->
        TrackCard(track, state.preferences.artworkReadPath, state.canPlay && !commandPending,
            artworkRevision = state.artworkRevision, onDetail = { onDetail(track) }) {
            model.preparePlay(track.trackKey, onCommit = onPlay)
        }
    }
    item(key = "library:page-controls") {
        if (page.tracks.isNotEmpty()) LibraryText(stringResource(R.string.library_page_range,
            state.pageStart + 1L, state.pageStart + page.tracks.size, page.view.totalCount))
        if (state.hasPrevious) LibraryButton(stringResource(R.string.library_previous_page), !state.loading, model::previousPage)
        if (state.hasNext) LibraryButton(stringResource(R.string.library_next_page), !state.loading, model::nextPage)
    }
}

private fun LazyListScope.libraryRootContent(
    state: LibraryUiState,
    model: LibraryViewModel,
    onOnline: () -> Unit,
) {
    item(key = "library:root:local-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.library_hub_device)) }
    item(key = "library:root:local") { LibraryLocalRootRow(state, model::showLocalHome) }
    if (state.loading || state.issue != null || state.importRecoveryIssue != null) {
        item(key = "library:state") { LibraryStatus(state, model, showOverview = false) }
    }
    item(key = "library:root:online-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.library_hub_online)) }
    item(key = "library:root:online") {
        WatchNavigationRow(stringResource(R.string.online_title), WatchGlyph.MUSIC, onClick = onOnline)
    }
    item(key = "library:root:recent-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.library_recent)) }
    item(key = "library:root:recent") {
        WatchNavigationRow(stringResource(R.string.library_recent), libraryNavigationGlyph(LibraryScreen.RECENT)) {
            model.show(LibraryScreen.RECENT)
        }
    }
}

@Composable
private fun LibraryLocalRootRow(state: LibraryUiState, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val compactText = LocalDensity.current.fontScale <= 1f
    val overview = state.overview
    val connect = overview?.visibleTracks == 0L
    val connectLabel = if (connect) stringResource(R.string.library_hub_connect) else null
    val connectStyle = MaterialTheme.typography.bodyMedium
    val measurer = rememberTextMeasurer()
    val connectWidth = connectLabel?.let { text ->
        with(LocalDensity.current) { measurer.measure(AnnotatedString(text), style = connectStyle, maxLines = 1).size.width.toDp() }
    } ?: 0.dp
    val iconSize = watchSpacing(24.dp)
    val disclosureSize = watchSpacing(12.dp)
    val gap = watchSpacing(9.dp)
    val folder: @Composable () -> Unit = {
        Canvas(Modifier.size(iconSize)) {
            val path = Path().apply {
                moveTo(size.width * 0.12f, size.height * 0.3f)
                lineTo(size.width * 0.12f, size.height * 0.18f)
                lineTo(size.width * 0.4f, size.height * 0.18f)
                lineTo(size.width * 0.5f, size.height * 0.3f)
                lineTo(size.width * 0.88f, size.height * 0.3f)
                lineTo(size.width * 0.88f, size.height * 0.82f)
                lineTo(size.width * 0.12f, size.height * 0.82f)
                close()
            }
            drawPath(path, colors.accent, style = Stroke(2.dp.toPx()))
        }
    }
    val label: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(watchSpacing(2.dp))) {
            Text(stringResource(R.string.library_title), color = colors.text,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = if (compactText) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            val subtitle = when {
                state.loading -> stringResource(R.string.library_loading)
                connect -> stringResource(R.string.library_hub_connect_subtitle)
                overview != null -> stringResource(R.string.library_hub_counts, overview.visibleTracks, overview.sourceCount)
                else -> null
            }
            if (subtitle != null) Text(subtitle, color = colors.secondary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (compactText) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
    }
    WatchContentRow(onClick = onClick) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 装饰列让出窄窗宽度，标题与真实数量不截断或缩字。
            if (maxWidth >= iconSize + disclosureSize + gap * 2f + 48.dp + connectWidth + if (connect) gap else 0.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                    folder()
                    label(Modifier.weight(1f))
                    if (connectLabel != null) Text(connectLabel, color = colors.secondary, style = connectStyle)
                    Canvas(Modifier.size(disclosureSize)) {
                        val color = colors.text.copy(alpha = 0.36f)
                        val path = Path().apply {
                            moveTo(size.width * 0.35f, size.height * 0.2f)
                            lineTo(size.width * 0.65f, size.height * 0.5f)
                            lineTo(size.width * 0.35f, size.height * 0.8f)
                        }
                        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    folder()
                    label(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

private fun LazyListScope.libraryLocalHomeContent(
    state: LibraryUiState,
    model: LibraryViewModel,
    commandPending: Boolean,
    onPlay: (LibraryQueueCommand) -> Unit,
    onPlaylists: () -> Unit,
    onSourceHelp: () -> Unit,
    listening: ListeningUiState,
    listeningModel: ListeningViewModel,
) {
    item(key = "library:hub:summary") { LibraryHomeSummary(state, listening) }
    state.overview?.takeIf { it.visibleTracks != it.totalTracks }?.let { overview ->
        item(key = "library:hub:filtered-count") {
            LibraryText(stringResource(R.string.library_overview, overview.visibleTracks, overview.totalTracks))
        }
    }
    listening.issue?.let { issue -> item(key = "library:hub:listen-state") {
        LibraryText(stringResource(listeningIssueText(issue)), error = true)
        LibraryButton(stringResource(R.string.library_reload), !listening.loading, listeningModel::retrySummary)
    } }
    item(key = "library:hub:all") {
        WatchNavigationRow(stringResource(R.string.library_all), WatchGlyph.MUSIC) { model.show(LibraryScreen.ALL) }
    }
    val hasStatus = libraryHasStatus(state)
    if (hasStatus) item(key = "library:state") { LibraryStatus(state, model, showOverview = false) }
    state.page?.let { page -> item(key = "library:hub:play-all") {
        LibraryButton(stringResource(R.string.library_play_all, page.view.totalCount), state.canPlay && !commandPending) {
            model.preparePlay(null, onCommit = onPlay)
        }
    } }
    if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
        item(key = "library:play-confirmation") { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
    }
    item(key = "library:hub:browse", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.library_hub_browse)) }
    val browsers = listOf(LibraryScreen.FOLDERS, LibraryScreen.RECENT)
    items(browsers, key = { "library:hub:$it" }) { screen ->
        WatchNavigationRow(stringResource(libraryScreenTitle(screen)), libraryNavigationGlyph(screen)) { model.show(screen) }
    }
    item(key = "library:hub:playlists") {
        WatchNavigationRow(stringResource(R.string.playlist_entry_browse), WatchGlyph.QUEUE, onClick = onPlaylists)
    }
    items(listOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS, LibraryScreen.SEARCH), key = { "library:hub:$it" }) { screen ->
        WatchNavigationRow(stringResource(libraryScreenTitle(screen)), libraryNavigationGlyph(screen)) { model.show(screen) }
    }
    item(key = "library:hub:sources-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.library_sources)) }
    item(key = "library:hub:sources") {
        WatchNavigationRow(stringResource(R.string.library_sources), WatchGlyph.FOLDER) { model.show(LibraryScreen.SOURCES) }
    }
    if (!hasStatus) item(key = "library:hub:reload") {
        LibraryButton(stringResource(R.string.library_reload), state.canReload) {
            model.reload()
            if (listening.issue != null) listeningModel.retrySummary()
        }
    }
    item(key = "library:hub:source-help") {
        WatchNavigationRow(stringResource(R.string.help_title), WatchGlyph.INFO, onClick = onSourceHelp)
    }
}

@Composable
private fun LibraryHomeSummary(state: LibraryUiState, listening: ListeningUiState) {
    val actualListening = listening.summary?.takeIf {
        listening.currentSummary && !listening.loading && !listening.previousData && listening.issue == null && it.totalListeningMs >= 0L
    }
    val overview = state.overview?.takeUnless { state.loading || state.showingPreviousData || state.issue != null }
    val count = overview?.visibleTracks?.toString() ?: "—"
    val minutes = actualListening?.let {
        val complete = it.totalListeningMs / 60_000L
        (complete + if (it.totalListeningMs % 60_000L >= 30_000L) 1L else 0L).toString()
    } ?: "—"
    val countLabel = overview?.let { pluralStringResource(R.plurals.library_hub_song_sources,
        libraryPluralQuantity(it.sourceCount), it.sourceCount) }
        ?: stringResource(R.string.library_hub_songs)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val largeText = LocalDensity.current.fontScale > 1f
        if (largeText || maxWidth < watchSpacing(140.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(6.dp))) {
                LibraryStatTile(Modifier.fillMaxWidth(), count, countLabel)
                LibraryStatTile(Modifier.fillMaxWidth(), minutes, stringResource(R.string.library_hub_listening_minutes))
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(watchSpacing(6.dp))) {
            LibraryStatTile(Modifier.weight(1f), count, countLabel)
            LibraryStatTile(Modifier.weight(1f), minutes, stringResource(R.string.library_hub_listening_minutes))
        }
    }
}

@Composable
private fun LibraryStatTile(modifier: Modifier, value: String, label: String) {
    val colors = LocalWatchThemeColors.current
    Column(modifier.clip(RoundedCornerShape(watchSpacing(18.dp))).watchHeaderBackdropChanges().background(colors.surface)
        .padding(horizontal = watchSpacing(11.dp), vertical = watchSpacing(9.dp)),
        verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
        Text(value, color = colors.text, style = MaterialTheme.typography.titleLarge.copy(
            fontSize = 20.sp, lineHeight = 23.sp, fontWeight = FontWeight.ExtraBold))
        Text(label, color = colors.secondary, style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 11.sp, lineHeight = 14.sp))
    }
}

private fun libraryHasStatus(state: LibraryUiState): Boolean = state.loading || state.showingPreviousData ||
    !state.searchInputValid || state.issue != null || state.importRecoveryIssue != null || state.hasNewData ||
    (state.screen == LibraryScreen.SEARCH && state.searchIdle)

@Composable
private fun LibraryStatus(state: LibraryUiState, model: LibraryViewModel, showOverview: Boolean = true,
    onSources: (() -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.loading) LibraryText(stringResource(R.string.library_loading))
        if (state.screen == LibraryScreen.SEARCH && state.searchIdle && state.issue == null) {
            LibraryText(stringResource(R.string.library_search_idle))
        }
        if (state.showingPreviousData) LibraryText(stringResource(R.string.library_previous_data))
        if (!state.searchInputValid) LibraryText(stringResource(R.string.library_search_too_long), error = true)
        else state.issue?.let { LibraryText(stringResource(libraryIssueText(it)), error = true) }
        if (state.importRecoveryIssue != null) {
            LibraryText(stringResource(R.string.library_recover_import_required), error = true)
            LibraryButton(stringResource(R.string.library_sources)) {
                if (onSources == null) model.show(LibraryScreen.SOURCES) else onSources()
            }
        }
        if (showOverview) state.overview?.let { overview ->
            LibraryText(stringResource(R.string.library_overview, overview.visibleTracks, overview.totalTracks))
        }
        if (state.hasNewData) LibraryText(stringResource(R.string.library_new_data))
        LibraryButton(stringResource(R.string.library_reload), state.canReload, model::reload)
    }
}

@Composable
private fun LibraryPlayConfirmation(
    state: LibraryUiState, model: LibraryViewModel, pending: Boolean, onPlay: (LibraryQueueCommand) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.playPreparing) LibraryText(stringResource(R.string.library_preparing_play))
        state.playIssue?.let { LibraryText(stringResource(libraryIssueText(it)), error = true) }
        state.playDraft?.let { draft ->
            val command = draft.command
            LibraryText(stringResource(R.string.library_play_choice), primary = true)
            draft.selectedTitle?.let { LibraryText(it, primary = true) }
            LibraryText(stringResource(R.string.library_replace_impact,
                pluralStringResource(R.plurals.queue_entry_count, libraryPluralQuantity(draft.previousCount),
                    draft.previousCount),
                pluralStringResource(R.plurals.playlist_track_count, libraryPluralQuantity(command.viewCount),
                    command.viewCount),
                (command.selectedOriginalOrder ?: 0L) + 1L))
            val inserted = if (command.selected == null) command.viewCount else 1L
            LibraryText(pluralStringResource(R.plurals.library_insert_impact, libraryPluralQuantity(inserted), inserted))
            LibraryButton(stringResource(R.string.prefs_song_tap_insert), !pending && !state.playPreparing) {
                model.confirmPlay(LibraryQueueAction.INSERT_AND_PLAY, onPlay)
            }
            LibraryButton(stringResource(R.string.prefs_song_tap_replace), !pending && !state.playPreparing) {
                model.confirmPlay(LibraryQueueAction.REPLACE_COMPLETE_LIST, onPlay)
            }
            LibraryButton(stringResource(R.string.library_insert_next), !pending && !state.playPreparing) {
                model.confirmPlay(LibraryQueueAction.INSERT_NEXT, onPlay)
            }
        }
        LibraryButton(stringResource(R.string.probe_cancel), !pending, model::cancelPlay)
    }
}

@Composable
internal fun LibraryNavigation(state: LibraryUiState, model: LibraryViewModel) {
    val keyboard = LocalSoftwareKeyboardController.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WatchNavigationRow(stringResource(if (state.browseParent == LibraryLevel.ROOT)
            R.string.watch_settings_library else R.string.library_hub_back), WatchGlyph.LIBRARY, onClick = model::showBrowseHome)
        WatchSectionTitle(stringResource(libraryScreenTitle(state.screen)))
        if (state.screen == LibraryScreen.SEARCH) {
            OutlinedTextField(
                value = state.searchDraft, onValueChange = model::updateSearch,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                label = { Text(stringResource(R.string.library_search_hint)) }, maxLines = 4,
                isError = !state.searchInputValid,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { model.submitSearch(); keyboard?.hide() }),
            )
            LibraryButton(stringResource(R.string.library_search_submit),
                !state.loading && state.searchInputValid && state.searchDraft.isNotBlank()) { model.submitSearch(); keyboard?.hide() }
            LibraryButton(stringResource(R.string.library_search_clear),
                state.searchDraft.isNotEmpty() || state.searchSubmitted || !state.searchInputValid, model::clearSearch)
            LibraryButton(stringResource(R.string.library_search_cancel), true) { model.cancelSearch(); keyboard?.hide() }
        }
        if (state.screen == LibraryScreen.RECENT) {
            LibraryText(stringResource(R.string.library_recent_scope))
            LibraryButton(stringResource(R.string.library_all), !state.loading) { model.show(LibraryScreen.ALL) }
        }
    }
}

private fun libraryNavigationGlyph(screen: LibraryScreen): WatchGlyph = when (screen) {
    LibraryScreen.ALL -> WatchGlyph.MUSIC
    LibraryScreen.ARTISTS -> WatchGlyph.ARTIST
    LibraryScreen.ALBUMS -> WatchGlyph.ALBUM
    LibraryScreen.FOLDERS, LibraryScreen.SOURCES -> WatchGlyph.FOLDER
    LibraryScreen.RECENT, LibraryScreen.HISTORY -> WatchGlyph.TIMER
    LibraryScreen.SEARCH -> WatchGlyph.SEARCH
    LibraryScreen.STATISTICS, LibraryScreen.DETAIL -> WatchGlyph.INFO
}

@Composable
private fun SortEditor(state: LibraryUiState, model: LibraryViewModel) {
    val draft = state.sortEdit ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LibraryText(stringResource(R.string.library_sort_scope))
        LibraryText(stringResource(R.string.library_sort_preview, stringResource(sortFieldText(draft.sort.field)),
            stringResource(if (draft.sort.descending) R.string.library_descending else R.string.library_ascending)))
        for (field in LibrarySortField.entries) LibraryButton(stringResource(sortFieldText(field)), !state.sortSaving) { model.chooseSort(field) }
        LibraryButton(stringResource(R.string.library_reverse_sort), !state.sortSaving, model::toggleSortDirection)
        if (state.sortConflict) LibraryText(stringResource(R.string.prefs_conflict), error = true)
        LibraryButton(stringResource(R.string.prefs_save), !state.sortSaving && !state.sortConflict, model::saveSort)
        LibraryButton(stringResource(R.string.prefs_cancel_edit), !state.sortSaving, model::cancelSort)
    }
}

@Composable
private fun Sections(state: LibraryUiState, model: LibraryViewModel) {
    var expanded by rememberSaveable(state.page?.view?.viewId) { mutableStateOf(false) }
    LibraryButton(stringResource(R.string.library_index), state.canPlay) { expanded = !expanded }
    if (expanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (section in state.sections) LibraryButton(pluralStringResource(R.plurals.library_group_count,
            libraryPluralQuantity(section.count), section.key, section.count), state.canPlay) {
            expanded = false
            model.jumpSection(section)
        }
    }
}

@Composable
private fun TrackPair(tracks: List<LibraryTrack>, state: LibraryUiState, model: LibraryViewModel, first: Boolean,
    pending: Boolean, onPlay: (LibraryQueueCommand) -> Unit) {
    val measurer = rememberTextMeasurer()
    val label = stringResource(R.string.library_grid_measure)
    val style = MaterialTheme.typography.bodyLarge
    val textWidth = with(LocalDensity.current) { measurer.measure(AnnotatedString(label), style = style, maxLines = 1).size.width.toDp() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cellWidth = (maxWidth - 8.dp) / 2
        val allowsGrid = cellWidth >= maxOf(48.dp, textWidth + 16.dp)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (first && !allowsGrid) LibraryText(stringResource(R.string.library_grid_fallback))
            if (allowsGrid) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (track in tracks) Box(Modifier.weight(1f)) {
                    TrackCard(track, state.preferences.artworkReadPath, state.canPlay && !pending, grid = true,
                        artworkRevision = state.artworkRevision, onDetail = { model.openDetail(track) }) {
                        model.preparePlay(track.trackKey, onCommit = onPlay)
                    }
                }
                if (tracks.size == 1) Box(Modifier.weight(1f))
            } else for (track in tracks) TrackCard(track, state.preferences.artworkReadPath, state.canPlay && !pending,
                artworkRevision = state.artworkRevision, onDetail = { model.openDetail(track) }) {
                model.preparePlay(track.trackKey, onCommit = onPlay)
            }
        }
    }
}

@Composable
private fun TrackCard(track: LibraryTrack, path: ArtworkReadPath, enabled: Boolean, grid: Boolean = false,
    artworkRevision: Long = 0L, onDetail: () -> Unit, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WatchContentRow(onClick = onClick, enabled = enabled) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (grid) {
                    TrackArtwork(track, path, revision = artworkRevision)
                    TrackLabel(track)
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TrackArtwork(track, path, revision = artworkRevision)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { TrackLabel(track) }
                }
                if (track.availability != LibraryAvailability.AVAILABLE) LibraryText(stringResource(availabilityText(track.availability)))
                if (track.metadataIssue != null) LibraryText(stringResource(R.string.library_metadata_unreadable))
            }
        }
        LibraryButton(stringResource(R.string.library_open_detail), enabled, onDetail)
        FileSelectionTrackChoice(track)
    }
}

@Composable
private fun TrackLabel(track: LibraryTrack) {
    Text(track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
    Text(track.displayArtist ?: stringResource(R.string.library_unknown_artist), style = MaterialTheme.typography.bodyMedium,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    LibraryText(track.metadata.durationMs?.let(::formatDuration) ?: stringResource(R.string.probe_unknown_duration))
}

@Composable
internal fun TrackArtwork(track: LibraryTrack, path: ArtworkReadPath, modifier: Modifier = Modifier,
    revision: Long = 0L, size: Dp = 56.dp, visible: Boolean = true, cornerRadius: Dp = 8.dp) {
    val app = LocalContext.current.applicationContext as MeloXApplication
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var lease by remember(track.trackKey, track.location, path, revision) { mutableStateOf<ArtworkLease?>(null) }
    LaunchedEffect(track.trackKey, track.location, path, revision, lifecycle, visible) {
        if (!visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var acquired: ArtworkLease? = null
            try {
                val location = track.location ?: return@repeatOnLifecycle
                val descriptor = app.library.resolveLocalRead(track.trackKey, location.locationId, location.contentRevision)
                acquired = app.artworks.acquire(descriptor, path)
                currentCoroutineContext().ensureActive()
                lease = acquired
                awaitCancellation()
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { /* A stable local placeholder remains available; audio never waits for artwork. */ }
            finally { if (lease === acquired) lease = null; acquired?.close() }
        }
    }
    val description = stringResource(R.string.library_artwork, track.title)
    Box(modifier.size(size).clip(RoundedCornerShape(cornerRadius)).watchPlaybackArtwork(lease, visible)
        .watchHeaderBackdropChanges().background(LocalWatchThemeColors.current.raised)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        val image = lease?.bitmap
        if (image == null) Text("♪", style = MaterialTheme.typography.titleLarge)
        else Image(image.asImageBitmap(), contentDescription = null, modifier = Modifier.size(size), contentScale = ContentScale.Crop)
    }
}

private fun LazyListScope.detailContent(state: LibraryUiState, model: LibraryViewModel, sources: SourcesViewModel,
    pending: Boolean, onPlay: (LibraryQueueCommand) -> Unit, playlistEntry: PlaylistEntryUiState,
    playlistEntryModel: PlaylistEntryViewModel, onPlaylists: () -> Unit,
    onAddToPlaylist: (LibraryViewToken, TrackKey?, String?) -> Unit) {
    val track = state.detail
    if (track == null) { item { LibraryText(stringResource(R.string.library_detail_missing)) }; return }
    item(key = "library:detail-art") {
        TrackArtwork(track, state.preferences.artworkReadPath, revision = state.artworkRevision,
            size = watchSpacing(82.dp), cornerRadius = watchSpacing(12.dp))
    }
    item { LibraryText(track.title, primary = true) }
    item(key = "library:detail-play") {
        LibraryButton(stringResource(R.string.library_play_selected), state.canPlay && !pending) {
            model.preparePlay(track.trackKey, onCommit = onPlay)
        }
    }
    item(key = "library:detail-next") {
        LibraryButton(stringResource(R.string.library_insert_next), state.canPlay && !pending) {
            model.preparePlay(track.trackKey, LibraryQueueAction.INSERT_NEXT, onPlay)
        }
    }
    item(key = "library:detail-file-actions") { FileTrackActions(track, state.page?.view?.revision ?: 0L) }
    if (track.cueReference == null && track.availability != LibraryAvailability.REMOVED) item(key = "library:detail-relink") {
        LibraryButton(stringResource(R.string.library_relink_title), !pending) {
            sources.beginRelink(track.trackKey, track.title)
            model.show(LibraryScreen.SOURCES)
        }
    }
    item { LibraryText(stringResource(R.string.library_display_artist_value, track.displayArtist ?: stringResource(R.string.library_unknown_artist))) }
    item { LibraryText(stringResource(R.string.library_display_album_value, track.displayAlbum ?: stringResource(R.string.library_unknown_album))) }
    item { LibraryText(stringResource(R.string.library_file_value, track.filename)) }
    item { LibraryText(stringResource(R.string.library_artist_value, track.metadata.artist ?: stringResource(R.string.library_unknown_artist))) }
    items(track.metadata.artists.withIndex().toList(), key = { "artist-value:${it.index}" }) { artist -> LibraryText(artist.value) }
    item { LibraryText(stringResource(R.string.library_album_value, track.metadata.album ?: stringResource(R.string.library_unknown_album))) }
    item { LibraryText(stringResource(R.string.library_album_artist_value, track.metadata.albumArtist ?: stringResource(R.string.library_unknown_artist))) }
    item { LibraryText(stringResource(R.string.library_duration_value, track.metadata.durationMs?.let(::formatDuration) ?: stringResource(R.string.probe_unknown_duration))) }
    item { LibraryText(stringResource(R.string.library_format_value, track.metadata.mimeType ?: stringResource(R.string.library_unknown))) }
    item { LibraryText(stringResource(R.string.library_disc_track, track.metadata.discNumber?.toString() ?: "—", track.metadata.trackNumber?.toString() ?: "—")) }
    item { LibraryText(stringResource(R.string.library_added_value, formatDate(track.firstAddedEpochMs))) }
    item { LibraryText(stringResource(availabilityText(track.availability))) }
    item { LibraryText(stringResource(R.string.library_listening_value, track.playCount, formatDuration(track.listeningMs))) }
    if (track.metadataIssue != null) item { LibraryText(stringResource(R.string.library_metadata_unreadable), error = true) }
    item(key = "library:detail-playlist-actions") {
        PlaylistTrackControls(playlistEntry, playlistEntryModel, onAdd = {
            state.page?.view?.let { view -> onAddToPlaylist(view, track.trackKey, track.title) }
        }, onPlaylists = onPlaylists, canAdd = state.canPlay)
    }
    if (track.sourceId != null && track.nodeId != null) item {
        LibraryButton(stringResource(R.string.library_exclude_file), true) { sources.excludeTrack(track.sourceId, track.nodeId) }
    }
}

@Composable
private fun ArtworkRefreshControls(state: LibraryUiState, model: LibraryViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.artworkPreparing) LibraryText(stringResource(R.string.library_reading))
        state.artworkSourceIssue?.let { LibraryText(stringResource(sourceIssueText(it)), error = true) }
        state.artworkRefreshPreview?.let { preview ->
            LibraryText(pluralStringResource(R.plurals.library_artwork_refresh_confirmation,
                preview.targets.size, preview.targets.size))
            LibraryButton(stringResource(R.string.library_artwork_refresh_confirm), true, model::confirmArtworkRefresh)
            LibraryButton(stringResource(R.string.probe_cancel), true, model::cancelArtworkPreview)
        }
        state.artworkRefresh?.let { refresh ->
            val label = when (refresh.phase) {
                ArtworkRefreshPhase.RUNNING -> R.string.library_artwork_refresh_running
                ArtworkRefreshPhase.STOPPING -> R.string.library_stopping
                ArtworkRefreshPhase.COMPLETED -> R.string.library_artwork_refresh_completed
                ArtworkRefreshPhase.CANCELLED -> R.string.library_cancelled
                ArtworkRefreshPhase.PAUSED_BACKGROUND -> R.string.library_artwork_refresh_background
                ArtworkRefreshPhase.FAILED -> R.string.library_artwork_refresh_failed
            }
            LibraryText(stringResource(label))
            LibraryText(stringResource(R.string.library_artwork_refresh_counts,
                refresh.processed, refresh.total, refresh.updated, refresh.missing, refresh.failed))
            if (refresh.phase == ArtworkRefreshPhase.RUNNING) LibraryButton(stringResource(R.string.probe_cancel), true, model::cancelArtworkRefresh)
        }
    }
}

@Composable
internal fun LibraryText(text: String, primary: Boolean = false, error: Boolean = false) {
    Text(text, modifier = Modifier.fillMaxWidth(),
        style = if (primary) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else if (primary) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
}

// Android selects plurals with Int. Saturation preserves en/zh categories; formatting keeps the full Long.
internal fun libraryPluralQuantity(count: Long): Int = count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

@Composable
internal fun LibraryButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    WatchActionRow(label, enabled, onClick = onClick)
}

internal fun libraryPageTitle(state: LibraryUiState): Int = when (state.level) {
    LibraryLevel.ROOT -> R.string.watch_settings_library
    LibraryLevel.LOCAL_HOME -> R.string.library_title
    LibraryLevel.BROWSE -> libraryScreenTitle(state.screen)
}

internal fun libraryScreenTitle(screen: LibraryScreen): Int = when (screen) {
    LibraryScreen.ALL -> R.string.library_all
    LibraryScreen.SEARCH -> R.string.library_search
    LibraryScreen.ALBUMS -> R.string.library_albums
    LibraryScreen.ARTISTS -> R.string.library_artists
    LibraryScreen.FOLDERS -> R.string.library_folders
    LibraryScreen.RECENT -> R.string.library_recent
    LibraryScreen.DETAIL -> R.string.library_detail
    LibraryScreen.SOURCES -> R.string.library_sources
    LibraryScreen.HISTORY -> R.string.library_history
    LibraryScreen.STATISTICS -> R.string.library_statistics
}

internal fun libraryIssueText(issue: LibraryIssue): Int = when (issue) {
    LibraryIssue.BUSY -> R.string.library_busy
    LibraryIssue.CONFLICT -> R.string.library_conflict
    LibraryIssue.INVALID_INPUT -> R.string.library_invalid_input
    LibraryIssue.VIEW_EXPIRED -> R.string.library_view_expired
    LibraryIssue.SOURCE_CHANGED -> R.string.library_source_changed
    LibraryIssue.SOURCE_UNAVAILABLE -> R.string.library_source_unavailable
    LibraryIssue.PERMISSION_REVOKED -> R.string.library_permission_revoked
    LibraryIssue.FILE_MISSING -> R.string.library_file_missing
    LibraryIssue.STORAGE_FULL -> R.string.library_storage_full
    LibraryIssue.STORAGE_UNAVAILABLE -> R.string.library_storage_unavailable
    LibraryIssue.RECOVERY_REQUIRED -> R.string.library_recovery_required
    LibraryIssue.INCOMPLETE -> R.string.library_partial
}

private fun availabilityText(value: LibraryAvailability): Int = when (value) {
    LibraryAvailability.AVAILABLE -> R.string.library_available
    LibraryAvailability.UNKNOWN -> R.string.library_access_unknown
    LibraryAvailability.NEEDS_AUTHORIZATION -> R.string.library_permission_revoked
    LibraryAvailability.UNAVAILABLE -> R.string.library_source_unavailable
    LibraryAvailability.MISSING -> R.string.library_file_missing
    LibraryAvailability.REMOVED -> R.string.library_source_removed
}

private fun sortFieldText(field: LibrarySortField): Int = when (field) {
    LibrarySortField.TITLE -> R.string.library_sort_title
    LibrarySortField.ARTIST -> R.string.library_sort_artist
    LibrarySortField.ALBUM -> R.string.library_sort_album
    LibrarySortField.DURATION -> R.string.library_sort_duration
    LibrarySortField.ADDED -> R.string.library_sort_added
    LibrarySortField.FILENAME_NATURAL -> R.string.library_sort_filename
    LibrarySortField.ALBUM_TRACK -> R.string.library_sort_album_track
    LibrarySortField.PLAY_COUNT -> R.string.library_sort_play_count
    LibrarySortField.LISTENING_TIME -> R.string.library_sort_listening
}

internal fun formatDuration(milliseconds: Long): String = String.format(Locale.ROOT, "%d:%02d", milliseconds / 60_000L, milliseconds / 1000L % 60)
internal fun formatDate(milliseconds: Long): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(milliseconds))
