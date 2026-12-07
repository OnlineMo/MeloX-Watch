package io.github.onlinemo.meloxwatch.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind
import io.github.onlinemo.meloxwatch.data.library.LibraryAvailability
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.model.LocalAccess
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistKind
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsUiState
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsViewModel
import io.github.onlinemo.meloxwatch.ui.fileoperations.inlineTrackDeletionContent
import io.github.onlinemo.meloxwatch.ui.fileoperations.canConfirmInlineDeletion
import io.github.onlinemo.meloxwatch.ui.fileoperations.deletionConfirmationText
import io.github.onlinemo.meloxwatch.ui.fileoperations.relatedLyricsOnlyRetry
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryUiState
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryViewModel
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchItemInteraction
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionCapsule
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceField
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNote
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNoteText
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceValueRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceMembershipRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceCapsuleGroup
import androidx.compose.ui.res.pluralStringResource
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing

/** All actions keep the selected Library identity; the playing queue is a separate owner. */
internal fun LazyListScope.libraryTrackDetailContent(state: LibraryUiState, model: LibraryViewModel,
    sources: SourcesViewModel, pending: Boolean, onPlay: (LibraryQueueCommand) -> Unit,
    playlistEntry: PlaylistEntryUiState, playlistModel: PlaylistEntryViewModel,
    files: FileOperationsUiState?, fileModel: FileOperationsViewModel?,
    lyricsSummary: String?, lyricsLoading: Boolean, onLyrics: (LibraryTrack) -> Unit,
    lyricsOffset: (@Composable () -> Unit)? = null,
    trackPlaylists: LibraryTrackPlaylistsUiState? = null, trackPlaylistsModel: LibraryTrackPlaylistsViewModel? = null,
    lyricsTitle: String? = null, hostOwnsHeader: Boolean = false) {
    val track = state.detail
    if (track == null) {
        item(key = "library:detail:missing", contentType = WatchStaticListItem) { WatchReferenceFoot(stringResource(R.string.library_detail_missing)) }
        return
    }
    val actionsEnabled = files?.single == null
    val inlineDeletion = files?.takeIf { isInlineTrackDeletion(state, it) }
    if (state.detailPanel == LibraryDetailPanel.DISPLAY_NAME) {
        libraryDisplayNameContent(state, model)
        return
    }
    if (trackPlaylists?.trackKey == track.trackKey && trackPlaylists.create != null && trackPlaylistsModel != null) {
        libraryTrackPlaylistCreateContent(trackPlaylists, trackPlaylistsModel, hostOwnsHeader)
        return
    }
    item(key = "library:detail:hero") {
        Column(Modifier.fillMaxWidth().padding(start = watchSpacing(18.dp), end = watchSpacing(18.dp), bottom = watchSpacing(9.dp)),
            horizontalAlignment = Alignment.CenterHorizontally) {
            TrackArtwork(track, state.preferences.artworkReadPath, revision = state.artworkRevision,
                size = watchSpacing(82.dp), cornerRadius = watchSpacing(8.dp))
            val fonts = LocalWatchThemeFonts.current
            val colors = LocalWatchThemeColors.current
            BasicText(track.title, Modifier.fillMaxWidth(), style = TextStyle(color = colors.text,
                fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold, fontSynthesis = FontSynthesis.None,
                fontSize = 16.sp, lineHeight = 20.sp, textAlign = TextAlign.Center))
            BasicText(listOf(track.displayArtist ?: stringResource(R.string.library_unknown),
                track.displayAlbum ?: stringResource(R.string.library_unknown)).joinToString(" · "),
                Modifier.fillMaxWidth().padding(top = watchSpacing(1.dp)), style = TextStyle(color = colors.secondary,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None,
                    fontSize = 12.5.sp, lineHeight = 15.sp, textAlign = TextAlign.Center))
        }
    }
    if (track.availability != LibraryAvailability.AVAILABLE || track.metadataIssue != null) item(key = "library:detail:warning", contentType = WatchStaticListItem) {
        WatchReferenceNote(stringResource(if (track.metadataIssue != null) R.string.library_metadata_unreadable else availabilityText(track.availability))) {
            WatchReferenceNoteText(stringResource(if (track.metadataIssue != null) R.string.library_metadata_unreadable else R.string.watch_track_unavailable_note))
        }
    }
    item(key = "library:detail:actions", contentType = WatchStaticListItem) {
        val canPlay = actionsEnabled && state.canPlay && track.availability == LibraryAvailability.AVAILABLE && !pending
        val exactFavorite = playlistEntry.favoriteReference?.trackKey == track.trackKey
        val playLabel = stringResource(R.string.watch_track_play)
        val favoriteLabel = stringResource(if (exactFavorite && playlistEntry.favorite == true) R.string.watch_track_favorited else R.string.watch_track_favorite)
        val lyricsLabel = stringResource(R.string.watch_track_lyrics)
        Box(Modifier.fillMaxWidth().padding(horizontal = watchSpacing(4.dp))) {
            val play: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(playLabel, WatchGlyph.PLAY,
                { model.preparePlay(track.trackKey, onCommit = onPlay) }, modifier, canPlay) }
            val favorite: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(
                favoriteLabel,
                if (exactFavorite && playlistEntry.favorite == true) WatchGlyph.HEART_FILLED else WatchGlyph.HEART,
                playlistModel::toggleFavorite, modifier, actionsEnabled && exactFavorite && playlistEntry.favorite != null && !playlistEntry.favoritePending,
                selected = exactFavorite && playlistEntry.favorite == true) }
            val lyric: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(lyricsLabel, WatchGlyph.LYRICS,
                { onLyrics(track) }, modifier, actionsEnabled && !state.loading) }
            WatchReferenceCapsuleGroup(listOf(playLabel, favoriteLabel, lyricsLabel), listOf(play, favorite, lyric))
        }
    }
    item(key = "library:detail:segments", contentType = WatchStaticListItem) {
        DetailSections(state.detailSection, actionsEnabled) { model.chooseDetailSection(track.trackKey, it) }
    }
    when (state.detailSection) {
        LibraryDetailSection.INFO -> {
            detailValue("title", R.string.watch_track_title, track.title)
            detailValue("artist", R.string.watch_track_artist, track.metadata.artists.ifEmpty { listOfNotNull(track.metadata.artist) }.joinToString(" · "))
            detailValue("album", R.string.watch_track_album, track.metadata.album)
            detailValue("album-artist", R.string.watch_track_album_artist, track.metadata.albumArtist)
            item(key = "library:detail:disc-track") { WatchReferenceValueRow(stringResource(R.string.watch_track_numbers),
                "${track.metadata.trackNumber ?: "—"} / ${track.metadata.discNumber ?: "—"}") }
            item(key = "library:detail:duration") { WatchReferenceValueRow(stringResource(R.string.watch_track_duration),
                track.metadata.durationMs?.let(::formatDuration) ?: stringResource(R.string.probe_unknown_duration)) }
            item(key = "library:detail:format") { WatchReferenceValueRow(stringResource(R.string.watch_track_format),
                listOfNotNull(track.filename.substringAfterLast('.', "").uppercase(java.util.Locale.ROOT).takeIf(String::isNotBlank)
                    ?: track.metadata.mimeType, state.detailSizeBytes?.let(::detailFileSize)).joinToString(" · ")) }
            item(key = "library:detail:source") { WatchReferenceValueRow(stringResource(R.string.watch_track_source),
                state.detailSourceName?.let { stringResource(if (track.location?.access == LocalAccess.APP_OWNED)
                    R.string.watch_track_copy_source else R.string.watch_track_reference_source, it) } ?: stringResource(R.string.library_unknown)) }
            detailValue("path", R.string.watch_track_path, state.detailRelativePath)
            item(key = "library:detail:added") { WatchReferenceValueRow(stringResource(R.string.watch_track_added), formatDate(track.firstAddedEpochMs)) }
            item(key = "library:detail:plays") { WatchReferenceValueRow(stringResource(R.string.watch_track_plays), track.playCount.toString()) }
            item(key = "library:detail:tag-state") { WatchReferenceValueRow(stringResource(R.string.watch_track_tag_read),
                stringResource(when {
                    track.metadataIssue != null -> R.string.watch_track_tag_read_failed
                    listOf(track.metadata.title, track.metadata.artist, track.metadata.album, track.metadata.albumArtist,
                        track.metadata.year, track.metadata.genre).any { !it.isNullOrBlank() } || track.metadata.artists.isNotEmpty() -> R.string.watch_track_tag_read_ok
                    else -> R.string.watch_track_tag_empty
                })) }
            state.detailDisplayName?.let { detailValue("display-name", R.string.watch_track_display_correction, it) }
        }
        LibraryDetailSection.LYRICS -> {
            item(key = "library:detail:lyrics", contentType = WatchStaticListItem) {
                WatchNavigationRow(lyricsTitle ?: stringResource(R.string.watch_track_lyrics), WatchGlyph.LYRICS,
                    detail = if (lyricsLoading) stringResource(R.string.library_reading) else lyricsSummary,
                    onClick = { onLyrics(track) })
            }
            if (lyricsOffset != null) item(key = "library:detail:lyrics-offset", contentType = WatchStaticListItem) { lyricsOffset() }
        }
        LibraryDetailSection.MORE -> {
            item(key = "library:detail:playlist-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_track_playlists)) }
            val exactPlaylists = trackPlaylists?.takeIf { it.trackKey == track.trackKey }
            if (exactPlaylists != null && trackPlaylistsModel != null) {
                val playlistIdle = actionsEnabled && !exactPlaylists.busy && exactPlaylists.issue == null && exactPlaylists.add == null
                val page = exactPlaylists.page
                if (page?.view?.totalCount == 0L) item(key = "library:detail:playlist-empty", contentType = WatchStaticListItem) {
                    WatchReferenceFoot(stringResource(R.string.watch_track_playlist_empty))
                }
                for (playlist in page?.playlists.orEmpty()) item(key = "library:detail:playlist:${playlist.playlistId}") {
                    val contained = playlist.playlistId in exactPlaylists.membership
                    WatchReferenceMembershipRow(playlist.name,
                        pluralStringResource(R.plurals.watch_track_playlist_count, playlist.memberCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), playlist.memberCount),
                        contained, playlistIdle && playlist.kind == PlaylistKind.ORDINARY && !contained,
                        { trackPlaylistsModel.add(playlist) })
                }
                item(key = "library:detail:create-playlist") {
                    val suggested = stringResource(R.string.watch_track_playlist_suggested_name, track.title)
                    WatchNavigationRow(stringResource(R.string.watch_track_create_playlist), WatchGlyph.PLUS,
                        enabled = playlistIdle, disclosure = false, onClick = { trackPlaylistsModel.beginCreate(suggested) })
                }
                item(key = "library:detail:playlist-pages", contentType = WatchStaticListItem) {
                    if (!exactPlaylists.firstPage || exactPlaylists.issue != null) WatchActionRow(stringResource(R.string.watch_track_first_playlists),
                        actionsEnabled && !exactPlaylists.busy && exactPlaylists.add == null, onClick = trackPlaylistsModel::firstPage)
                    if (page?.nextCursor != null) WatchActionRow(stringResource(R.string.watch_track_more_playlists), playlistIdle, onClick = trackPlaylistsModel::nextPage)
                    exactPlaylists.issue?.let { WatchText(stringResource(trackPlaylistIssueText(it)), error = true) }
                    if (exactPlaylists.busy) WatchReferenceFoot(stringResource(if (exactPlaylists.retiring) R.string.library_stopping else R.string.library_reading))
                    if (exactPlaylists.add != null) {
                        exactPlaylists.add.target?.let { WatchReferenceValueRow(stringResource(R.string.watch_track_playlist_target), it.name) }
                        WatchActionRow(stringResource(R.string.watch_batch_retry), actionsEnabled && !exactPlaylists.busy, onClick = trackPlaylistsModel::retryAdd)
                        if (exactPlaylists.issue == PlaylistIssue.CONFLICT) WatchActionRow(stringResource(R.string.watch_track_reload_target_playlist),
                            actionsEnabled && !exactPlaylists.busy, onClick = trackPlaylistsModel::reloadAddTarget)
                        WatchActionRow(stringResource(R.string.probe_cancel), actionsEnabled && !exactPlaylists.busy, onClick = { trackPlaylistsModel.back() })
                    }
                }
            }
            item(key = "library:detail:tag-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_track_tags)) }
            val canBegin = files?.canBeginBatch == true && fileModel != null && trackPlaylists?.busy != true && exactPlaylists?.add == null
            item(key = "library:detail:display-name") { WatchNavigationRow(stringResource(R.string.watch_track_edit_display_name), WatchGlyph.INFO,
                detail = stringResource(R.string.watch_track_display_name_note), enabled = !state.displayNameBusy && canBegin,
                onClick = { model.beginDisplayName(track.trackKey) }) }
            item(key = "library:detail:write-tags") { WatchNavigationRow(stringResource(R.string.watch_track_write_tags), WatchGlyph.DOWNLOAD,
                detail = stringResource(if (track.filename.substringAfterLast('.', "").equals("wav", ignoreCase = true))
                    R.string.watch_track_wav_write_detail else R.string.watch_track_write_detail),
                enabled = canBegin, onClick = { fileModel?.beginTags(track, state.page?.view?.revision ?: 0L) }) }
            item(key = "library:detail:file-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_track_files)) }
            item(key = "library:detail:remove") { WatchNavigationRow(stringResource(R.string.file_remove_index), WatchGlyph.QUEUE,
                detail = stringResource(R.string.watch_track_remove_note), enabled = canBegin, disclosure = false,
                onClick = { fileModel?.prepareTrack(track, state.page?.view?.revision ?: 0L, FileOperationKind.REMOVE_FROM_INDEX) }) }
            item(key = "library:detail:delete") {
                val confirmedItem = inlineDeletion?.items?.singleOrNull()
                val confirmedName = if (inlineDeletion != null && relatedLyricsOnlyRetry(inlineDeletion))
                    confirmedItem?.artifacts?.relatedLyrics?.candidate?.document?.proof?.displayName else confirmedItem?.target?.proof?.displayName
                WatchNavigationRow(stringResource(if (inlineDeletion != null) deletionConfirmationText(inlineDeletion, FileOperationKind.DELETE_ORIGINAL) else R.string.file_delete_original), WatchGlyph.CLOSE,
                    detail = if (confirmedName != null) stringResource(R.string.file_related_delete_confirm, confirmedName) else stringResource(R.string.watch_track_delete_note),
                    enabled = if (inlineDeletion != null) canConfirmInlineDeletion(inlineDeletion) else canBegin, accent = true, disclosure = false,
                    onClick = { if (inlineDeletion != null) inlineDeletion.single?.let { selected ->
                        fileModel?.confirm(selected.wholeFileAccepted, selected.playbackClosedAccepted, inlineDeletion.relatedLyricsAccepted)
                    } else fileModel?.prepareTrack(track, state.page?.view?.revision ?: 0L, FileOperationKind.DELETE_ORIGINAL) })
            }
            if (inlineDeletion != null && fileModel != null) inlineTrackDeletionContent(inlineDeletion, fileModel)
            item(key = "library:detail:file-impact", contentType = WatchStaticListItem) {
                WatchReferenceFoot(stringResource(R.string.watch_track_file_impact))
            }
            item(key = "library:detail:rename") { WatchNavigationRow(stringResource(R.string.file_rename), WatchGlyph.INFO,
                enabled = canBegin, onClick = { fileModel?.beginRename(track, state.page?.view?.revision ?: 0L) }) }
            item(key = "library:detail:move") { WatchNavigationRow(stringResource(R.string.file_move), WatchGlyph.FOLDER,
                enabled = canBegin, onClick = { fileModel?.beginMove(track, state.page?.view?.revision ?: 0L) }) }
            if (track.cueReference == null && track.availability != LibraryAvailability.REMOVED &&
                track.availability != LibraryAvailability.AVAILABLE) item(key = "library:detail:relink") {
                WatchNavigationRow(stringResource(R.string.library_relink_title), WatchGlyph.FOLDER, enabled = actionsEnabled && !pending,
                    onClick = { sources.beginRelink(track.trackKey, track.title); model.show(LibraryScreen.SOURCES) })
            }
            item(key = "library:detail:next") { WatchNavigationRow(stringResource(R.string.library_insert_next), WatchGlyph.NEXT,
                enabled = actionsEnabled && state.canPlay && !pending, onClick = { model.preparePlay(track.trackKey, LibraryQueueAction.INSERT_NEXT, onPlay) }) }
        }
    }
}

private fun LazyListScope.libraryTrackPlaylistCreateContent(state: LibraryTrackPlaylistsUiState, model: LibraryTrackPlaylistsViewModel,
    hostOwnsHeader: Boolean) {
    val draft = state.create ?: return
    val idle = !state.busy
    item(key = "library:playlist-create:name", contentType = WatchStaticListItem) {
        WatchReferenceField(stringResource(R.string.watch_track_playlist_name), draft.name, idle && draft.createRequest == null, model::editName)
    }
    draft.created?.let { created -> item(key = "library:playlist-create:created", contentType = WatchStaticListItem) {
        WatchReferenceNote(stringResource(R.string.watch_track_playlist_created, created.name)) {
            WatchReferenceNoteText(stringResource(R.string.watch_track_playlist_created_retained))
        }
    } }
    state.issue?.let { issue -> item(key = "library:playlist-create:issue", contentType = WatchStaticListItem) {
        WatchText(stringResource(trackPlaylistIssueText(issue)), error = true)
    } }
    item(key = "library:playlist-create:actions", contentType = WatchStaticListItem) {
        WatchActionCapsule(stringResource(if (draft.created == null) R.string.watch_track_create_playlist else R.string.watch_batch_retry),
            WatchGlyph.CHECK, model::createAndAdd, Modifier.fillMaxWidth(), idle && draft.name.isNotBlank())
        if (draft.created != null && state.issue == PlaylistIssue.CONFLICT) WatchActionRow(stringResource(R.string.watch_track_reload_created_playlist),
            idle, onClick = model::reloadCreatedTarget)
        if (state.busy) WatchReferenceFoot(stringResource(if (state.retiring) R.string.library_stopping else R.string.library_reading))
        if (!hostOwnsHeader || state.busy) WatchActionRow(stringResource(if (state.busy) R.string.probe_cancel else R.string.probe_back),
            !state.retiring, onClick = { model.back() })
    }
}

private fun trackPlaylistIssueText(issue: PlaylistIssue): Int = when (issue) {
    PlaylistIssue.BUSY -> R.string.playlist_error_busy
    PlaylistIssue.CONFLICT -> R.string.playlist_error_conflict
    PlaylistIssue.INVALID_INPUT, PlaylistIssue.DUPLICATE_REFERENCE -> R.string.playlist_error_input
    PlaylistIssue.NOT_FOUND -> R.string.playlist_error_not_found
    PlaylistIssue.AUTOMATIC_MEMBERS -> R.string.playlist_error_automatic
    PlaylistIssue.VIEW_EXPIRED -> R.string.playlist_error_expired
    PlaylistIssue.SOURCE_CHANGED -> R.string.playlist_error_changed
    PlaylistIssue.SOURCE_UNAVAILABLE -> R.string.playlist_error_source
    PlaylistIssue.INCOMPLETE -> R.string.playlist_error_incomplete
    PlaylistIssue.STORAGE_FULL -> R.string.playlist_error_storage_full
    PlaylistIssue.STORAGE_UNAVAILABLE -> R.string.playlist_error_storage
    PlaylistIssue.RECOVERY_REQUIRED, PlaylistIssue.REVISION_EXHAUSTED -> R.string.playlist_error_recovery
}

private fun LazyListScope.detailValue(key: String, label: Int, value: String?) {
    item(key = "library:detail:$key") { WatchReferenceValueRow(stringResource(label), value?.takeIf(String::isNotBlank) ?: stringResource(R.string.library_unknown)) }
}

@Composable
private fun DetailSections(selected: LibraryDetailSection, enabled: Boolean, onSelect: (LibraryDetailSection) -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val interaction = LocalWatchItemInteraction.current
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(watchSpacing(32.dp))
            .background(colors.surface, RoundedCornerShape(watchSpacing(13.dp))))
        Row(Modifier.fillMaxWidth().padding(horizontal = watchSpacing(2.5.dp)),
            horizontalArrangement = Arrangement.spacedBy(watchSpacing(3.dp))) {
            for (section in LibraryDetailSection.entries) Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .selectable(selected == section, enabled = enabled && interaction?.enabled != false, role = Role.Tab,
                    onClick = { if (interaction?.allowsInput() != false) onSelect(section) }), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().height(watchSpacing(27.dp))
                    .background(if (selected == section) colors.pressed else colors.surface, RoundedCornerShape(watchSpacing(10.5.dp))),
                    contentAlignment = Alignment.Center) {
                BasicText(stringResource(when (section) {
                    LibraryDetailSection.INFO -> R.string.watch_track_info
                    LibraryDetailSection.LYRICS -> R.string.watch_track_lyrics
                    LibraryDetailSection.MORE -> R.string.watch_track_more
                }), style = TextStyle(color = if (selected == section) colors.text else colors.secondary,
                    fontFamily = fonts.originalFamily, fontSynthesis = FontSynthesis.None,
                    fontWeight = if (selected == section) FontWeight.SemiBold else fonts.originalWeight,
                    fontSize = 12.5.sp, lineHeight = 16.sp), maxLines = 1)
                }
            }
        }
    }
}

