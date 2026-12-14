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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import io.github.onlinemo.meloxwatch.data.local.DirectPlaybackMetadata
import io.github.onlinemo.meloxwatch.model.LocalLocationReference
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLease
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshPhase
import io.github.onlinemo.meloxwatch.data.library.LibraryAvailability
import io.github.onlinemo.meloxwatch.data.library.LibraryGroupKind
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.themes.themeContrast
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.LibraryLayout
import io.github.onlinemo.meloxwatch.model.LibraryListContext
import io.github.onlinemo.meloxwatch.model.LibrarySortField
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryStatus
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryUiState
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryViewModel
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionCapsule
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceCapsuleGroup
import io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.WatchContentRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsControls
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileSelectionTrackChoice
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsUiState
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsViewModel
import io.github.onlinemo.meloxwatch.ui.fileoperations.fileTrackOperationContent
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Mirrors the early-return branches before Sources; status stays with the rendered content. */
internal fun libraryShowsSourcesContent(
    state: LibraryUiState,
    fileOperations: FileOperationsUiState?,
    hasFileOperationsModel: Boolean,
): Boolean = state.level == LibraryLevel.BROWSE && state.screen == LibraryScreen.SOURCES &&
    !(hasFileOperationsModel && fileOperations?.batch != null) &&
    !(hasFileOperationsModel && fileOperations?.single != null && !isInlineTrackDeletion(state, fileOperations))

@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.libraryContent(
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
    managementExpanded: Boolean,
    managementVisible: Boolean,
    onManagementToggle: () -> Unit,
    currentTrackKey: TrackKey? = null,
    isPlaying: Boolean = false,
    fileOperations: FileOperationsUiState? = null,
    fileOperationsModel: FileOperationsViewModel? = null,
    trackLyricsSummary: String? = null,
    trackLyricsTitle: String? = null,
    trackLyricsLoading: Boolean = false,
    onTrackLyrics: (LibraryTrack) -> Unit = { model.openDetailLyrics(it.trackKey) },
    trackLyricsContent: (LazyListScope.() -> Unit)? = null,
    trackLyricsOffset: (@Composable () -> Unit)? = null,
    trackPlaylists: LibraryTrackPlaylistsUiState? = null,
    trackPlaylistsModel: LibraryTrackPlaylistsViewModel? = null,
    hostOwnsHeader: Boolean = false,
    sourcePlaybackStatus: (LazyListScope.() -> Unit)? = null,
) {
    if (fileOperations?.batch != null && fileOperationsModel != null) {
        libraryBatchContent(fileOperations, fileOperationsModel)
        return
    }
    if (state.level == LibraryLevel.ROOT) {
        libraryRootContent(state, model, onOnline)
        return
    }
    if (state.level == LibraryLevel.LOCAL_HOME) {
        libraryLocalHomeContent(state, model, commandPending, onPlay, onPlaylists, onSourceHelp, listening, listeningModel)
        return
    }
    val compactBrowse = state.screen in setOf(LibraryScreen.ALL, LibraryScreen.RECENT, LibraryScreen.SEARCH)
    if (fileOperations?.single != null && fileOperationsModel != null && !isInlineTrackDeletion(state, fileOperations)) {
        fileTrackOperationContent(fileOperations, fileOperationsModel, hostOwnsHeader)
        return
    }
    if (state.screen == LibraryScreen.DETAIL) {
        if (libraryHasStatus(state)) item(key = "library:state") { LibraryStatus(state, model, showOverview = false) }
        if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
            item(key = "library:play-confirmation") { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
        }
        if (state.detailPanel == LibraryDetailPanel.LYRICS && trackLyricsContent != null) trackLyricsContent()
        else libraryTrackDetailContent(state, model, sourceModel, commandPending, onPlay, playlistEntry,
            playlistEntryModel, fileOperations, fileOperationsModel,
            trackLyricsSummary, trackLyricsLoading, onTrackLyrics, trackLyricsOffset, trackPlaylists, trackPlaylistsModel, trackLyricsTitle, hostOwnsHeader)
        return
    }
    if (!compactBrowse && state.screen !in setOf(LibraryScreen.SOURCES, LibraryScreen.HISTORY, LibraryScreen.STATISTICS)) item(key = "library:navigation") {
        LibraryNavigation(state, model, hostOwnsHeader)
        WatchNavigationRow(stringResource(R.string.playlist_entry_browse), WatchGlyph.QUEUE, onClick = onPlaylists)
        PlaylistEntryStatus(playlistEntry, playlistEntryModel)
        FileOperationsControls(if (state.canPlay && state.screen !in setOf(LibraryScreen.SOURCES, LibraryScreen.HISTORY,
            LibraryScreen.STATISTICS)) state.page?.view?.viewId else null)
    }
    if (state.screen == LibraryScreen.SOURCES) {
        sourcesContent(sources, sourceModel, commandPending, onPlayPreview, onChooseFile, onChooseTree, onMediaStore,
            onPermissionSettings, onSourceHelp, onSourceTransfer, sourcePlaybackStatus)
        return
    }
    if (state.screen in setOf(LibraryScreen.HISTORY, LibraryScreen.STATISTICS)) {
        listeningContent(state.screen, listening, listeningModel, model::openTrackFromHistory)
        return
    }
    if (libraryHasStatus(state)) item(key = "library:state", contentType = WatchStaticListItem) {
        LibraryStatus(state, model, showOverview = !compactBrowse)
    }
    if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
        item(key = "library:play-confirmation") { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
    }
    if (!compactBrowse && state.screen !in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS)) {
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
                enabled = !state.loading && !state.showingPreviousData && state.groupPageOwner?.isCurrent == true,
            ) { state.groupPage?.view?.let { view -> state.groupPageOwner?.let { owner -> model.openGroup(group, kind, view, owner) } } }
            group.subtitle?.let { LibraryText(it) }
        }
        item { LibraryButton(stringResource(R.string.library_next_page), !state.loading && !state.showingPreviousData &&
            state.issue == null && state.groupPage?.nextKey != null && state.groupPageOwner?.isCurrent == true) {
            state.groupPage?.view?.let { view -> state.groupPageOwner?.let { owner -> model.nextGroups(view, owner) } }
        } }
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
    val canBeginBatch = state.canPlay && fileOperationsModel != null && fileOperations?.canBeginBatch == true && !playlistEntry.addPreparing
    if (page != null) {
        if (state.group != null) item(key = "library:group:hero", contentType = WatchStaticListItem) {
            LibraryGroupHero(state)
        }
        if (compactBrowse) {
            item(key = "library:browse-actions", contentType = WatchStaticListItem) {
                if (state.group != null) LibraryGroupActions(state, model, commandPending, onPlay, onAddToPlaylist)
                else LibraryBrowseActions(state, model, commandPending, onPlay)
            }
            item(key = "library:batch") {
                WatchNavigationRow(stringResource(R.string.watch_browse_batch), WatchGlyph.QUEUE,
                    detail = stringResource(if (managementExpanded) R.string.watch_browse_batch_collapse else R.string.watch_browse_batch_detail),
                    onClick = onManagementToggle)
            }
            if (managementVisible) item(key = "library:batch-files", contentType = WatchStaticListItem) {
                FileOperationsControls(page.view.viewId.takeIf { state.canPlay }, expanded = managementExpanded, showToggle = false)
            }
            if (managementExpanded) {
                if (state.group != null) item(key = "library:group:sort") {
                    LibraryButton(stringResource(R.string.library_sort), state.preferencesWritable && !state.loading,
                        onClick = model::beginSort)
                }
                item(key = "library:batch-insert") {
                    LibraryButton(pluralStringResource(R.plurals.library_insert_all_next,
                        libraryPluralQuantity(page.view.totalCount), page.view.totalCount), state.canPlay && !commandPending) {
                        model.preparePlay(null, LibraryQueueAction.INSERT_NEXT, onPlay)
                    }
                }
                item(key = "library:batch-add") {
                    WatchNavigationRow(stringResource(R.string.watch_batch_add), WatchGlyph.PLUS,
                        detail = stringResource(R.string.watch_batch_add_detail),
                        enabled = canBeginBatch,
                        onClick = { fileOperationsModel?.beginBatchAdd(page.view) })
                }
                item(key = "library:batch-remove") {
                    WatchNavigationRow(stringResource(R.string.file_remove_index), WatchGlyph.CLOSE,
                        detail = stringResource(R.string.watch_batch_remove_detail),
                        enabled = canBeginBatch,
                        onClick = { fileOperationsModel?.beginBatchFiles(page.view, FileOperationKind.REMOVE_FROM_INDEX) })
                }
                item(key = "library:batch-delete") {
                    WatchNavigationRow(stringResource(R.string.file_delete_original), WatchGlyph.CLOSE,
                        detail = stringResource(R.string.watch_batch_delete_detail),
                        enabled = canBeginBatch,
                        onClick = { fileOperationsModel?.beginBatchFiles(page.view, FileOperationKind.DELETE_ORIGINAL) })
                }
                item(key = "library:batch-library", contentType = WatchStaticListItem) {
                    LibraryNavigation(state, model, hostOwnsHeader)
                    WatchNavigationRow(stringResource(R.string.playlist_entry_browse), WatchGlyph.QUEUE, onClick = onPlaylists)
                    PlaylistEntryStatus(playlistEntry, playlistEntryModel)
                }
                item(key = "library:batch-refresh") {
                    LibraryButton(stringResource(R.string.library_refresh_visible_artwork, state.visibleArtworkCount),
                        !state.artworkPreparing && state.visibleArtworkCount in 1..32 && !state.loading, model::prepareArtworkRefresh)
                }
            }
            if (managementExpanded || state.artworkPreparing || state.artworkRefreshPreview != null ||
                state.artworkRefresh != null || state.artworkSourceIssue != null) {
                item(key = "library:refresh-artwork", contentType = WatchStaticListItem) { ArtworkRefreshControls(state, model) }
            }
        } else {
            if (fileOperationsModel != null) item(key = "library:batch-files-entry") {
                WatchNavigationRow(stringResource(R.string.file_remove_index), WatchGlyph.CLOSE,
                    enabled = canBeginBatch,
                    onClick = { fileOperationsModel.beginBatchFiles(page.view, FileOperationKind.REMOVE_FROM_INDEX) })
                WatchNavigationRow(stringResource(R.string.file_delete_original), WatchGlyph.CLOSE,
                    enabled = canBeginBatch,
                    onClick = { fileOperationsModel.beginBatchFiles(page.view, FileOperationKind.DELETE_ORIGINAL) })
            }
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
        }
        state.sortEdit?.let { item(key = "library:sort-editor") { SortEditor(state, model) } }
        if (state.sections.isNotEmpty() && (!compactBrowse || managementExpanded)) {
            item(key = "library:index", contentType = WatchStaticListItem) { Sections(state, model) }
        }
        if (state.isArtistGroup) {
            item(key = "library:artist:albums", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.library_albums)) }
            items(state.groupPage?.groups.orEmpty(), key = { "artist-album:${it.key}" }) { album ->
                WatchNavigationRow(album.title ?: stringResource(R.string.library_unknown_album), WatchGlyph.ALBUM,
                    detail = pluralStringResource(R.plurals.playlist_track_count, libraryPluralQuantity(album.trackCount), album.trackCount),
                    enabled = !state.loading && !state.showingPreviousData && state.issue == null && state.groupPageOwner?.isCurrent == true,
                    onClick = { state.groupPage?.view?.let { view -> state.groupPageOwner?.let { owner ->
                        model.openGroup(album, LibraryGroupKind.ALBUM, view, owner)
                    } } })
            }
            if (state.groupPage?.nextKey != null) item(key = "library:artist:more-albums") {
                LibraryButton(stringResource(R.string.watch_artist_more_albums), !state.loading && !state.showingPreviousData &&
                    state.issue == null && state.groupPageOwner?.isCurrent == true) {
                    state.groupPage?.view?.let { view -> state.groupPageOwner?.let { owner -> model.nextGroups(view, owner) } }
                }
            }
            item(key = "library:artist:songs", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_group_songs)) }
        }
        if (page.tracks.isEmpty() && !state.loading && state.issue == null) item {
            LibraryText(stringResource(if (state.screen == LibraryScreen.SEARCH) R.string.library_search_no_results else R.string.library_empty))
        }
        if (state.layout == LibraryLayout.GRID) {
            items(page.tracks.chunked(2), key = { "pair:${it.first().trackKey.trackId}" }) { pair ->
                TrackPair(pair, state, model, pair.first() == page.tracks.firstOrNull(), commandPending,
                    currentTrackKey, isPlaying, onPlay)
            }
        } else {
            itemsIndexed(page.tracks, key = { _, track -> "track:${track.trackKey.providerId}:${track.trackKey.trackId}" }) { index, track ->
                CompactTrackRow(track, state.canPlay && !commandPending,
                    detailEnabled = state.canPlay,
                    current = track.trackKey == currentTrackKey, playing = isPlaying,
                    favorite = state.projectedFavorite(track),
                    ordinal = when {
                        state.screen == LibraryScreen.RECENT -> null
                        state.context == LibraryListContext.ALBUM -> track.metadata.trackNumber?.takeIf { it > 0 }?.toLong()
                            ?: (state.pageStart + index + 1L)
                        else -> state.pageStart + index + 1L
                    },
                    onDetail = { model.openDetail(track) }) {
                    model.preparePlay(track.trackKey, onCommit = onPlay)
                }
            }
        }
        item(key = "library:page-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (page.tracks.isNotEmpty()) LibraryText(stringResource(
                    R.string.library_page_range, state.pageStart + 1L, state.pageStart + page.tracks.size, page.view.totalCount,
                ))
                if (state.hasPrevious) LibraryButton(stringResource(R.string.library_previous_page), true, model::previousPage)
                if (state.hasNext) LibraryButton(stringResource(R.string.library_next_page), true, model::nextPage)
                if (compactBrowse) LibraryText(stringResource(R.string.watch_browse_footer))
            }
        }
    }
}