private fun detailFileSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
}

private fun LazyListScope.libraryDisplayNameContent(state: LibraryUiState, model: LibraryViewModel) {
    item(key = "library:display-name:note", contentType = WatchStaticListItem) {
        WatchReferenceNote(stringResource(R.string.watch_track_edit_display_name)) { WatchReferenceNoteText(stringResource(R.string.watch_track_display_name_note)) }
    }
    val draft = state.displayNameEdit
    if (draft != null) item(key = "library:display-name:field", contentType = WatchStaticListItem) {
        WatchReferenceField(stringResource(R.string.watch_track_display_name), draft.name, !state.displayNameBusy, model::editDisplayName)
    }
    state.displayNameIssue?.let { issue -> item(key = "library:display-name:issue", contentType = WatchStaticListItem) { WatchText(stringResource(libraryIssueText(issue)), error = true) } }
    if (state.displayNameBusy) item(key = "library:display-name:busy", contentType = WatchStaticListItem) { WatchReferenceFoot(stringResource(R.string.library_reading)) }
    item(key = "library:display-name:actions", contentType = WatchStaticListItem) {
        WatchActionCapsule(stringResource(R.string.prefs_save), WatchGlyph.CHECK, { model.saveDisplayName() },
            Modifier.fillMaxWidth(), !state.displayNameBusy && draft?.name?.isNotBlank() == true)
        WatchActionRow(stringResource(R.string.watch_track_restore_display_name), !state.displayNameBusy && draft != null,
            onClick = { model.saveDisplayName(restoreOriginal = true) })
        if (draft == null) WatchActionRow(stringResource(R.string.watch_batch_retry), !state.displayNameBusy,
            onClick = { state.detail?.trackKey?.let(model::beginDisplayName) })
    }
}