@Composable
private fun LibraryGroupHero(state: LibraryUiState) {
    val group = state.group ?: return
    val colors = LocalWatchThemeColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = watchSpacing(18.dp), vertical = watchSpacing(8.dp)),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (group.kind == LibraryGroupKind.ARTIST) Box(Modifier.size(watchSpacing(82.dp)).clip(CircleShape)
            .background(colors.accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            WatchSymbol(WatchGlyph.ARTIST, colors.accent, Modifier.size(watchSpacing(30.dp)))
        } else state.page?.tracks?.firstOrNull()?.let { track ->
            TrackArtwork(track, state.preferences.artworkReadPath, revision = state.artworkRevision,
                size = watchSpacing(82.dp), cornerRadius = watchSpacing(8.dp))
        }
        WatchText(group.title?.takeIf { it.isNotBlank() } ?: stringResource(if (group.kind == LibraryGroupKind.ARTIST)
            R.string.library_unknown_artist else R.string.library_unknown_album), Modifier.fillMaxWidth(), primary = true,
            textAlign = TextAlign.Center)
        val count = state.page?.view?.totalCount ?: return@Column
        val tracks = pluralStringResource(R.plurals.playlist_track_count, libraryPluralQuantity(count), count)
        WatchText(listOfNotNull(group.subtitle.takeIf { group.kind == LibraryGroupKind.ALBUM }, tracks).joinToString(" · "),
            Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}

@Composable
private fun LibraryGroupActions(state: LibraryUiState, model: LibraryViewModel, pending: Boolean,
    onPlay: (LibraryQueueCommand) -> Unit, onAdd: (LibraryViewToken, TrackKey?, String?) -> Unit) {
    val page = state.page ?: return
    val group = state.group ?: return
    val playLabel = stringResource(R.string.watch_browse_play)
    val shuffleLabel = stringResource(R.string.watch_browse_shuffle)
    val addLabel = stringResource(R.string.watch_track_playlists)
    val enabled = state.canPlay && !pending
    val play: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(playLabel, WatchGlyph.PLAY,
        { model.preparePlay(null, LibraryQueueAction.REPLACE_COMPLETE_LIST, onPlay) }, modifier, enabled) }
    val shuffle: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(shuffleLabel, WatchGlyph.SHUFFLE,
        { model.preparePlay(null, LibraryQueueAction.REPLACE_SHUFFLED_LIST, onPlay) }, modifier, enabled) }
    val add: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(addLabel, WatchGlyph.PLUS,
        { onAdd(page.view, null, group.title) }, modifier, enabled) }
    Box(Modifier.fillMaxWidth().padding(horizontal = watchSpacing(4.dp), vertical = watchSpacing(8.dp))) {
        if (group.kind == LibraryGroupKind.ARTIST) WatchReferenceCapsuleGroup(listOf(playLabel, shuffleLabel), listOf(play, shuffle))
        else WatchReferenceCapsuleGroup(listOf(playLabel, shuffleLabel, addLabel), listOf(play, shuffle, add))
    }
}

internal fun isInlineTrackDeletion(state: LibraryUiState, files: FileOperationsUiState?): Boolean =
    state.screen == LibraryScreen.DETAIL && state.detailPanel == LibraryDetailPanel.TRACK && state.detailSection == LibraryDetailSection.MORE &&
        files?.single?.kind == FileOperationKind.DELETE_ORIGINAL && files.single.track.trackKey == state.detail?.trackKey

/** The unified search uses the same durable view and queue confirmation, with a compact result surface. */
internal fun LazyListScope.librarySearchResults(
    state: LibraryUiState,
    model: LibraryViewModel,
    commandPending: Boolean,
    onPlay: (LibraryQueueCommand) -> Unit,
    onDetail: (LibraryTrack) -> Unit,
    onSources: () -> Unit,
    currentTrackKey: TrackKey? = null,
    isPlaying: Boolean = false,
) {
    if (libraryHasStatus(state)) item(key = "library:state", contentType = WatchStaticListItem) {
        LibraryStatus(state, model, showOverview = false, onSources = onSources)
    }
    if (state.playPreparing || state.playDraft != null || state.playIssue != null) {
        item(key = "library:play-confirmation", contentType = WatchStaticListItem) { LibraryPlayConfirmation(state, model, commandPending, onPlay) }
    }
    val page = state.page ?: return
    if (page.tracks.isEmpty() && !state.loading && state.issue == null) item {
        LibraryText(stringResource(R.string.library_search_no_results))
    }
    itemsIndexed(page.tracks, key = { _, track -> "track:${track.trackKey.providerId}:${track.trackKey.trackId}" }) { index, track ->
        CompactTrackRow(track, state.canPlay && !commandPending,
            detailEnabled = state.canPlay,
            current = track.trackKey == currentTrackKey, playing = isPlaying,
            favorite = state.projectedFavorite(track),
            ordinal = state.pageStart + index + 1L, onDetail = { onDetail(track) }) {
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
    val fonts = LocalWatchThemeFonts.current
    val compactText = LocalDensity.current.fontScale <= 1f
    val overview = state.overview
    val connect = overview?.visibleTracks == 0L
    val connectLabel = if (connect) stringResource(R.string.library_hub_connect) else null
    val connectStyle = TextStyle(fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
        fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 17.sp)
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
        Column(modifier, verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
            Text(stringResource(R.string.library_title), color = colors.text,
                style = connectStyle.copy(fontSize = 16.sp, lineHeight = 20.sp),
                maxLines = if (compactText) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            val subtitle = when {
                state.loading -> stringResource(R.string.library_loading)
                connect -> stringResource(R.string.library_hub_connect_subtitle)
                overview != null -> stringResource(R.string.library_hub_counts, overview.visibleTracks, overview.sourceCount)
                else -> null
            }
            if (subtitle != null) Text(subtitle, color = colors.secondary,
                style = connectStyle,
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
        val playLabel = stringResource(R.string.online_play_all)
        val shuffleLabel = stringResource(R.string.watch_browse_shuffle)
        val playActionLabel = stringResource(R.string.library_play_all, page.view.totalCount)
        val shuffleActionLabel = stringResource(R.string.watch_browse_shuffle_action)
        val enabled = state.canPlay && !commandPending
        val play: @Composable (Modifier) -> Unit = { modifier ->
            WatchActionCapsule(playLabel, WatchGlyph.PLAY,
                { model.preparePlay(null, onCommit = onPlay) }, modifier, enabled, actionLabel = playActionLabel)
        }
        val shuffle: @Composable (Modifier) -> Unit = { modifier ->
            WatchActionCapsule(shuffleLabel, WatchGlyph.SHUFFLE,
                { model.preparePlay(null, LibraryQueueAction.REPLACE_SHUFFLED_LIST, onPlay) }, modifier, enabled,
                actionLabel = shuffleActionLabel)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = watchSpacing(4.dp)).padding(bottom = watchSpacing(8.dp))) {
            WatchReferenceCapsuleGroup(listOf(playLabel, shuffleLabel), listOf(play, shuffle))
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
        WatchNavigationRow(stringResource(R.string.help_core), WatchGlyph.HELP, onClick = onSourceHelp)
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
    state.favoriteProjectionIssue != null || (state.screen == LibraryScreen.SEARCH && state.searchIdle)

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
        state.favoriteProjectionIssue?.let { LibraryText(stringResource(libraryIssueText(it)), error = true) }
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
private fun LibraryBrowseActions(state: LibraryUiState, model: LibraryViewModel, pending: Boolean,
    onPlay: (LibraryQueueCommand) -> Unit) {
    val page = state.page ?: return
    val fonts = LocalWatchThemeFonts.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val sort = state.sortEdit?.sort ?: page.view.sort
    val labels = listOf(stringResource(R.string.watch_browse_play), stringResource(R.string.watch_browse_shuffle),
        stringResource(if (state.screen == LibraryScreen.RECENT) R.string.watch_browse_recent else sortFieldText(sort.field)))
    val actionLabels = listOf(stringResource(R.string.library_play_all, page.view.totalCount),
        stringResource(R.string.watch_browse_shuffle_action), stringResource(R.string.library_sort))
    val glyphs = listOf(WatchGlyph.PLAY, WatchGlyph.SHUFFLE, WatchGlyph.SORT)
    val enabled = listOf(state.canPlay && !pending, state.canPlay && !pending,
        state.preferencesWritable && !state.loading && !state.sortSaving)
    val actions = listOf<() -> Unit>(
        { model.preparePlay(null, LibraryQueueAction.REPLACE_COMPLETE_LIST, onPlay) },
        { model.preparePlay(null, LibraryQueueAction.REPLACE_SHUFFLED_LIST, onPlay) },
        { if (state.sortEdit == null) model.beginSort() else model.cancelSort() })
    val style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold,
        fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 16.8.sp, letterSpacing = 0.1.sp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = watchSpacing(6.dp)
        val layouts = labels.map { measurer.measure(AnnotatedString(it), style, maxLines = 1) }
        val widths = layouts.mapIndexed { index, layout ->
            with(density) { layout.size.width.toDp() } + watchSpacing(if (index == 0) 18.dp else 19.dp) }
        val cellWidth = (maxWidth - watchSpacing(8.dp) - gap * 2) / 3f
        val fitsHeight = layouts.all { with(density) { it.size.height.toDp() } <= watchSpacing(36.dp) }
        if (cellWidth >= 48.dp && widths.all { it <= cellWidth } && fitsHeight) {
            Row(Modifier.fillMaxWidth().padding(horizontal = watchSpacing(4.dp)).padding(bottom = watchSpacing(8.dp)),
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                repeat(3) { index ->
                    io.github.onlinemo.meloxwatch.ui.watch.WatchActionCapsule(labels[index], glyphs[index], actions[index],
                        Modifier.width(cellWidth), enabled[index], selected = index == 2 && state.sortEdit != null,
                        actionLabel = actionLabels[index])
                }
            }
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(3) { index -> LibraryButton(actionLabels[index], enabled[index], actions[index]) }
        }
    }
}

@Composable
private fun LibraryPlayConfirmation(
    state: LibraryUiState, model: LibraryViewModel, pending: Boolean, onPlay: (LibraryQueueCommand) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.playPreparing) LibraryText(stringResource(R.string.library_preparing_play))
        state.playIssue?.let { LibraryText(stringResource(libraryIssueText(it)), error = true) }
        if (state.playIssue == LibraryIssue.VIEW_EXPIRED) {
            LibraryButton(stringResource(R.string.library_reload), !pending && state.canReload && !state.playPreparing, model::reload)
        }
        state.playDraft?.let { draft ->
            val command = draft.command
            val submitted = draft.submittedAction
            val canConfirm = !pending && state.canPlay
            if (submitted == null) LibraryText(stringResource(R.string.library_play_choice), primary = true)
            draft.selectedTitle?.let { LibraryText(it, primary = true) }
            val oldCount = pluralStringResource(R.plurals.queue_entry_count, libraryPluralQuantity(draft.previousCount), draft.previousCount)
            val newCount = pluralStringResource(R.plurals.playlist_track_count, libraryPluralQuantity(command.viewCount), command.viewCount)
            if (submitted == LibraryQueueAction.REPLACE_SHUFFLED_LIST || submitted == LibraryQueueAction.REPLACE_SHUFFLE_POOL) {
                LibraryText(stringResource(R.string.watch_browse_shuffle_impact, oldCount, newCount))
            } else if (submitted == null || submitted == LibraryQueueAction.REPLACE_COMPLETE_LIST) {
                LibraryText(stringResource(R.string.library_replace_impact, oldCount, newCount, (command.selectedOriginalOrder ?: 0L) + 1L))
            }
            val inserted = if (command.selected == null) command.viewCount else 1L
            if (submitted == null || submitted == LibraryQueueAction.INSERT_AND_PLAY || submitted == LibraryQueueAction.INSERT_NEXT) {
                LibraryText(pluralStringResource(R.plurals.library_insert_impact, libraryPluralQuantity(inserted), inserted))
            }
            if (submitted != null) {
                LibraryButton(stringResource(R.string.watch_browse_retry_operation), canConfirm) {
                    model.confirmPlay(submitted, onPlay)
                }
            } else {
                LibraryButton(stringResource(R.string.prefs_song_tap_insert), canConfirm) {
                    model.confirmPlay(LibraryQueueAction.INSERT_AND_PLAY, onPlay)
                }
                LibraryButton(stringResource(R.string.prefs_song_tap_replace), canConfirm) {
                    model.confirmPlay(LibraryQueueAction.REPLACE_COMPLETE_LIST, onPlay)
                }
                LibraryButton(stringResource(R.string.library_insert_next), canConfirm) {
                    model.confirmPlay(LibraryQueueAction.INSERT_NEXT, onPlay)
                }
            }
        }
        LibraryButton(stringResource(R.string.probe_cancel), !pending, model::cancelPlay)
    }
}

@Composable
internal fun LibraryNavigation(state: LibraryUiState, model: LibraryViewModel, hostOwnsHeader: Boolean = false) {
    val keyboard = LocalSoftwareKeyboardController.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!hostOwnsHeader) {
            WatchNavigationRow(stringResource(if (state.browseParent == LibraryLevel.ROOT)
                R.string.watch_settings_library else R.string.library_hub_back), WatchGlyph.LIBRARY, onClick = model::showBrowseHome)
            WatchSectionTitle(stringResource(libraryScreenTitle(state.screen)))
        }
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

private fun LibraryUiState.projectedFavorite(track: LibraryTrack): Boolean? {
    val page = page ?: return null
    return track.favorite.takeIf { !showingPreviousData && favoriteProjectionIssue == null &&
        page.favoriteSnapshot == overview?.favoriteSnapshot }
}

@Composable
private fun TrackPair(tracks: List<LibraryTrack>, state: LibraryUiState, model: LibraryViewModel, first: Boolean,
    pending: Boolean, currentTrackKey: TrackKey?, isPlaying: Boolean, onPlay: (LibraryQueueCommand) -> Unit) {
    val listItemKey = "pair:${tracks.first().trackKey.trackId}"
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
                        detailEnabled = state.canPlay, current = track.trackKey == currentTrackKey, playing = isPlaying,
                        favorite = state.projectedFavorite(track), listItemKey = listItemKey,
                        artworkRevision = state.artworkRevision, onDetail = { model.openDetail(track) }) {
                        model.preparePlay(track.trackKey, onCommit = onPlay)
                    }
                }
                if (tracks.size == 1) Box(Modifier.weight(1f))
            } else for (track in tracks) TrackCard(track, state.preferences.artworkReadPath, state.canPlay && !pending,
                detailEnabled = state.canPlay, current = track.trackKey == currentTrackKey, playing = isPlaying,
                favorite = state.projectedFavorite(track), listItemKey = listItemKey,
                artworkRevision = state.artworkRevision, onDetail = { model.openDetail(track) }) {
                model.preparePlay(track.trackKey, onCommit = onPlay)
            }
        }
    }
}

/** Compact rows retain the existing view commands; detail remains a separate standard long-click action. */
@Composable
private fun CompactTrackRow(track: LibraryTrack, enabled: Boolean,
    detailEnabled: Boolean, ordinal: Long?, current: Boolean, playing: Boolean, favorite: Boolean?,
    onDetail: () -> Unit, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val lead = ordinal?.toString() ?: track.metadata.trackNumber?.toString() ?: "♪"
    val trailingValue = if (ordinal == null) {
        val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
        val dateFormat = remember(locale) {
            java.text.SimpleDateFormat(if (locale.language == "zh") "M月d日"
                else android.text.format.DateFormat.getBestDateTimePattern(locale, "Md"), locale)
        }
        if (track.firstAddedEpochMs > 0L) dateFormat.format(java.util.Date(track.firstAddedEpochMs)) else "--"
    } else track.metadata.durationMs?.let(::formatDuration) ?: "--:--"
    val favoriteLabel = stringResource(R.string.watch_menu_favorited)
    val unavailable = track.availability != LibraryAvailability.AVAILABLE
    val subtitle = when {
        unavailable -> stringResource(availabilityText(track.availability))
        track.metadataIssue != null -> stringResource(R.string.library_metadata_unreadable)
        else -> "${track.displayArtist ?: stringResource(R.string.library_unknown_artist)} · ${track.displayAlbum ?: stringResource(R.string.library_unknown_album)}"
    }
    val titleStyle = TextStyle(fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
        fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp)
    val subtitleStyle = titleStyle.copy(fontSize = 14.sp, lineHeight = 17.sp)
    val numberStyle = subtitleStyle.copy(fontFeatureSettings = "tnum")
    val detailLabel = stringResource(R.string.library_open_detail)
    val clickLabel = stringResource(if (enabled && !unavailable) R.string.library_play_selected else R.string.library_open_detail)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val round = io.github.onlinemo.meloxwatch.ui.watch.LocalWatchListRound.current ?:
            (LocalConfiguration.current.isScreenRound || LocalWatchRowEdgeContext.current != null)
        val horizontal = minOf(watchSpacing(if (round) 12.dp else 13.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(8.dp)
        val leadWidth = maxOf(watchSpacing(20.dp), with(density) {
            measurer.measure(AnnotatedString(lead), numberStyle, maxLines = 1).size.width.toDp()
        })
        val valueWidth = with(density) {
            measurer.measure(AnnotatedString(trailingValue), numberStyle, maxLines = 1).size.width.toDp()
        }
        val favoriteSize = watchSpacing(11.dp)
        val favoriteWidth = if (favorite == true) favoriteSize + gap else 0.dp
        val textWidth = maxWidth - horizontal * 2 - leadWidth - valueWidth - favoriteWidth - gap * 2
        val textGap = watchSpacing(1.dp)
        val rowHeight = maxOf(48.dp, watchSpacing(56.dp))
        val contentHeight = with(density) { (rowHeight - watchSpacing(16.dp)).roundToPx() }
        val minimumTextWidth = with(density) {
            measurer.measure(AnnotatedString("…"), titleStyle, maxLines = 1).size.width.toDp()
        }
        val textHeight = if (textWidth >= minimumTextWidth) {
            val textConstraints = Constraints(maxWidth = with(density) { textWidth.roundToPx() })
            measurer.measure(AnnotatedString(track.title), titleStyle, maxLines = 1,
                overflow = TextOverflow.Ellipsis, constraints = textConstraints).size.height +
                measurer.measure(AnnotatedString(subtitle), subtitleStyle, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, constraints = textConstraints).size.height +
                with(density) { textGap.roundToPx() }
        } else Int.MAX_VALUE
        val compact = textWidth >= minimumTextWidth && textHeight <= contentHeight
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WatchContentRow(enabled = enabled || detailEnabled, plain = true,
                onClickLabel = clickLabel, onLongClickLabel = detailLabel,
                onLongClick = if (detailEnabled) onDetail else null,
                onClick = { if (enabled && !unavailable) onClick() else if (detailEnabled) onDetail() }) {
                if (compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (current) io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackMark(playing, colors.accent,
                        "track:${track.trackKey.providerId}:${track.trackKey.trackId}", Modifier.width(leadWidth).height(watchSpacing(15.dp)))
                    else Text(lead, Modifier.width(leadWidth), style = numberStyle, maxLines = 1,
                        textAlign = TextAlign.Center, color = if (unavailable) MaterialTheme.colorScheme.error else colors.secondary)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(textGap)) {
                        Text(track.title, style = titleStyle, color = if (current) colors.accent else colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, style = subtitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (unavailable || track.metadataIssue != null) MaterialTheme.colorScheme.error else colors.secondary)
                    }
                    if (favorite == true) io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol(
                        WatchGlyph.HEART_FILLED, colors.accent, Modifier.size(favoriteSize).semantics { contentDescription = favoriteLabel })
                    Text(trailingValue, style = numberStyle, color = colors.secondary, maxLines = 1)
                } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(textGap)) {
                    // Narrow windows and large type retain the same text and actions in a taller row.
                    Text(lead, Modifier.fillMaxWidth(), style = numberStyle,
                        color = if (unavailable) MaterialTheme.colorScheme.error else colors.secondary)
                    if (current || favorite == true) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                        if (current) io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackMark(playing, colors.accent,
                            "track:${track.trackKey.providerId}:${track.trackKey.trackId}", Modifier.width(watchSpacing(16.dp)).height(watchSpacing(15.dp)))
                        if (favorite == true) io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol(
                            WatchGlyph.HEART_FILLED, colors.accent, Modifier.size(favoriteSize).semantics { contentDescription = favoriteLabel })
                    }
                    Text(track.title, Modifier.fillMaxWidth(), style = titleStyle, color = if (current) colors.accent else colors.text,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, Modifier.fillMaxWidth(), style = subtitleStyle,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (unavailable || track.metadataIssue != null) MaterialTheme.colorScheme.error else colors.secondary)
                    Text(trailingValue, Modifier.fillMaxWidth(), style = numberStyle, color = colors.secondary)
                }
            }
            FileSelectionTrackChoice(track)
        }
    }
}

@Composable
private fun TrackCard(track: LibraryTrack, path: ArtworkReadPath, enabled: Boolean,
    detailEnabled: Boolean, current: Boolean, playing: Boolean, favorite: Boolean?, listItemKey: String, grid: Boolean = false,
    artworkRevision: Long = 0L, onDetail: () -> Unit, onClick: () -> Unit) {
    val unavailable = track.availability != LibraryAvailability.AVAILABLE
    val detailLabel = stringResource(R.string.library_open_detail)
    val clickLabel = stringResource(if (enabled && !unavailable) R.string.library_play_selected else R.string.library_open_detail)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WatchContentRow(enabled = enabled || detailEnabled,
            onClickLabel = clickLabel, onLongClickLabel = detailLabel,
            onLongClick = if (detailEnabled) onDetail else null,
            onClick = { if (enabled && !unavailable) onClick() else if (detailEnabled) onDetail() }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (grid) {
                    TrackArtwork(track, path, revision = artworkRevision)
                    TrackLabel(track, current, playing, favorite, listItemKey)
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TrackArtwork(track, path, revision = artworkRevision)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TrackLabel(track, current, playing, favorite, listItemKey)
                    }
                }
                if (track.availability != LibraryAvailability.AVAILABLE) LibraryText(stringResource(availabilityText(track.availability)))
                if (track.metadataIssue != null) LibraryText(stringResource(R.string.library_metadata_unreadable))
            }
        }
        FileSelectionTrackChoice(track)
    }
}

@Composable
private fun TrackLabel(track: LibraryTrack, current: Boolean, playing: Boolean, favorite: Boolean?, listItemKey: String) {
    val colors = LocalWatchThemeColors.current
    val titleColor = if (current && themeContrast(colors.accent.toArgb(), colors.surface.toArgb()) >= 4.5 &&
        themeContrast(colors.accent.toArgb(), colors.pressed.toArgb()) >= 4.5) colors.accent else colors.text
    val favoriteLabel = stringResource(R.string.watch_menu_favorited)
    if (current || favorite == true) Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(watchSpacing(8.dp))) {
        if (current) io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackMark(playing, colors.accent, listItemKey,
            Modifier.width(watchSpacing(16.dp)).height(watchSpacing(15.dp)))
        if (favorite == true) WatchSymbol(WatchGlyph.HEART_FILLED, colors.accent,
            Modifier.size(watchSpacing(11.dp)).semantics { contentDescription = favoriteLabel })
    }
    Text(track.title, style = MaterialTheme.typography.bodyLarge, color = titleColor,
        maxLines = 3, overflow = TextOverflow.Ellipsis)
    Text(track.displayArtist ?: stringResource(R.string.library_unknown_artist), style = MaterialTheme.typography.bodyMedium,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    LibraryText(track.metadata.durationMs?.let(::formatDuration) ?: stringResource(R.string.probe_unknown_duration))
}

@Composable
internal fun TrackArtwork(track: LibraryTrack, path: ArtworkReadPath, modifier: Modifier = Modifier,
    revision: Long = 0L, size: Dp = 56.dp, visible: Boolean = true, cornerRadius: Dp = 8.dp) {
    LocalTrackArtwork(track.trackKey, track.location, track.title, path, modifier, revision, size, visible, cornerRadius)
}

@Composable
internal fun DirectTrackArtwork(track: DirectPlaybackMetadata, path: ArtworkReadPath, modifier: Modifier = Modifier,
    revision: Long = 0L, size: Dp = 56.dp, visible: Boolean = true, cornerRadius: Dp = 8.dp) {
    LocalTrackArtwork(track.read.trackKey, track.read.location, track.title, path, modifier, revision, size, visible, cornerRadius)
}

@Composable
private fun LocalTrackArtwork(trackKey: TrackKey, location: LocalLocationReference?, title: String, path: ArtworkReadPath,
    modifier: Modifier, revision: Long, size: Dp, visible: Boolean, cornerRadius: Dp) {
    val app = LocalContext.current.applicationContext as MeloXApplication
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var lease by remember(trackKey, location, path, revision) { mutableStateOf<ArtworkLease?>(null) }
    val retained = remember(trackKey, location, path, revision) { TrackArtworkDrawingPin() }
    val drawing = LocalWatchPlaybackDrawing.current
    val workVisible = visible && !drawing
    // The composition pins existing pixels before cancelling their issuing coroutine.
    if (visible && drawing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) retained.capture(lease)
    else if (!visible || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || lease != null && lease !== retained.lease) retained.close()
    DisposableEffect(retained, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) retained.close()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); retained.close() }
    }
    LaunchedEffect(trackKey, location, path, revision, lifecycle, workVisible) {
        if (!workVisible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var acquired: ArtworkLease? = null
            try {
                val selected = location ?: return@repeatOnLifecycle
                val descriptor = app.resolvePlaybackRead(trackKey, selected.locationId, selected.contentRevision)
                acquired = app.artworks.acquire(descriptor, path)
                currentCoroutineContext().ensureActive()
                lease = acquired
                awaitCancellation()
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { /* A stable local placeholder remains available; audio never waits for artwork. */ }
            finally { if (lease === acquired) lease = null; acquired?.close() }
        }
    }
    val display = lease ?: retained.lease
    val description = stringResource(R.string.library_artwork, title)
    Box(modifier.size(size).clip(RoundedCornerShape(cornerRadius)).watchPlaybackArtwork(display, workVisible)
        .watchHeaderBackdropChanges().background(LocalWatchThemeColors.current.raised)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        val image = display?.bitmap
        if (image == null) io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol(WatchGlyph.MUSIC,
            LocalWatchThemeColors.current.text, Modifier.size(size * 0.42f))
        else Image(image.asImageBitmap(), contentDescription = null, modifier = Modifier.size(size), contentScale = ContentScale.Crop)
    }
}

/** One additional pin retains decoded pixels; it never owns a reader, decoder or second bitmap. */
private class TrackArtworkDrawingPin : AutoCloseable {
    var lease by mutableStateOf<ArtworkLease?>(null)
        private set
    private var pin: AutoCloseable? = null
    fun capture(current: ArtworkLease?) {
        if (current == null || current === lease) return
        val next = current.retain() ?: return
        close()
        lease = current
        pin = next
    }
    override fun close() {
        lease = null
        pin?.close()
        pin = null
    }
}


@Composable
private fun ArtworkRefreshControls(state: LibraryUiState, model: LibraryViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.artworkPreparing) LibraryText(stringResource(R.string.library_reading))
        state.artworkSourceIssue?.let { LibraryText(stringResource(sourceIssueText(it)), error = true) }
        state.artworkRefreshPreview?.let { preview ->
            LibraryText(pluralStringResource(R.plurals.library_artwork_refresh_confirmation,
                libraryPluralQuantity(preview.total), preview.total))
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
    WatchText(text, primary = primary, error = error)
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
    LibraryLevel.BROWSE -> when {
        state.screen == LibraryScreen.ALL && state.query.albumKey != null -> R.string.library_albums
        state.isArtistGroup -> R.string.library_artists
        else -> libraryScreenTitle(state.screen)
    }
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

internal fun availabilityText(value: LibraryAvailability): Int = when (value) {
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
