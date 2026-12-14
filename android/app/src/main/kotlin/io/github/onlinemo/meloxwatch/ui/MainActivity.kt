package io.github.onlinemo.meloxwatch.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Point
import android.view.InputDevice
import android.view.MotionEvent
import android.os.Build
import android.os.Bundle
import io.github.onlinemo.meloxwatch.ui.bluetoothlyrics.BluetoothLyricsSettingsActivity
import io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsEntrySavedStateHolder
import io.github.onlinemo.meloxwatch.ui.lyrics.entry.lyricsEntrySavedStateFactory
import androidx.lifecycle.lifecycleScope
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsViewModel
import androidx.media3.common.Player
import io.github.onlinemo.meloxwatch.BuildConfig
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.ProbeAccess
import io.github.onlinemo.meloxwatch.data.ProbeDocument
import io.github.onlinemo.meloxwatch.data.ProbeFileIssue
import io.github.onlinemo.meloxwatch.data.ProbeFiles
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsEncodingChoice
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.data.themes.ThemeSnapshot
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.ui.library.LibraryScreen
import io.github.onlinemo.meloxwatch.ui.library.LibraryLevel
import io.github.onlinemo.meloxwatch.ui.library.LibraryViewModel
import io.github.onlinemo.meloxwatch.ui.library.ListeningViewModel
import io.github.onlinemo.meloxwatch.ui.library.SourcesViewModel
import io.github.onlinemo.meloxwatch.ui.library.SourcesHostPage
import io.github.onlinemo.meloxwatch.ui.library.libraryShowsSourcesContent
import io.github.onlinemo.meloxwatch.ui.library.rememberSourcesEntryLaunchers
import io.github.onlinemo.meloxwatch.ui.library.DirectTrackArtwork
import io.github.onlinemo.meloxwatch.data.local.DirectPlaybackMetadata
import io.github.onlinemo.meloxwatch.ui.library.TrackArtwork
import io.github.onlinemo.meloxwatch.ui.library.libraryContent
import io.github.onlinemo.meloxwatch.ui.library.libraryArtworkSettingsContent
import io.github.onlinemo.meloxwatch.ui.library.rememberLibraryArtworkSettings
import io.github.onlinemo.meloxwatch.ui.library.librarySearchResults
import io.github.onlinemo.meloxwatch.ui.library.listenNowRecentContent
import io.github.onlinemo.meloxwatch.ui.library.libraryPageTitle
import io.github.onlinemo.meloxwatch.ui.library.listeningIssueText
import io.github.onlinemo.meloxwatch.ui.library.sourcesSettingsContent
import io.github.onlinemo.meloxwatch.ui.storage.rememberStorageControls
import io.github.onlinemo.meloxwatch.ui.storage.storageControlsContent
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.model.LibraryLayout
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.QueueSnapshot
import io.github.onlinemo.meloxwatch.playback.sleep.SleepTimerEndMode
import io.github.onlinemo.meloxwatch.playback.sleep.SleepTimerPersistence
import io.github.onlinemo.meloxwatch.playback.PlaybackCommands
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.playback.PlaybackBackendIssue
import io.github.onlinemo.meloxwatch.playback.PlaybackBackendState
import io.github.onlinemo.meloxwatch.playback.GaplessPlaybackIssue
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyIssue
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.playback.input.SeekGestureMode
import io.github.onlinemo.meloxwatch.playback.input.SeekGestureSurface
import io.github.onlinemo.meloxwatch.playback.route.ServiceMediaVolumeIssue
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeSnapshot
import io.github.onlinemo.meloxwatch.playback.route.PlaybackRouteSessionState
import io.github.onlinemo.meloxwatch.ui.playback.MediaVolumeClientPhase
import io.github.onlinemo.meloxwatch.ui.playback.ServiceMediaVolumeUiState
import io.github.onlinemo.meloxwatch.ui.playback.mediaVolumeSliderFraction
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackProgressInputIssue
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackProgressInputPhase
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackProgressInputState
import io.github.onlinemo.meloxwatch.ui.playback.SleepTimerControls
import io.github.onlinemo.meloxwatch.ui.playback.rememberSleepTimerSummaryListContent
import io.github.onlinemo.meloxwatch.ui.playback.sleepTimerCommandIssueText
import io.github.onlinemo.meloxwatch.ui.preferences.watchPreferencesControls
import io.github.onlinemo.meloxwatch.ui.preferences.WatchCrownProfileQuestion
import io.github.onlinemo.meloxwatch.ui.preferences.PreferencesPicker
import io.github.onlinemo.meloxwatch.ui.preferences.PreferencesEditorState
import io.github.onlinemo.meloxwatch.ui.preferences.preferencesPickerTitle
import io.github.onlinemo.meloxwatch.ui.preferences.watchPreferencesResetControls
import io.github.onlinemo.meloxwatch.ui.preferences.PreferencesViewModel
import io.github.onlinemo.meloxwatch.ui.preferences.PreferencesSection
import io.github.onlinemo.meloxwatch.ui.queue.QueueViewModel
import io.github.onlinemo.meloxwatch.ui.queue.QueueEditAction
import io.github.onlinemo.meloxwatch.ui.queue.QueueViewerState
import io.github.onlinemo.meloxwatch.ui.queue.QueueViewerFailure
import io.github.onlinemo.meloxwatch.ui.queue.queueContent
import io.github.onlinemo.meloxwatch.ui.playlists.AuthorizedPlaylistDocument
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistDocumentPort
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistDocumentPurpose
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryStatus
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntrySurface
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryUiState
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryViewModel
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistPageLifecycle
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistPickerScreen
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistScreen
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistTrackControls
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistTransferFormat
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistUiIssue
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistsViewModel
import io.github.onlinemo.meloxwatch.ui.playlists.playlistPickerContent
import io.github.onlinemo.meloxwatch.ui.playlists.playlistReference
import io.github.onlinemo.meloxwatch.ui.playlists.playlistsContent
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.WatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchCircleButton
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.outputSelectionContent
import io.github.onlinemo.meloxwatch.ui.watch.WatchPalette
import io.github.onlinemo.meloxwatch.ui.watch.WatchNowPlayingPage
import io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackVolumeRail
import io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackPages
import io.github.onlinemo.meloxwatch.ui.watch.WatchProgressBar
import io.github.onlinemo.meloxwatch.ui.watch.WatchWindowRuntime
import io.github.onlinemo.meloxwatch.ui.watch.WatchNativeSwipeAdmissionHost
import io.github.onlinemo.meloxwatch.ui.watch.WatchDisplayState
import io.github.onlinemo.meloxwatch.ui.watch.WatchIdleViewport
import io.github.onlinemo.meloxwatch.ui.watch.WatchIdleSurface
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchBodyDrawn
import io.github.onlinemo.meloxwatch.ui.watch.watchIdleBodyDraw
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionFeedbackOwner
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionFeedbackKind
import io.github.onlinemo.meloxwatch.ui.watch.watchVolumeAccent
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchActionFeedback
import io.github.onlinemo.meloxwatch.ui.watch.watchGeneralSettingsContent
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPowerSnapshot
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchManualPowerMode
import io.github.onlinemo.meloxwatch.ui.watch.WatchManualPowerMode
import io.github.onlinemo.meloxwatch.ui.watch.WatchPowerSnapshot
import io.github.onlinemo.meloxwatch.ui.watch.watchBatteryLevelText
import io.github.onlinemo.meloxwatch.ui.watch.watchPowerSaveStatusText
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.WatchValueActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchConfirmationPanel
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceViewModel
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceEditorState
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceOperation
import io.github.onlinemo.meloxwatch.ui.themes.appearanceIssueMessage
import io.github.onlinemo.meloxwatch.ui.themes.themeIssueMessage
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.themes.PlaybackBackgroundViewModel
import io.github.onlinemo.meloxwatch.ui.themes.PlaybackBackgroundSurface
import io.github.onlinemo.meloxwatch.ui.themes.readingMaskForPalette
import io.github.onlinemo.meloxwatch.ui.themes.rememberWatchAppearanceListContent
import io.github.onlinemo.meloxwatch.ui.themes.rememberWatchAppearanceLanguageListContent
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceSection
import io.github.onlinemo.meloxwatch.ui.themes.watchLyricsKeepBrightContent
import io.github.onlinemo.meloxwatch.ui.themes.WatchThemeScope
import io.github.onlinemo.meloxwatch.ui.fonts.ProbeFontPickerViewModel
import io.github.onlinemo.meloxwatch.ui.fonts.WatchSystemFontControls
import io.github.onlinemo.meloxwatch.ui.fonts.rememberProbeFontPickerLauncher
import io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsEntryViewModel
import io.github.onlinemo.meloxwatch.ui.lyrics.options.LyricsDisplayEditor
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsAssociationConfirmation
import io.github.onlinemo.meloxwatch.ui.watch.watchLyricsDisplaySettings
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsOffsetSettings
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsOptions
import io.github.onlinemo.meloxwatch.ui.watch.compactPlaybackTitle
import io.github.onlinemo.meloxwatch.ui.watch.lyricsDisplayOptions
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchTextListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceHeader
import io.github.onlinemo.meloxwatch.ui.watch.WatchPageTopFade
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropHost
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchHeaderBackdropHost
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropSource
import io.github.onlinemo.meloxwatch.ui.watch.rememberWatchHeaderBackdrop
import io.github.onlinemo.meloxwatch.ui.watch.WatchToastPresentation
import io.github.onlinemo.meloxwatch.ui.watch.WatchToastScene
import io.github.onlinemo.meloxwatch.ui.watch.rememberWatchToastVisual
import io.github.onlinemo.meloxwatch.ui.watch.WatchPlaybackVisualMemory
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackVisualMemory
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchLyricsMotionDrawing
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsMotionDrawing
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsMotionScope
import io.github.onlinemo.meloxwatch.ui.watch.HeroTransport
import io.github.onlinemo.meloxwatch.ui.watch.WatchScrollingHeader
import io.github.onlinemo.meloxwatch.ui.watch.supportsWatchReferenceHeader
import io.github.onlinemo.meloxwatch.ui.watch.rememberRotaryAxisSteps
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackCallbacks
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackCircle
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackInputMode
import io.github.onlinemo.meloxwatch.ui.watch.watchEdgeBackInput
import io.github.onlinemo.meloxwatch.ui.watch.watchRotaryInput
import java.net.URI
import java.net.URISyntaxException
import io.github.onlinemo.meloxwatch.ui.transfer.WatchTransferViewModel
import io.github.onlinemo.meloxwatch.ui.transfer.rememberBrowserCertificatePicker
import io.github.onlinemo.meloxwatch.ui.transfer.watchTransferContent
import io.github.onlinemo.meloxwatch.data.online.OnlineNetworkMonitor
import io.github.onlinemo.meloxwatch.playback.OnlineQueueAction
import io.github.onlinemo.meloxwatch.ui.online.OnlineViewModel
import io.github.onlinemo.meloxwatch.ui.radio.localRadioContent
import io.github.onlinemo.meloxwatch.ui.online.OnlineScreen
import io.github.onlinemo.meloxwatch.ui.online.WatchSearchField
import io.github.onlinemo.meloxwatch.ui.meting.MetingSettingsViewModel
import io.github.onlinemo.meloxwatch.ui.watch.WatchMetingSettings
import io.github.onlinemo.meloxwatch.ui.watch.WatchLocalMetadataLookup
import io.github.onlinemo.meloxwatch.ui.metadata.LocalMetadataKind
import io.github.onlinemo.meloxwatch.ui.metadata.LocalMetadataLookupViewModel
import io.github.onlinemo.meloxwatch.ui.dsp.DspViewModel
import io.github.onlinemo.meloxwatch.ui.dsp.WatchDspSettings
import io.github.onlinemo.meloxwatch.ui.online.onlineContent
import io.github.onlinemo.meloxwatch.ui.online.OnlineNowPlayingArtwork
import io.github.onlinemo.meloxwatch.ui.about.AboutViewModel
import io.github.onlinemo.meloxwatch.ui.about.HelpPage
import io.github.onlinemo.meloxwatch.ui.about.rememberHelpExportPickerLauncher
import io.github.onlinemo.meloxwatch.ui.about.watchHelpContent
import io.github.onlinemo.meloxwatch.ui.about.watchHelpPageTitle
import io.github.onlinemo.meloxwatch.ui.backup.BackupDestinationContract
import io.github.onlinemo.meloxwatch.ui.backup.BackupInputContract
import io.github.onlinemo.meloxwatch.ui.backup.BackupUiActions
import io.github.onlinemo.meloxwatch.ui.backup.BackupUiPage
import io.github.onlinemo.meloxwatch.ui.backup.BackupViewModel
import io.github.onlinemo.meloxwatch.ui.backup.WatchBackupSettings
import io.github.onlinemo.meloxwatch.ui.library.libraryIssueText
import io.github.onlinemo.meloxwatch.data.library.LibraryAvailability
import io.github.onlinemo.meloxwatch.ui.watch.WatchContentRow
import io.github.onlinemo.meloxwatch.data.about.ProjectChannels
import io.github.onlinemo.meloxwatch.ui.debugmask.DebugRoundMaskFrame
import io.github.onlinemo.meloxwatch.ui.debugmask.debugRoundMaskRequested
import io.github.onlinemo.meloxwatch.ui.debugmask.readDebugRoundMask
import io.github.onlinemo.meloxwatch.ui.debugmask.saveDebugRoundMask
import io.github.onlinemo.meloxwatch.ui.library.LibraryDetailPanel
import io.github.onlinemo.meloxwatch.ui.library.LibraryDetailSection
import io.github.onlinemo.meloxwatch.ui.library.LibraryTrackPlaylistsViewModel
import io.github.onlinemo.meloxwatch.ui.library.LibraryLyricsLaunchOwner
import io.github.onlinemo.meloxwatch.ui.library.TrackPlaylistNotice
import io.github.onlinemo.meloxwatch.ui.lyrics.library.LibraryTrackLyricsViewModel
import io.github.onlinemo.meloxwatch.ui.lyrics.library.LibraryLyricsPickerRequest
import io.github.onlinemo.meloxwatch.ui.lyrics.library.libraryTrackLyricsContent
import io.github.onlinemo.meloxwatch.ui.lyrics.library.libraryLyricsSourceText
import io.github.onlinemo.meloxwatch.ui.lyrics.library.LibraryTrackLyricsOffsetControls
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart

private const val SYSTEM_DELETION_RESULT_STATE = "melox-system-original-deletion-result-v1"
private const val STARTUP_READ_RECOVERY_DELAY_MS = 1_500L

class MainActivity : ComponentActivity() {
    private var systemDeletionPresentation: io.github.onlinemo.meloxwatch.data.fileoperations.FileSystemDeletionOwner.Presentation? = null
    private var systemDeletionResultTicket: String? = null
    private val systemDeletionLauncher = activityResultRegistry.register("melox-system-original-deletion-v1", this,
        ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val exactTicket = systemDeletionResultTicket
        systemDeletionResultTicket = null
        (application as MeloXApplication).fileOperations.systemDeletionReturned(exactTicket, result.resultCode)
    }
    private var lyricsUiPlaybackBinding: AutoCloseable? = null
    private val debugRoundMask = mutableStateOf(false)
    private lateinit var probeViewModel: ProbeViewModel
    private lateinit var preferencesViewModel: PreferencesViewModel
    private lateinit var aboutViewModel: AboutViewModel
    private lateinit var backupViewModel: BackupViewModel
    private lateinit var queueViewModel: QueueViewModel
    private lateinit var libraryViewModel: LibraryViewModel
    private lateinit var sourcesViewModel: SourcesViewModel
    private lateinit var fileOperationsViewModel: FileOperationsViewModel
    private lateinit var libraryTrackLyricsViewModel: LibraryTrackLyricsViewModel
    private lateinit var libraryTrackPlaylistsViewModel: LibraryTrackPlaylistsViewModel
    private val libraryLyricsLaunchOwner = LibraryLyricsLaunchOwner()
    private val libraryLyricsPicker = activityResultRegistry.register("melox-library-lyrics-document-v1", this,
        ActivityResultContracts.StartActivityForResult()) { result ->
        val request = libraryLyricsLaunchOwner.takeResult() ?: return@register
        if (!::libraryTrackLyricsViewModel.isInitialized) return@register
        val uri = result.data?.data?.takeIf { result.resultCode == android.app.Activity.RESULT_OK }
        val flags = result.data?.flags ?: 0
        if (request.export) libraryTrackLyricsViewModel.exportPicked(request.requestId, uri?.toString(), flags)
        else libraryTrackLyricsViewModel.documentPicked(request.requestId, uri?.toString(), flags)
    }
    private lateinit var listeningViewModel: ListeningViewModel
    private lateinit var playlistsViewModel: PlaylistsViewModel
    private lateinit var playlistEntryViewModel: PlaylistEntryViewModel
    private lateinit var appearanceViewModel: AppearanceViewModel
    private lateinit var transferViewModel: WatchTransferViewModel
    private lateinit var onlineViewModel: OnlineViewModel
    private lateinit var radioViewModel: io.github.onlinemo.meloxwatch.ui.radio.LocalRadioViewModel
    private lateinit var metingSettingsViewModel: MetingSettingsViewModel
    private lateinit var metadataLookupViewModel: LocalMetadataLookupViewModel
    private lateinit var dspViewModel: DspViewModel
    private lateinit var playbackBackgroundViewModel: PlaybackBackgroundViewModel
    private lateinit var lyricsEntryViewModel: LyricsEntryViewModel
    private lateinit var fontPickerViewModel: ProbeFontPickerViewModel
    private lateinit var lyricsPickerViewModel: ProbeLyricsPickerViewModel
    private lateinit var appearancePickerViewModel: ProbeAppearancePickerViewModel
    private lateinit var lyricsDisplayViewModel: ProbeLyricsDisplayViewModel
    private var watchWindowRuntime: WatchWindowRuntime? = null
    internal val idleViewport by lazy { WatchIdleViewport(window.decorView) }
    private var idlePane: Pair<ProbePage, Any>? = null
    private val backPreviews = ProbeBackPreviewCache()
    private var backPreviewSource: ProbeEdgeBackDrawing? = null
    private var backPreviewContext: Any? = null
    private var backPreviewCapture: Job? = null
    private val backPaneReaders = HashMap<ProbePage, () -> ProbePaneVisit>()
    private val settledBackPanes = HashMap<ProbePage, Pair<ProbePaneVisit?, Boolean>>()
    private val backPaneBindings = ArrayList<AutoCloseable>()
    private class BackCaptureAction(
        val save: (androidx.compose.ui.graphics.ImageBitmap, io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor?) -> Boolean,
        val resume: () -> Unit,
        val onRejected: () -> Unit = {},
    )
    private class BackCaptureTicket(val page: ProbePage, val pane: ProbePaneVisit?, val context: Any,
        val turn: Any, val actions: MutableList<BackCaptureAction>)
    private var backCaptureTicket: BackCaptureTicket? = null
    private var backCaptureTurn: Any? = null
    private val backCaptureHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var liveListAnchor: Pair<ProbePage, io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor>? = null
    internal fun noteBackPreviewSource(source: ProbeEdgeBackDrawing, context: Any) {
        backPreviewSource = source
        backPreviewContext = context
        backPreviews.setContext(context)
    }
    internal fun releaseBackPreviewSource(source: ProbeEdgeBackDrawing) {
        if (backPreviewSource === source) backPreviewSource = null
    }
    private fun clearBackPreviews() {
        retireBackPreviewCopy()
        edgeBackReturnedPane = null
        edgeBackCompletedPane = null
        lastPaneReturn = null
        settledBackPanes.clear()
        backPreviewContext = null
        backPreviews.setContext(null)
        liveListAnchor = null
    }
    private fun retireBackPreviewCopy() {
        backCaptureTicket = null
        backCaptureTurn = null
        backPreviewCapture?.cancel()
        backPreviewCapture = null
        backPreviewSource = null
    }
    private fun captureBackParent(from: ProbePage, to: ProbePage, resume: () -> Unit): Boolean {
        return captureBackNavigation(from, null, BackCaptureAction(
            { bitmap, anchor -> backPreviews.put(from, to, bitmap, anchor) != null }, resume))
    }
    private fun captureBackNavigation(from: ProbePage, expectedPane: ProbePaneVisit?, action: BackCaptureAction): Boolean {
        val exact = uiPresentationBinding ?: return false
        val window = watchWindowRuntime ?: return false
        if (edgeBackInProgress || hasEdgeBackHandoff || !exact.isCurrent || !window.visibility.value.visible ||
            window.displayState.value != WatchDisplayState.ACTIVE || probeViewModel.uiState.value.page != from) return false
        val pane = backPaneReaders[from]?.invoke()
        if (expectedPane != null && pane != expectedPane) return true.also { action.onRejected() }
        if (!isCurrentPaneSettled(from)) return true.also { action.resume() }
        // A preview is an aid to continuous gestures; it cannot disable a normal business entry.
        val source = backPreviewSource ?: return true.also { action.resume() }
        val context = backPreviewContext ?: return true.also { action.resume() }
        val turn = backCaptureTurn ?: Any().also { token ->
            backCaptureTurn = token
            backCaptureHandler.post { if (backCaptureTurn === token) backCaptureTurn = null }
        }
        backCaptureTicket?.let { ticket ->
            // One synchronous click can enter an inner pane and then its outer route. A later
            // input never queues behind that copy or gains the original source's eligibility.
            if (ticket.page == from && ticket.pane == pane && ticket.context === context &&
                ticket.turn === turn && ticket.actions.size < 2) ticket.actions.add(action)
            else action.onRejected()
            return true
        }
        val ticket = BackCaptureTicket(from, pane, context, turn, mutableListOf(action))
        backCaptureTicket = ticket
        val anchor = liveListAnchor?.takeIf { it.first == from }?.second
        var completedInline = false
        var accepted = false
        val job = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val bitmap = try { source.capturePreview() }
                    catch (failure: CancellationException) { throw failure }
                    catch (_: RuntimeException) { null }
                    catch (_: OutOfMemoryError) { null }
                currentCoroutineContext().ensureActive()
                // Even a synchronous native copy must let the same callback register its outer action.
                kotlinx.coroutines.yield()
                if (backCaptureTicket === ticket && exact.isCurrent && uiPresentationBinding === exact && backPreviewContext === context &&
                    window.visibility.value.visible && window.displayState.value == WatchDisplayState.ACTIVE &&
                    probeViewModel.uiState.value.page == from && backPaneReaders[from]?.invoke() == pane) {
                    if (bitmap != null) ticket.actions.forEach { it.save(bitmap, anchor) }
                    accepted = true
                    ticket.actions.forEach { it.resume() }
                }
            } finally {
                completedInline = true
                if (!accepted) ticket.actions.forEach { it.onRejected() }
                if (backCaptureTicket === ticket) backCaptureTicket = null
                if (backPreviewCapture === currentCoroutineContext()[Job]) backPreviewCapture = null
            }
        }
        if (!completedInline) backPreviewCapture = job
        return true
    }
    private fun paneNavigation(page: ProbePage) = object : ProbePaneNavigationCapture {
        private fun selectedPage(): ProbePage = probeViewModel.uiState.value.page.takeIf {
            it == page || page == ProbePage.LIBRARY && it == ProbePage.SEARCH ||
                page.isPreferencesEditorPage() && it.isPreferencesEditorPage()
        } ?: page
        override fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
            onRejected: () -> Unit, resume: () -> Unit): Boolean {
            val selected = selectedPage()
            return captureBackNavigation(selected, from, BackCaptureAction(
                { bitmap, anchor -> backPreviews.putPane(selected, from, target, parentKey, bitmap, anchor) != null }, resume, onRejected))
        }
        override fun returned(from: ProbePaneVisit, target: ProbePaneVisit) {
            val selected = selectedPage()
            backPreviews.returnedPane(selected, from, target)
            lastPaneReturn = CompletedPaneReturn(selected, from, target)
            if (edgeBackAdmission?.isDispatchingBack == true && probeViewModel.uiState.value.page == selected)
                edgeBackReturnedPane = CompletedPaneReturn(selected, from, target)
        }
    }
    private fun bindPaneNavigation(page: ProbePage, read: () -> ProbePaneVisit,
        bind: (ProbePaneNavigationCapture) -> AutoCloseable) {
        backPaneReaders[page] = read
        backPaneBindings.add(bind(paneNavigation(page)))
    }
    private enum class BackPaneOwner { ONLINE, PLAYLISTS, PLAYLIST_ENTRY }
    private data class OwnedBackPaneKey(val owner: BackPaneOwner, val key: Any)
    private fun ownedPane(owner: BackPaneOwner, pane: ProbePaneVisit) =
        ProbePaneVisit(OwnedBackPaneKey(owner, pane.key), pane.token)
    private fun bindMappedPaneNavigation(page: () -> ProbePage,
        mapVisit: (ProbePaneVisit) -> ProbePaneVisit, mapKey: (Any) -> Any,
        bind: (ProbePaneNavigationCapture) -> AutoCloseable) {
        backPaneBindings.add(bind(object : ProbePaneNavigationCapture {
            override fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
                onRejected: () -> Unit, resume: () -> Unit): Boolean {
                val actualFrom = mapVisit(from)
                val actualTarget = mapVisit(target)
                // Multiple models may render one shared root; changing its data is not a Back entry.
                if (actualFrom.key == actualTarget.key) return false
                return paneNavigation(page()).beforeEnter(actualFrom, actualTarget, mapKey(parentKey), onRejected, resume)
            }
            override fun returned(from: ProbePaneVisit, target: ProbePaneVisit) {
                paneNavigation(page()).returned(mapVisit(from), mapVisit(target))
            }
        }))
    }
    internal fun currentBackPane(page: ProbePage): ProbePaneVisit? = backPaneReaders[page]?.invoke()
    internal fun capturedPaneSaveableKey(visit: ProbePaneVisit?, fallback: String): String {
        val key = visit?.key ?: return fallback
        if (key is OwnedBackPaneKey && key.owner == BackPaneOwner.ONLINE) {
            onlineViewModel.backPreviewSaveableKey(key.key)?.let { return "online:$it" }
        }
        // These captured logical keys contain immutable enum, identifier and query values only.
        // Their value includes every field used by the animation's content key, never a live visit token.
        return key.toString()
    }
    internal fun isCurrentPaneSettled(page: ProbePage): Boolean = settledBackPanes[page]?.let {
        it.first == currentBackPane(page) && it.second
    } ?: true
    internal fun localPaneNavigation(page: ProbePage): ProbePaneNavigationCapture = paneNavigation(page)
    internal fun bindBackPaneReader(page: ProbePage, read: () -> ProbePaneVisit): AutoCloseable {
        backPaneReaders[page] = read
        return AutoCloseable { if (backPaneReaders[page] === read) backPaneReaders.remove(page) }
    }
    internal fun currentBackPreview(directHelpReturn: Boolean): ProbeBackPreviewCache.Frame? {
        val page = probeViewModel.uiState.value.page
        backPaneReaders[page]?.invoke()?.let { visit -> backPreviews.readPane(page, visit)?.let { return it } }
        // Inner editors consume Back without selecting the bookmarked outer page.
        if (page == ProbePage.PLAYBACK || page.isPreferencesEditorPage() && preferencesViewModel.uiState.value.picker != null ||
            page == ProbePage.HELP && aboutViewModel.state.value.page != HelpPage.OVERVIEW &&
                !(directHelpReturn && aboutViewModel.state.value.page == HelpPage.CORE_HELP) ||
            page == ProbePage.LIBRARY && libraryViewModel.uiState.value.level != LibraryLevel.ROOT ||
            page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW) && onlineViewModel.state.value.screen != OnlineScreen.HOME ||
            page == ProbePage.PLAYLISTS && (playlistsViewModel.uiState.value.screen != PlaylistScreen.CATALOG ||
                playlistEntryViewModel.uiState.value.screen != PlaylistPickerScreen.NONE) ||
            page == ProbePage.BACKUP && backupViewModel.state.value.page != BackupUiPage.HOME ||
            page == ProbePage.QUEUE && queueViewModel.uiState.value.editor != null) return null
        val parent = probeViewModel.backParent(page) ?: return null
        val pane = idlePane?.takeIf { it.first == page }?.second
        return backPreviews.read(page, parent, pane)
    }
    internal fun isCurrentBackPreview(frame: ProbeBackPreviewCache.Frame): Boolean = backPreviews.isCurrent(frame)
    internal fun hasBackPreviewContext(context: Any?): Boolean = backPreviewContext === context && context != null
    internal fun currentIdleScene(): Any? {
        if (!::probeViewModel.isInitialized) return null
        val state = probeViewModel.uiState.value
        val appearance = if (::appearanceViewModel.isInitialized) appearanceViewModel.state.value else null
        // A wake picture stores display identities only; the retired Page/Window never supplies ownership.
        return listOf(ProbePageRuntime.SourceStamp.of(state), idlePane?.takeIf { it.first == state.page }?.second,
            if (state.page == ProbePage.LIBRARY && ::libraryViewModel.isInitialized)
                libraryViewModel.navigation.value.savedStateId else null,
            appearance?.theme?.revision, appearance?.appearance?.settings?.revision, appearance?.background?.settings?.revision,
            window.decorView.width, window.decorView.height, resources.displayMetrics.density,
            resources.configuration.fontScale, resources.configuration.isScreenRound)
    }
    internal fun noteIdlePane(page: ProbePage, pane: Any) {
        if (probeViewModel.uiState.value.page == page && idlePane != (page to pane)) {
            idlePane = page to pane
            idleViewport.sceneChanged(currentIdleScene())
        }
        if (probeViewModel.uiState.value.page == page) backPreviews.notePane(page, pane)
        if (page == ProbePage.APPEARANCE && pane != "language" && probeViewModel.uiState.value.page == page)
            backPreviews.rebindOuterPane(page, pane)
        if (page == ProbePage.SEARCH && pane in setOf(OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG) ||
            page == ProbePage.BACKUP && pane == BackupUiPage.HOME) {
            if (probeViewModel.uiState.value.page == page) backPreviews.rebindOuterPane(page, pane)
        }
    }
    private var consumingWakeTouch = false
    private var toastPresentation: WatchToastPresentation? = null
    private var pageRuntime: ProbePageRuntime? = null
    private var edgeBackAdmission: ProbeEdgeBackAdmission? = null
    private var edgeBackHandoff by mutableStateOf<ProbeStaticBackScene?>(null)
    private var edgeBackCompletedReturn by mutableStateOf<Pair<ProbePage, ProbePage>?>(null)
    private var edgeBackCompletedScope: ProbeEdgeBackScope? = null
    internal data class CompletedPaneReturn(val page: ProbePage, val from: ProbePaneVisit, val target: ProbePaneVisit)
    private var edgeBackReturnedPane: CompletedPaneReturn? = null
    private var lastPaneReturn by mutableStateOf<CompletedPaneReturn?>(null)
    private var edgeBackCompletedPane by mutableStateOf<CompletedPaneReturn?>(null)
    internal fun completedPaneReturn(page: ProbePage, from: ProbePaneVisit?, to: ProbePaneVisit?): Boolean =
        edgeBackCompletedPane?.let { it.page == page && it.from == from && it.target == to } == true
    internal fun isPaneReturning(page: ProbePage, from: ProbePaneVisit?, to: ProbePaneVisit?): Boolean =
        lastPaneReturn?.let { it.page == page && it.from == from && it.target == to } == true
    internal fun paneNavigationSettled(page: ProbePage, pane: ProbePaneVisit?, settled: Boolean) {
        if (probeViewModel.uiState.value.page == page && currentBackPane(page) == pane)
            settledBackPanes[page] = pane to settled
        if (settled && edgeBackCompletedPane?.let { it.page == page && it.target == pane } == true)
            edgeBackCompletedPane = null
        if (settled && lastPaneReturn?.let { it.page == page && it.target == pane } == true) lastPaneReturn = null
    }
    internal val completedEdgeBackReturn: Pair<ProbePage, ProbePage>? get() = edgeBackCompletedReturn
    internal val hasEdgeBackHandoff: Boolean get() = edgeBackHandoff != null
    private val initialEdgeUiEpoch = Any()
    internal val edgeBackInProgress: Boolean get() = edgeBackAdmission?.isInProgress == true
    internal val edgeBackAvailable: Boolean get() = edgeBackAdmission?.available == true
    internal val edgeBackOffsetPx: Float get() = edgeBackAdmission?.offsetPx ?: 0f
    internal fun retainsPageBack(page: ProbePage): Boolean = edgeBackInProgress &&
        probeViewModel.uiState.value.page == page && featureForeground &&
        uiPresentationBinding?.isCurrent == true && watchWindowRuntime?.visibility?.value?.visible == true &&
        watchWindowRuntime?.displayState?.value == WatchDisplayState.ACTIVE
    internal fun retainsPlaylistBack(): Boolean = retainsPageBack(ProbePage.PLAYLISTS)
    internal val edgeBackUiEpoch: Any get() = edgeBackAdmission?.uiEpoch ?: initialEdgeUiEpoch
    private var uiPresentationBinding: ProbeUiPresentation.Binding? = null
    private var transferPresentationBinding: AutoCloseable? = null
    private var transferForeground = false
    private var featureForeground = false
    private var startupContentAdmitted = false
    private var startupContentEpoch by mutableStateOf<Any>(Any())
    private var debugStartupStartedMs = 0L
    private var nextDebugInputMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        if (BuildConfig.DEBUG) debugStartupStartedMs = SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        recordDebugStartup("activity-created")
        libraryLyricsLaunchOwner.restore(savedInstanceState)
        if (BuildConfig.DEBUG) {
            // 系统栏独立于内容遮罩；首帧前固定Debug窗口策略，遮罩启停只改变绘制。
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        debugRoundMask.value = readDebugRoundMask(this)
        // A recreation reads the latest saved setting instead of replaying an old mask action.
        if (savedInstanceState == null) acceptDebugRoundMaskIntent(intent)
        probeViewModel = ViewModelProvider(this)[ProbeViewModel::class.java]
        preferencesViewModel = ViewModelProvider(this)[PreferencesViewModel::class.java]
        aboutViewModel = ViewModelProvider(this)[AboutViewModel::class.java]
        queueViewModel = ViewModelProvider(this)[QueueViewModel::class.java]
        libraryViewModel = ViewModelProvider(this)[LibraryViewModel::class.java]
        sourcesViewModel = ViewModelProvider(this, viewModelFactory {
            initializer { SourcesViewModel(this@MainActivity.application, createSavedStateHandle()) }
        })[SourcesViewModel::class.java]
        fileOperationsViewModel = ViewModelProvider(this)[FileOperationsViewModel::class.java]
        libraryTrackLyricsViewModel = ViewModelProvider(this)[LibraryTrackLyricsViewModel::class.java]
        libraryTrackPlaylistsViewModel = ViewModelProvider(this)[LibraryTrackPlaylistsViewModel::class.java]
        listeningViewModel = ViewModelProvider(this)[ListeningViewModel::class.java]
        val app = application as MeloXApplication
        systemDeletionResultTicket = savedInstanceState?.getString(SYSTEM_DELETION_RESULT_STATE)
        app.fileOperations.restoreSystemDeletionTicket(systemDeletionResultTicket)
        systemDeletionResultTicket = app.fileOperations.systemDeletion.registryTicket(systemDeletionResultTicket)
        dspViewModel = ViewModelProvider(this, viewModelFactory {
            initializer { DspViewModel(app.dspSettings, app.dspRuntime, app.backupMutationBarrier, createSavedStateHandle()) }
        })[DspViewModel::class.java]
        backupViewModel = ViewModelProvider(this, viewModelFactory {
            initializer { BackupViewModel(app.backups, app.backupDocuments) }
        })[BackupViewModel::class.java]
        val playbackModel = probeViewModel
        onlineViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                OnlineViewModel(app::onlineCatalog, app.queues::snapshot, app.onlineQueues, playbackModel::submitOnlineQueue,
                    onAccepted = { action -> if (action != OnlineQueueAction.INSERT_NEXT) playbackModel.showPage(ProbePage.PLAYBACK) },
                    networkFactory = { OnlineNetworkMonitor(app) })
            }
        })[OnlineViewModel::class.java]
        val radioPlayback = probeViewModel
        radioViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                io.github.onlinemo.meloxwatch.ui.radio.LocalRadioViewModel(app.library, app.queues,
                    awaitStorage = { app.requireBackupStorageReady(); app.library.initialize() },
                    closeView = app::closePlaylistView, mayAct = radioPlayback::canStartRadio,
                    submit = radioPlayback::submitRadioQueue, cancelSubmitted = radioPlayback::pause,
                    onAccepted = { radioPlayback.showPage(ProbePage.PLAYBACK) })
            }
        })[io.github.onlinemo.meloxwatch.ui.radio.LocalRadioViewModel::class.java]
        metingSettingsViewModel = ViewModelProvider(this, viewModelFactory {
            initializer { createMetingSettingsModel(app, playbackModel) }
        })[MetingSettingsViewModel::class.java]
        metadataLookupViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                LocalMetadataLookupViewModel(app.metadataAssociations, app::metadataLookupClient, app.preferences,
                    app.queues, app.lyricsMemory, previewArtwork = { key, bytes -> app.artworks.derived(key, 256, bytes) },
                    awaitReadReady = {
                        app.requireBackupStorageReady()
                        app.library.initialize()
                    }, savedStateHandle = createSavedStateHandle())
            }
        })[LocalMetadataLookupViewModel::class.java]
        fontPickerViewModel = ViewModelProvider(this)[ProbeFontPickerViewModel::class.java]
        lyricsPickerViewModel = ViewModelProvider(this)[ProbeLyricsPickerViewModel::class.java]
        appearancePickerViewModel = ViewModelProvider(this)[ProbeAppearancePickerViewModel::class.java]
        lyricsDisplayViewModel = ViewModelProvider(this)[ProbeLyricsDisplayViewModel::class.java]
        appearanceViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                AppearanceViewModel(app.appearancePreferences, app.transferredThemes, app.playbackBackgrounds,
                    app.localProviderIo, createSavedStateHandle(), receivedThemes = app.transferredThemes,
                    awaitStorageStartup = app::requireBackupStorageReady)
            }
        })[AppearanceViewModel::class.java]
        transferViewModel = ViewModelProvider(this, viewModelFactory {
            initializer { WatchTransferViewModel(app.transferReceiver, app.transferredThemes, app.localArtifactDocuments) }
        })[WatchTransferViewModel::class.java]
        playbackBackgroundViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                PlaybackBackgroundViewModel(app::resolvePlaybackRead, app.artworks,
                    app.appliedThemeResources, app.playbackBackgrounds, app.localProviderIo, app.themeBitmaps)
            }
        })[PlaybackBackgroundViewModel::class.java]
        val lyricsSavedState = ViewModelProvider(this, lyricsEntrySavedStateFactory())[LyricsEntrySavedStateHolder::class.java]
        lyricsEntryViewModel = app.lyricsEntryOwner.model
        lyricsEntryViewModel.bindSavedDraftState(lyricsSavedState.handle)
        playlistsViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                PlaylistsViewModel(app.playlists, app.library, app.playlistQueueMapper, app.playlistFolders,
                    app.playlistKeywords, app.playlistExchange, createSavedStateHandle(),
                    closeLibraryView = app::closePlaylistView)
            }
        })[PlaylistsViewModel::class.java]
        playlistEntryViewModel = ViewModelProvider(this, viewModelFactory {
            initializer {
                PlaylistEntryViewModel(playlistsViewModel, app.playlists, app.library, app.queues,
                    object : PlaylistDocumentPort {
                        override suspend fun registerImport(uri: android.net.Uri, returnedFlags: Int,
                            rootBinding: io.github.onlinemo.meloxwatch.data.playlists.PlaylistFolderBinding?): AuthorizedPlaylistDocument =
                            app.playlistDocuments.registerImport(uri, returnedFlags, rootBinding)
                        override suspend fun registerExport(uri: android.net.Uri, returnedFlags: Int,
                            operationId: String): AuthorizedPlaylistDocument = app.playlistDocuments.registerExport(uri, returnedFlags, operationId)
                        override suspend fun discard(selectionId: String) = app.playlistDocuments.discard(selectionId)
                    }, app.playlistRecovery, closeLibraryView = app::closePlaylistView,
                    resolveDirectMetadata = app.directPlaybackReads::metadata)
            }
        })[PlaylistEntryViewModel::class.java]
        recordDebugStartup("models-ready")
        var exactCallbacks: ProbeActivityUiCallbacks? = null
        val exactWindow = WatchWindowRuntime(this, onPowerChanged = { toastPresentation?.policyChanged() },
            onDisplayRetiring = { idleViewport.capture(currentIdleScene()) },
            onDisplayStateChanged = { display ->
                if (display != WatchDisplayState.ACTIVE) retireBackPreviewCopy()
                if (display == WatchDisplayState.ACTIVE) idleViewport.beginWake(currentIdleScene())
                else {
                    if (::libraryViewModel.isInitialized) libraryViewModel.onHidden()
                    if (::sourcesViewModel.isInitialized) sourcesViewModel.onHidden()
                    if (::listeningViewModel.isInitialized) listeningViewModel.onHidden()
                    if (::playlistsViewModel.isInitialized) playlistsViewModel.onHidden()
                    if (::playlistEntryViewModel.isInitialized) playlistEntryViewModel.onHidden()
                }
                val actualWindow = watchWindowRuntime
                if (uiPresentationBinding?.isCurrent == true && actualWindow != null) {
                    probeViewModel.setWindowPresented(actualWindow.visibility.value.visible && display == WatchDisplayState.ACTIVE)
                }
                pageRuntime?.onWindowVisibilityChanged()
                toastPresentation?.visibilityChanged()
                updateFeatureVisibility()
            }) { visibility ->
            if (!visibility.visible) { idleViewport.close(); clearBackPreviews() }
            toastPresentation?.visibilityChanged()
            if (uiPresentationBinding?.isCurrent == true) {
                probeViewModel.setWindowFocused(visibility.focused)
                probeViewModel.setWindowPresented(visibility.visible &&
                    watchWindowRuntime?.displayState?.value == WatchDisplayState.ACTIVE)
            }
            exactCallbacks?.onWindowVisibilityChanged()
            edgeBackAdmission?.recheck()
            transferViewModel.visibilityChanged()
            updateFeatureVisibility()
        }
        watchWindowRuntime = exactWindow
        val exactRuntime = ProbePageRuntime(
            uiState = { probeViewModel.uiState.value },
            window = exactWindow,
            activityPresentation = { uiPresentationBinding },
            appearance = appearanceViewModel,
            fonts = app.lyricsFontRuntime,
            background = playbackBackgroundViewModel,
        )
        pageRuntime = exactRuntime
        val callbacks = ProbeActivityUiCallbacks(exactRuntime, { uiPresentationBinding },
            lyricsEntryViewModel, fontPickerViewModel, lyricsDisplayViewModel.events)
        exactCallbacks = callbacks
        // bind invokes its initial callback before returning; attach only after filling the cell.
        val exactActivity = probeViewModel.bindUiPresentation(
            update = { state ->
                try { callbacks.onUiStateChanged(state) }
                finally {
                    idleViewport.sceneChanged(currentIdleScene())
                    edgeBackAdmission?.recheck()
                    transferViewModel.visibilityChanged()
                    updateFeatureVisibility()
                }
            },
            beforeNavigate = ::captureBackParent,
            retire = {
                clearBackPreviews()
                radioViewModel.setVisible(false)
                metadataLookupViewModel.setVisible(false)
                try { callbacks.close() }
                finally {
                    try { aboutViewModel.setVisible(false) }
                    finally {
                        try { backupViewModel.setVisible(false) }
                        finally {
                            try { dspViewModel.setVisible(false) }
                            finally {
                                try { fileOperationsViewModel.setVisible(false,
                                    preserveSystemConfirmation = isChangingConfigurations && app.fileOperations.systemDeletion.hasLaunchedConfirmation) }
                                finally { transferPresentationBinding?.close() }
                            }
                        }
                    }
                }
            },
        )
        uiPresentationBinding = exactActivity
        bindPaneNavigation(ProbePage.HELP, { aboutViewModel.backPreviewPane }, aboutViewModel::bindBackPreviewNavigation)
        bindPaneNavigation(ProbePage.LIBRARY, { libraryViewModel.backPreviewPane }, libraryViewModel::bindBackPreviewNavigation)
        backPaneReaders[ProbePage.SEARCH] = { libraryViewModel.backPreviewPane }
        bindPaneNavigation(ProbePage.SETTINGS_AUDIO, { preferencesViewModel.backPreviewPane }, preferencesViewModel::bindBackPreviewNavigation)
        ProbePage.entries.filter { it.isPreferencesEditorPage() }.forEach { page ->
            backPaneReaders[page] = { preferencesViewModel.backPreviewPane }
        }
        bindPaneNavigation(ProbePage.BACKUP, { backupViewModel.backPreviewPane }, backupViewModel::bindBackPreviewNavigation)
        bindPaneNavigation(ProbePage.QUEUE, { queueViewModel.backPreviewPane }, queueViewModel::bindBackPreviewNavigation)
        fun onlinePage(): ProbePage = probeViewModel.uiState.value.page.takeIf {
            it in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH)
        } ?: ProbePage.ONLINE
        fun mapOnline(pane: ProbePaneVisit): ProbePaneVisit =
            if (onlinePage() == ProbePage.SEARCH && onlineViewModel.isBackPreviewSharedSearchRoot(pane.key))
                libraryViewModel.backPreviewPane else ownedPane(BackPaneOwner.ONLINE, pane)
        bindMappedPaneNavigation(::onlinePage, ::mapOnline,
            { key -> if (onlinePage() == ProbePage.SEARCH && onlineViewModel.isBackPreviewSharedSearchRoot(key))
                libraryViewModel.backPreviewPane.key else OwnedBackPaneKey(BackPaneOwner.ONLINE, key) },
            onlineViewModel::bindBackPreviewNavigation)
        listOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH).forEach { page ->
            backPaneReaders[page] = { mapOnline(onlineViewModel.backPreviewPane) }
        }
        fun playlistsPane() = ownedPane(BackPaneOwner.PLAYLISTS, playlistsViewModel.backPreviewPane)
        fun mapPlaylistEntry(pane: ProbePaneVisit): ProbePaneVisit =
            if (playlistEntryViewModel.isBackPreviewRoot(pane.key)) playlistsPane()
            else ownedPane(BackPaneOwner.PLAYLIST_ENTRY, pane)
        bindMappedPaneNavigation({ ProbePage.PLAYLISTS }, { ownedPane(BackPaneOwner.PLAYLISTS, it) },
            { OwnedBackPaneKey(BackPaneOwner.PLAYLISTS, it) }, playlistsViewModel::bindBackPreviewNavigation)
        bindMappedPaneNavigation({ ProbePage.PLAYLISTS }, ::mapPlaylistEntry,
            { key -> if (playlistEntryViewModel.isBackPreviewRoot(key)) playlistsPane().key
                else OwnedBackPaneKey(BackPaneOwner.PLAYLIST_ENTRY, key) }, playlistEntryViewModel::bindBackPreviewNavigation)
        backPaneReaders[ProbePage.PLAYLISTS] = { mapPlaylistEntry(playlistEntryViewModel.backPreviewPane) }
        systemDeletionPresentation = app.fileOperations.systemDeletion.bindPresentation(lifecycleScope,
            eligible = { featureForeground && exactActivity.isCurrent && exactWindow.visibility.value.visible &&
                probeViewModel.uiState.value.page == ProbePage.LIBRARY },
            launch = { pendingIntent ->
                systemDeletionResultTicket = app.fileOperations.systemDeletion.savedTicket()
                try { systemDeletionLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(pendingIntent.intentSender).build()) }
                catch (failure: Exception) { systemDeletionResultTicket = null; throw failure }
            })
        transferPresentationBinding = transferViewModel.bindPresentation(
            readSelected = { exactActivity.isCurrent && probeViewModel.uiState.value.page == ProbePage.TRANSFER }) {
            transferForeground && exactActivity.isCurrent && exactWindow.visibility.value.visible && !edgeBackInProgress &&
                probeViewModel.uiState.value.page == ProbePage.TRANSFER
        }
        // The initial bind callback ran before this cell existed; record its real retained route now.
        callbacks.noteActualRoute(probeViewModel.uiState.value)
        updateFeatureVisibility()
        exactRuntime.attachActivity(exactActivity)
        // A fresh Activity retires its predecessor's window visit even when both snapshots are visible.
        probeViewModel.setWindowPresented(false)
        probeViewModel.setWindowFocused(exactWindow.visibility.value.focused)
        probeViewModel.setWindowPresented(exactWindow.visibility.value.visible)
        if (savedInstanceState == null) acceptLaunchIntent(intent)
        edgeBackAdmission = ProbeEdgeBackAdmission(
            readScope = {
                val actual = probeViewModel.uiState.value
                if (featureForeground && exactActivity.isCurrent && exactWindow.visibility.value.visible) {
                    ProbeEdgeBackScope(actual.page, exactActivity, exactRuntime.sourceEpoch.value, exactRuntime.windowEpoch.value,
                        if (actual.page == ProbePage.PLAYBACK) ProbeEdgeBackDestination.LEAVE_ROOT
                        else ProbeEdgeBackDestination.PAGE_BACK, currentBackPane(actual.page))
                } else null
            }, blocked = ::edgeBackUiBlocked, hideUi = ::hideEdgeBackUi, restoreUi = ::restoreEdgeBackUi,
            handoffBackScene = ::retainCompletedEdgeBackScene,
            onBackCompleted = ::recordCompletedEdgeBack,
            dispatchBack = { token -> onlineViewModel.dispatchEdgeBack(token) { onBackPressedDispatcher.onBackPressed() } },
            releaseInput = { token ->
                onlineViewModel.releaseEdgeBack(token)
                probeViewModel.endPageMotion(token)
            }, dispatchRoot = { token ->
                requestAndroidWatchHome(this) {
                    isCurrentEdgeBack(token) && probeViewModel.uiState.value.page == ProbePage.PLAYBACK
                }
            })
        registerForegroundPresentation()
        recordDebugStartup("presentation-setup-complete")
        val swipeHost = WatchNativeSwipeAdmissionHost(this, ::hasNativeInternalBackTarget) {
            edgeBackAdmission?.available == true
        }
        val composeContent = ComposeView(this)
        composeContent.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeContent.setContent {
            DebugRoundMaskFrame(debugRoundMask.value) {
                val appearanceState by appearanceViewModel.state.collectAsStateWithLifecycle()
                val preferencesState by preferencesViewModel.uiState.collectAsStateWithLifecycle()
                var contentReady by remember(exactActivity) { mutableStateOf(false) }
                var crownQuestionPending by remember(exactActivity) { mutableStateOf(false) }
                var crownQuestionShape by remember(exactActivity) { mutableStateOf<ScreenShape?>(null) }
                var showReadRecovery by remember(exactActivity) { mutableStateOf(false) }
                val appearanceReadFinished = !appearanceState.requiresRead ||
                    appearanceState.operation == AppearanceOperation.IDLE &&
                    (appearanceState.appearanceIssue != null || appearanceState.themeIssue != null ||
                        appearanceState.backgroundIssue != null)
                val savedValuesKnown = preferencesState.storage is PreferencesState.Ready &&
                    appearanceReadFinished
                val readyPreferences = preferencesState.storage as? PreferencesState.Ready
                val crownQuestionRequired = savedValuesKnown && preferencesState.shouldAskHasCrown
                val crownProfileConfirmed = readyPreferences?.preferences?.hasCrown != null
                val showCrownQuestion = !crownProfileConfirmed && (crownQuestionPending || crownQuestionRequired)
                SideEffect {
                    if (crownQuestionRequired) {
                        crownQuestionPending = true
                        crownQuestionShape = readyPreferences?.preferences?.screenShape
                    } else if (crownProfileConfirmed) crownQuestionPending = false
                }
                LaunchedEffect(savedValuesKnown) {
                    // Saved shape must be known; completed appearance errors retain their existing safe fallback.
                    // Admission is once per Activity; later editor reads cannot replace its pages.
                    if (savedValuesKnown) contentReady = true
                }
                LaunchedEffect(contentReady) {
                    if (contentReady) recordDebugStartup("content-admitted")
                    else {
                        delay(STARTUP_READ_RECOVERY_DELAY_MS)
                        showReadRecovery = true
                    }
                }
                val contentEpoch = startupContentEpoch
                LaunchedEffect(contentReady, contentEpoch, showCrownQuestion) {
                    // 首问先完成；必要播放连接保持独立，业务维护等待正常页面就绪。
                    if (contentReady && !showCrownQuestion) noteStartupContentAdmitted(exactActivity, contentEpoch)
                }
                val displayEditor = lyricsDisplayViewModel.editor
                LaunchedEffect(exactRuntime, appearanceState.appearance) { exactRuntime.onAppearanceChanged() }
                if (!contentReady) {
                    ProbeTheme {
                        ProbeStartupReadRecovery(preferencesState, preferencesViewModel, appearanceState,
                            appearanceViewModel, showReadRecovery)
                    }
                } else WatchThemeScope(appearanceState.theme.effectiveManifest.palette, appearanceState.appearance.effective) {
                    ProbeTheme {
                        if (showCrownQuestion) {
                            val windowVisibility by exactWindow.visibility.collectAsStateWithLifecycle()
                            val displayState by exactWindow.displayState.collectAsStateWithLifecycle()
                            val questionMayUse = {
                                exactActivity.isCurrent && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                    exactWindow.visibility.value.visible && exactWindow.displayState.value == WatchDisplayState.ACTIVE
                            }
                            val physicalCircle = completeRoundClipInWindow(this).takeIf { LocalConfiguration.current.isScreenRound }
                            WatchCrownProfileQuestion(preferencesState,
                                screenShape = readyPreferences?.preferences?.screenShape ?: crownQuestionShape ?: preferencesState.effective.screenShape,
                                physicalCircle = physicalCircle, ownerKey = exactActivity,
                                visible = exactActivity.isCurrent && windowVisibility.visible && displayState == WatchDisplayState.ACTIVE,
                                isPresentedNow = questionMayUse,
                                onAnswer = { if (questionMayUse()) preferencesViewModel.answerHasCrown(it) },
                                onReload = { if (questionMayUse()) preferencesViewModel.reloadCrownProfile() },
                                onRetryRead = { if (questionMayUse()) preferencesViewModel.retryRead() })
                        } else ProbeApp(probeViewModel, preferencesViewModel, queueViewModel,
                            libraryViewModel, sourcesViewModel, fileOperationsViewModel, libraryTrackLyricsViewModel, libraryTrackPlaylistsViewModel, listeningViewModel, playlistsViewModel,
                            playlistEntryViewModel, appearanceViewModel, transferViewModel, onlineViewModel, radioViewModel, metingSettingsViewModel, metadataLookupViewModel, dspViewModel, aboutViewModel, backupViewModel, playbackBackgroundViewModel,
                            lyricsEntryViewModel, displayEditor, lyricsDisplayViewModel, fontPickerViewModel, lyricsPickerViewModel,
                            appearancePickerViewModel, exactRuntime, exactWindow, exactActivity, this)
                    }
                }
            }
        }
        swipeHost.addView(composeContent, android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(swipeHost)
    }

    private fun hasNativeInternalBackTarget(): Boolean {
        val window = watchWindowRuntime ?: return true
        if (!::probeViewModel.isInitialized || uiPresentationBinding?.isCurrent != true || !featureForeground ||
            !window.visibility.value.visible || window.displayState.value != WatchDisplayState.ACTIVE) return true
        if (probeViewModel.uiState.value.page != ProbePage.PLAYBACK) return true
        if (!::preferencesViewModel.isInitialized || preferencesViewModel.uiState.value.shouldAskHasCrown) return true
        return hasEdgeBackHandoff || edgeBackUiBlocked()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptDebugRoundMaskIntent(intent)
        acceptLaunchIntent(intent)
    }

    private fun acceptDebugRoundMaskIntent(source: Intent?) {
        val requested = debugRoundMaskRequested(source) ?: return
        if (saveDebugRoundMask(this, requested)) debugRoundMask.value = requested
    }

    override fun onStart() {
        super.onStart()
        // Lifecycle's post-start dispatch may follow this callback on newer Android versions.
        registerForegroundPresentation(started = true)
    }

    /** A delayed presentation bind has the same owners as one installed before onStart. */
    private fun registerForegroundPresentation(started: Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        // STOP clears this binding even if a retired presentation can no longer clear foreground flags.
        val exactActivity = uiPresentationBinding?.takeIf { it.isCurrent } ?: return
        if (!started || (featureForeground && lyricsUiPlaybackBinding != null)) return
        startupContentAdmitted = false
        startupContentEpoch = Any()
        lyricsUiPlaybackBinding = (application as MeloXApplication).lyricsEntryOwner.playback
            .bindUi(probeViewModel.lyricsPlayback, lifecycleScope)
        transferForeground = true
        featureForeground = true
        transferViewModel.visibilityChanged()
        (application as MeloXApplication).onUiForeground(exactActivity)
        updateFeatureVisibility()
        probeViewModel.onForeground()
    }

    override fun onStop() {
        clearBackPreviews()
        startupContentAdmitted = false
        startupContentEpoch = Any()
        lyricsUiPlaybackBinding?.close()
        lyricsUiPlaybackBinding = null
        val exactActivity = uiPresentationBinding
        if (exactActivity?.isCurrent == true) {
            transferForeground = false
            featureForeground = false
            transferViewModel.visibilityChanged()
            updateFeatureVisibility()
            probeViewModel.onBackground()
            sourcesViewModel.onBackground()
            (application as MeloXApplication).onUiBackground(exactActivity)
        }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        libraryLyricsLaunchOwner.save(outState)
        outState.putString(SYSTEM_DELETION_RESULT_STATE,
            (application as MeloXApplication).fileOperations.systemDeletion.savedTicket() ?: systemDeletionResultTicket)
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        watchWindowRuntime?.windowFocusChanged(hasFocus)
        if (::probeViewModel.isInitialized && uiPresentationBinding?.isCurrent == true) {
            probeViewModel.setWindowFocused(hasFocus)
            updateFeatureVisibility()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) consumingWakeTouch = watchWindowRuntime?.onDisplayActivity() == true
        if (consumingWakeTouch) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) consumingWakeTouch = false
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (BuildConfig.DEBUG && event.actionMasked == MotionEvent.ACTION_SCROLL && debugInputMayRecord()) {
            android.util.Log.d("MeloXInput", "kind=scroll source=${event.source} " +
                "axis=${event.getAxisValue(MotionEvent.AXIS_SCROLL)} v=${event.getAxisValue(MotionEvent.AXIS_VSCROLL)} " +
                "focused=${window.decorView.hasWindowFocus()}")
        }
        if (event.actionMasked == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) &&
            watchWindowRuntime?.onDisplayActivity() == true) return true
        return super.dispatchGenericMotionEvent(event)
    }

    private fun recordDebugStartup(phase: String) {
        if (BuildConfig.DEBUG) android.util.Log.d("MeloXStartup",
            "phase=$phase elapsed_ms=${SystemClock.elapsedRealtime() - debugStartupStartedMs}")
    }

    /** Bounded local Debug evidence; no input text, media URI or device identity is recorded. */
    private fun debugInputMayRecord(): Boolean {
        if (!BuildConfig.DEBUG || !::probeViewModel.isInitialized ||
            probeViewModel.uiState.value.page != ProbePage.PLAYBACK) return false
        val now = SystemClock.elapsedRealtime()
        if (now < nextDebugInputMs) return false
        nextDebugInputMs = now + 1_000L
        return true
    }

    override fun onDestroy() {
        backPaneBindings.forEach { it.close() }
        backPaneBindings.clear()
        backPaneReaders.clear()
        idleViewport.close()
        closeCompletedEdgeBackScene()
        clearCompletedEdgeBackTransition(edgeBackCompletedReturn)
        edgeBackAdmission?.close()
        lyricsUiPlaybackBinding?.close()
        lyricsUiPlaybackBinding = null
        if (uiPresentationBinding?.isCurrent == true && ::aboutViewModel.isInitialized) aboutViewModel.setVisible(false)
        if (uiPresentationBinding?.isCurrent == true && ::onlineViewModel.isInitialized) onlineViewModel.setVisible(false)
        if (uiPresentationBinding?.isCurrent == true && ::radioViewModel.isInitialized) radioViewModel.setVisible(false)
        if (uiPresentationBinding?.isCurrent == true && ::metingSettingsViewModel.isInitialized) metingSettingsViewModel.setVisible(false)
        if (uiPresentationBinding?.isCurrent == true && ::metadataLookupViewModel.isInitialized) metadataLookupViewModel.setVisible(false)
        if (uiPresentationBinding?.isCurrent == true && ::dspViewModel.isInitialized) dspViewModel.setVisible(false)
        if (uiPresentationBinding?.isCurrent == true && ::fileOperationsViewModel.isInitialized) {
            val deletion = (application as MeloXApplication).fileOperations.systemDeletion
            val preserve = isChangingConfigurations && deletion.hasLaunchedConfirmation
            fileOperationsViewModel.setVisible(false, preserveSystemConfirmation = preserve)
        }
        if (isChangingConfigurations) systemDeletionPresentation?.closeForRecreation() else systemDeletionPresentation?.close()
        systemDeletionPresentation = null
        try {
            transferPresentationBinding?.close()
            transferPresentationBinding = null
            watchWindowRuntime?.close()
        } finally {
            try {
                uiPresentationBinding?.close()
            } finally {
                pageRuntime?.close()
                super.onDestroy()
            }
        }
    }

    private fun noteStartupContentAdmitted(expected: ProbeUiPresentation.Binding, epoch: Any) {
        if (uiPresentationBinding !== expected || !expected.isCurrent || !featureForeground ||
            startupContentEpoch !== epoch) return
        startupContentAdmitted = true
        updateFeatureVisibility()
    }

    private fun updateFeatureVisibility() {
        val exactActivity = uiPresentationBinding?.takeIf { it.isCurrent } ?: return
        if (!::onlineViewModel.isInitialized) return
        val contentPresented = featureForeground && watchWindowRuntime?.visibility?.value?.visible == true &&
            watchWindowRuntime?.displayState?.value == WatchDisplayState.ACTIVE
        (application as MeloXApplication).setUiContentVisible(exactActivity,
            startupContentAdmitted && contentPresented)
        val visible = contentPresented && !edgeBackInProgress
        if (::queueViewModel.isInitialized && !visible) queueViewModel.cancelDrawingReads()
        val page = probeViewModel.uiState.value.page
        if (::queueViewModel.isInitialized && (!contentPresented || page != ProbePage.QUEUE)) queueViewModel.discardRetiredEditor()
        sourcesViewModel.notePageSelected(page == ProbePage.LIBRARY && libraryViewModel.uiState.value.screen == LibraryScreen.SOURCES ||
            page == ProbePage.SETTINGS_LIBRARY,
            libraryViewModel.navigation.value, sourcesHostPage(page))
        if (page == ProbePage.SEARCH && !onlineViewModel.isSharedSearchPage) onlineViewModel.prepareSharedSearch()
        val onlinePage = page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH)
        onlineViewModel.setVisible(visible && onlinePage, retainEdgeBack = edgeBackInProgress && onlinePage &&
            featureForeground && watchWindowRuntime?.visibility?.value?.visible == true)
        radioViewModel.setVisible(visible && page == ProbePage.RADIO)
        if (::metingSettingsViewModel.isInitialized) metingSettingsViewModel.setVisible(visible && page == ProbePage.METING)
        if (::metadataLookupViewModel.isInitialized && (!visible || page !in setOf(ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP))) {
            metadataLookupViewModel.setVisible(false)
        }
        if (::fileOperationsViewModel.isInitialized) {
            val deletion = (application as MeloXApplication).fileOperations.systemDeletion
            val selected = page == ProbePage.LIBRARY
            fileOperationsViewModel.setVisible(visible && selected,
                preserveSystemConfirmation = selected && deletion.hasLaunchedConfirmation)
            deletion.visibilityChanged()
        }
        if (::libraryTrackLyricsViewModel.isInitialized && (!visible || page != ProbePage.LIBRARY ||
                libraryViewModel.uiState.value.screen != LibraryScreen.DETAIL)) libraryTrackLyricsViewModel.setVisible(false)
        if (::libraryTrackPlaylistsViewModel.isInitialized && (!visible || page != ProbePage.LIBRARY ||
                libraryViewModel.uiState.value.screen != LibraryScreen.DETAIL)) libraryTrackPlaylistsViewModel.hide()
        if (::dspViewModel.isInitialized) dspViewModel.setVisible(visible && page == ProbePage.DSP)
        if (::aboutViewModel.isInitialized) aboutViewModel.setVisible(visible && page == ProbePage.HELP)
        if (::backupViewModel.isInitialized) {
            backupViewModel.setPageSelected(page == ProbePage.BACKUP)
            if (!visible || page != ProbePage.BACKUP || backupViewModel.state.value.targetPickerPending) {
                backupViewModel.setVisible(false, retainEdgeBack = retainsPageBack(ProbePage.BACKUP))
            }
        }
    }

    internal fun isEdgeBackUiEpochCurrent(epoch: Any): Boolean =
        uiPresentationBinding?.isCurrent == true && edgeBackUiEpoch === epoch

    internal fun launchLibraryLyrics(request: LibraryLyricsPickerRequest) {
        if (!featureForeground || watchWindowRuntime?.visibility?.value?.visible != true || edgeBackInProgress ||
            probeViewModel.uiState.value.page != ProbePage.LIBRARY || libraryTrackLyricsViewModel.state.value.pickerRequest != request) return
        if (!libraryLyricsLaunchOwner.reserve(request)) {
            libraryTrackLyricsViewModel.pickerUnavailable(request.requestId)
            return
        }
        val intent = Intent(if (request.export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (request.export) "text/plain" else "*/*"
            if (request.export) putExtra(Intent.EXTRA_TITLE, "lyrics.lrc")
            else putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/octet-stream", "application/x-lrc"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                if (request.export) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        }
        libraryTrackLyricsViewModel.pickerLaunched(request.requestId)
        try { libraryLyricsPicker.launch(intent) }
        catch (_: android.content.ActivityNotFoundException) {
            libraryLyricsLaunchOwner.launchFailed(request.requestId)
            libraryTrackLyricsViewModel.pickerUnavailable(request.requestId)
        } catch (_: SecurityException) {
            libraryLyricsLaunchOwner.launchFailed(request.requestId)
            libraryTrackLyricsViewModel.pickerUnavailable(request.requestId)
        }
    }

    internal fun currentEdgeBackDrawingScope(): ProbeEdgeBackScope? = edgeBackAdmission?.currentDrawingScope()
    internal fun currentHeaderDrawingScope(): ProbeEdgeBackScope? {
        val exact = uiPresentationBinding ?: return null
        val runtime = pageRuntime ?: return null
        if (!featureForeground || !exact.isCurrent || watchWindowRuntime?.visibility?.value?.visible != true) return null
        val page = probeViewModel.uiState.value.page
        return ProbeEdgeBackScope(page, exact, runtime.sourceEpoch.value, runtime.windowEpoch.value, pane = currentBackPane(page))
    }
    internal fun bindToastPresentation(exact: WatchToastPresentation): AutoCloseable {
        if (toastPresentation !== exact) { toastPresentation?.close(); toastPresentation = exact }
        return AutoCloseable {
            exact.close()
            if (toastPresentation === exact) toastPresentation = null
        }
    }
    internal fun currentEdgeBackScene(): ProbeStaticBackScene? = edgeBackAdmission?.backScene ?: edgeBackHandoff
    internal fun onEdgeBackSceneLost(scene: ProbeStaticBackScene) {
        if (edgeBackHandoff === scene) closeCompletedEdgeBackScene(scene)
        else edgeBackAdmission?.onBackSceneLost(scene)
    }
    private fun retainCompletedEdgeBackScene(scene: ProbeStaticBackScene, actual: ProbeEdgeBackScope): Boolean {
        closeCompletedEdgeBackScene(preserveTransition = true)
        if (scene.isPaneScene && edgeBackCompletedPane?.let {
            it.page == actual.route && it.target == actual.pane
        } != true) return false
        if (!scene.beginHandoff(actual)) return false
        edgeBackHandoff = scene
        return true
    }
    private fun recordCompletedEdgeBack(from: ProbeEdgeBackScope, actual: ProbeEdgeBackScope) {
        edgeBackCompletedReturn = from.route to actual.route
        edgeBackCompletedScope = actual
        if (from.route != actual.route) backPreviews.returned(from.route, actual.route)
        else edgeBackCompletedPane = edgeBackReturnedPane?.takeIf {
            it.page == actual.route && it.from == from.pane && it.target == actual.pane
        }
        edgeBackReturnedPane = null
    }
    internal fun closeCompletedEdgeBackScene(expected: ProbeStaticBackScene? = edgeBackHandoff,
        preserveTransition: Boolean = true) {
        if (expected == null || edgeBackHandoff !== expected) return
        edgeBackHandoff = null
        if (!preserveTransition) clearCompletedEdgeBackTransition(edgeBackCompletedReturn)
        expected.close()
    }
    internal fun clearCompletedEdgeBackTransition(expected: Pair<ProbePage, ProbePage>?) {
        if (expected == null || edgeBackCompletedReturn !== expected) return
        edgeBackCompletedReturn = null
        edgeBackCompletedScope = null
        edgeBackCompletedPane = null
    }
    internal fun onCompletedBackNavigationSettled(page: ProbePage, settled: Boolean) {
        val exact = edgeBackCompletedReturn ?: return
        if (settled && page == exact.second && probeViewModel.uiState.value.page == page)
            clearCompletedEdgeBackTransition(exact)
    }
    internal fun noteEdgeBackTargetAnchor(page: ProbePage, selected: ProbePageRuntime.SelectionBinding?,
        anchor: io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor?) {
        if (anchor != null && selected?.selectedNow(page) == true && probeViewModel.uiState.value.page == page)
            liveListAnchor = page to anchor
        edgeBackHandoff?.noteLiveTarget(page, selected, anchor)
    }
    internal fun onEdgeBackTargetDrawn(page: ProbePage, selected: ProbePageRuntime.SelectionBinding?) {
        val scene = edgeBackHandoff ?: return
        if (scene.isPaneScene) return
        if (scene.targetWasDrawn(page, selected)) closeCompletedEdgeBackScene(scene, preserveTransition = true)
    }
    internal fun noteEdgeBackPaneTargetAnchor(page: ProbePage, pane: ProbePaneVisit?,
        selected: ProbePageRuntime.SelectionBinding?, anchor: io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor?) {
        if (pane != currentBackPane(page)) return
        edgeBackHandoff?.noteLiveTarget(page, selected, anchor, pane)
    }
    internal fun onEdgeBackPaneTargetDrawn(page: ProbePage, pane: ProbePaneVisit?, selected: ProbePageRuntime.SelectionBinding?) {
        val scene = edgeBackHandoff ?: return
        if (scene.isPaneScene && pane == currentBackPane(page) && scene.targetWasDrawn(page, selected, pane))
            closeCompletedEdgeBackScene(scene, preserveTransition = true)
    }
    internal fun onEdgeBackDrawingLost(surface: ProbeEdgeBackSurfaceLease) { edgeBackAdmission?.onDrawingLost(surface) }
    internal fun beginEdgeBack(selection: ProbePageRuntime.SelectionBinding, imeVisible: Boolean,
        geometry: WatchEdgeBackGeometry?, drawing: ProbeEdgeBackDrawing,
        prepareBack: ((WatchEdgeBackGeometry) -> ProbeStaticBackScene?)? = null, eligible: () -> Boolean): Any? {
        if (imeVisible || geometry == null) return null
        val admission = edgeBackAdmission ?: return null
        edgeBackReturnedPane = null
        val surface = drawing.claim(selection, geometry, eligible) ?: return null
        var scene: ProbeStaticBackScene? = null
        try {
            // The exact front is pinned first; immutable target preparation still precedes hideUi retirement.
            scene = prepareBack?.invoke(geometry)
            return admission.begin(selection, geometry, surface, scene).also {
                if (it == null) { try { scene?.close() } finally { surface.releaseUnadmitted() } }
            }
        } catch (failure: Throwable) {
            try { scene?.close() } finally { surface.releaseUnadmitted() }
            throw failure
        }
    }
    internal fun moveEdgeBack(token: Any, distancePx: Double) { edgeBackAdmission?.drag(token, distancePx) }
    internal fun settleEdgeBack(token: Any, navigate: Boolean, scope: CoroutineScope, eligible: () -> Boolean): Boolean =
        edgeBackAdmission?.settle(token, navigate, scope, eligible) == true
    internal fun onEdgeBackGeometryChanged(geometry: WatchEdgeBackGeometry?) { edgeBackAdmission?.onGeometryChanged(geometry) }
    internal fun recheckEdgeBack() {
        edgeBackAdmission?.recheck()
        val scene = edgeBackHandoff
        if (scene != null && !scene.valid) closeCompletedEdgeBackScene(scene)
        val exact = edgeBackCompletedScope
        if (exact != null && edgeBackAdmission?.currentDrawingScope()?.let(exact::matches) != true)
            clearCompletedEdgeBackTransition(edgeBackCompletedReturn)
    }
    internal fun isCurrentEdgeBack(token: Any): Boolean = edgeBackAdmission?.isCurrent(token) == true
    internal fun cancelEdgeBack(token: Any) { edgeBackAdmission?.cancel(token) }
    internal fun completeEdgeBack(token: Any) { edgeBackAdmission?.complete(token) }

    /** Claim reads live command/draft owners; visibility retirement must not become an input commit. */
    private fun edgeBackUiBlocked(): Boolean {
        val actual = probeViewModel.uiState.value
        val input = probeViewModel.playbackInput
        if (backCaptureTicket != null || probeViewModel.pageMotionBlocked || input.busy || probeViewModel.mediaVolume.busy || probeViewModel.mediaOutput.busy ||
            actual.isReading || actual.playbackCommandPending || probeViewModel.playbackCommandBusy || actual.sleepTimerCommandPending || radioViewModel.state.value.working ||
            input.rotaryPending.value || input.mainState.value.phase != PlaybackProgressInputPhase.IDLE ||
            input.independentState.value.phase != PlaybackProgressInputPhase.IDLE || preferencesViewModel.uiState.value.isSaving ||
            lyricsEntryViewModel.uiState.value.saving || lyricsDisplayViewModel.editor.state.value.working ||
            appearanceViewModel.state.value.busy || dspViewModel.state.value.working || metingSettingsViewModel.state.value.working ||
            aboutViewModel.state.value.working ||
            backupViewModel.state.value.working || playlistsViewModel.uiState.value.saving || playlistEntryViewModel.uiState.value.saving ||
            libraryTrackLyricsViewModel.state.value.busy || libraryTrackPlaylistsViewModel.state.value.busy || libraryViewModel.uiState.value.displayNameBusy ||
            fileOperationsViewModel.state.value.busy || libraryViewModel.uiState.value.sortSaving || sourcesViewModel.uiState.value.working) return true
        val files = fileOperationsViewModel.state.value
        val local = libraryViewModel.uiState.value
        val source = sourcesViewModel.uiState.value
        val lists = playlistsViewModel.uiState.value
        return when (actual.page) {
            ProbePage.QUEUE -> queueViewModel.uiState.value.editor?.submitted == true
            ProbePage.RADIO -> radioViewModel.state.value.confirmation != null || radioViewModel.state.value.cleanupPending
            ProbePage.ONLINE, ProbePage.LISTEN_NOW -> onlineViewModel.edgeBackBlocked
            ProbePage.SEARCH -> onlineViewModel.edgeBackBlocked || local.playDraft != null || local.playPreparing
            ProbePage.LIBRARY -> local.sortEdit != null || local.playDraft != null || local.playPreparing ||
                files.batch != null || files.single != null || files.draft != null || files.editor != null || files.preview != null || files.recovery != null ||
                local.screen == LibraryScreen.DETAIL && (local.detailPanel != LibraryDetailPanel.TRACK ||
                    libraryTrackPlaylistsViewModel.state.value.trackKey == local.detail?.trackKey &&
                        (libraryTrackPlaylistsViewModel.state.value.create != null || libraryTrackPlaylistsViewModel.state.value.add != null) ||
                    libraryTrackLyricsViewModel.state.value.trackKey == local.detail?.trackKey && libraryTrackLyricsViewModel.state.value.hasDraft) ||
                local.screen == LibraryScreen.SOURCES && (source.selected != null || source.importPreview != null ||
                    source.removePreview != null || source.relinkPreview != null || source.relinkUndoPreview != null ||
                    source.filterDraft != null || source.awaitingPicker || source.drainingPicker)
            ProbePage.PLAYLISTS -> lists.playDraft != null || lists.playPending ||
                playlistsViewModel.backPreviewBlocked || playlistEntryViewModel.backPreviewBlocked
            ProbePage.SETTINGS_LIBRARY -> source.filterDraft != null || source.awaitingPicker || source.drainingPicker
            ProbePage.HELP -> aboutViewModel.state.value.pickerRequest != null || aboutViewModel.state.value.waitingForPicker
            ProbePage.METING -> metingSettingsViewModel.state.value.draft != null || metingSettingsViewModel.state.value.deleteConfirmation ||
                metingSettingsViewModel.state.value.report != null
            ProbePage.DSP -> dspViewModel.state.value.previewEnabled
            ProbePage.BACKUP -> backupViewModel.state.value.targetPickerPending ||
                backupViewModel.state.value.pickerPending
            ProbePage.LYRICS_FONTS, ProbePage.LYRICS_ASSOCIATION, ProbePage.LYRICS_OFFSET,
                ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP -> true
            else -> false
        }
    }

    /** A finite call sequence uses the existing owners, with no additional observer registrations. */
    private fun edgeUiTransitions(vararg calls: () -> Unit) {
        var failure: Throwable? = null
        calls.forEach { call -> try { call() } catch (error: Throwable) {
            if (failure == null) failure = error else if (failure !== error) failure?.addSuppressed(error)
        } }
        failure?.let { throw it }
    }

    private fun hideEdgeBackUi(token: Any) {
        val presentation = uiPresentationBinding ?: error("Page motion has no current presentation")
        val route = probeViewModel.uiState.value.page
        val admitted = if (route in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH)) {
            onlineViewModel.suspendForEdgeBack(token) { probeViewModel.beginPageMotion(token, presentation) }
        } else probeViewModel.beginPageMotion(token, presentation)
        check(admitted) { "Page motion admission is unavailable" }
        val localScreen = libraryViewModel.uiState.value.screen
        val localHome = libraryViewModel.uiState.value.level == LibraryLevel.LOCAL_HOME
        edgeUiTransitions(
            ::updateFeatureVisibility,
            { if (route in setOf(ProbePage.LIBRARY, ProbePage.SEARCH)) libraryViewModel.onHidden() },
            { if (route == ProbePage.LIBRARY && localScreen == LibraryScreen.SOURCES || route == ProbePage.SETTINGS_LIBRARY) sourcesViewModel.onHidden() },
            { if (route == ProbePage.LIBRARY && (localHome || localScreen in setOf(LibraryScreen.HISTORY, LibraryScreen.STATISTICS)) ||
                route == ProbePage.LISTEN_NOW && onlineViewModel.state.value.screen == OnlineScreen.HOME) listeningViewModel.onHidden() },
            { if (route == ProbePage.PLAYLISTS) playlistsViewModel.onHidden(retainEdgeBack = retainsPlaylistBack()) },
            transferViewModel::visibilityChanged)
    }

    private fun restoreEdgeBackUi() {
        val runtime = pageRuntime ?: return
        val binding = uiPresentationBinding ?: return
        val route = probeViewModel.uiState.value.page
        val source = runtime.sourceEpoch.value
        val window = runtime.windowEpoch.value
        val epoch = edgeBackUiEpoch
        fun current(): Boolean = !edgeBackInProgress && binding.isCurrent && uiPresentationBinding === binding && featureForeground &&
            watchWindowRuntime?.visibility?.value?.visible == true && probeViewModel.uiState.value.page == route &&
            runtime.sourceEpoch.value === source && runtime.windowEpoch.value === window && edgeBackUiEpoch === epoch
        val localScreen = libraryViewModel.uiState.value.screen
        val localHome = libraryViewModel.uiState.value.level == LibraryLevel.LOCAL_HOME
        val onlineScreen = onlineViewModel.state.value.screen
        edgeUiTransitions(
            ::updateFeatureVisibility,
            { if (current() && (route == ProbePage.LIBRARY || route == ProbePage.SEARCH &&
                onlineScreen in setOf(OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG))) libraryViewModel.onVisible() },
            { if (current() && (route == ProbePage.LIBRARY && localScreen == LibraryScreen.SOURCES || route == ProbePage.SETTINGS_LIBRARY))
                sourcesViewModel.onVisible(libraryViewModel.navigation.value, sourcesHostPage(route)) },
            { if (current() && (route == ProbePage.LIBRARY && (localHome || localScreen in setOf(LibraryScreen.HISTORY, LibraryScreen.STATISTICS)) ||
                route == ProbePage.LISTEN_NOW && onlineScreen == OnlineScreen.HOME)) {
                    if (route == ProbePage.LIBRARY && localHome) listeningViewModel.onSummaryVisible()
                    else listeningViewModel.onVisible(if (route == ProbePage.LISTEN_NOW) LibraryScreen.HISTORY else localScreen)
                } },
            { if (current() && route == ProbePage.PLAYLISTS) playlistsViewModel.onVisible() },
            { if (current() && route == ProbePage.BACKUP && !backupViewModel.state.value.targetPickerPending) backupViewModel.setVisible(true) },
            { if (current()) transferViewModel.visibilityChanged() })
    }

    internal fun openProjectPage(url: String) {
        if (!ProjectChannels.acceptsPage(url)) {
            aboutViewModel.externalUnavailable()
            return
        }
        try { startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }
        catch (_: ActivityNotFoundException) { aboutViewModel.externalUnavailable() }
        catch (_: SecurityException) { aboutViewModel.externalUnavailable() }
    }

    private fun acceptLaunchIntent(source: Intent?) {
        if (PlaybackCommands.opensPlayback(source)) {
            probeViewModel.showPage(ProbePage.PLAYBACK)
            return
        }
        acceptExternalAudio(source)
    }

    @Suppress("DEPRECATION")
    private fun acceptExternalAudio(source: Intent?) {
        val sourceIntent = source ?: return
        if (sourceIntent.action !in setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND)) return
        val uri = try {
            if (sourceIntent.action == Intent.ACTION_VIEW) sourceIntent.data
            else if (android.os.Build.VERSION.SDK_INT >= 33) sourceIntent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
            else sourceIntent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        } catch (_: RuntimeException) { null }
        catch (_: OutOfMemoryError) { null }
        probeViewModel.showPage(ProbePage.LIBRARY)
        libraryViewModel.show(LibraryScreen.SOURCES)
        sourcesViewModel.cancelReauthorization()
        sourcesViewModel.notePageSelected(true, libraryViewModel.navigation.value)
        sourcesViewModel.selected(LocalSourceKind.DOCUMENT, uri, sourceIntent.flags)
    }
}

/** A current Window frame may draw before its Page obtains work and input admission. */
internal val LocalProbePageDrawing = androidx.compose.runtime.staticCompositionLocalOf { false }

private val Background: Color
    @Composable get() = LocalWatchThemeColors.current.background
private val Surface: Color
    @Composable get() = LocalWatchThemeColors.current.surface
private val PrimaryText: Color
    @Composable get() = LocalWatchThemeColors.current.text
private val SecondaryText: Color
    @Composable get() = LocalWatchThemeColors.current.secondary
private val Accent: Color
    @Composable get() = LocalWatchThemeColors.current.accent
private val OnAccent: Color
    @Composable get() = LocalWatchThemeColors.current.background

@Composable
internal fun ProbeTheme(content: @Composable () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fontFamily = LocalWatchThemeFonts.current.originalFamily
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = OnAccent,
            background = Background,
            onBackground = PrimaryText,
            surface = Surface,
            surfaceVariant = colors.raised,
            onSurface = PrimaryText,
            onSurfaceVariant = SecondaryText,
            error = colors.error,
        ),
        typography = Typography(
            titleLarge = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
                fontFamily = fontFamily, fontSynthesis = FontSynthesis.None),
            bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontFamily = fontFamily, fontSynthesis = FontSynthesis.None),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFamily = fontFamily, fontSynthesis = FontSynthesis.None),
            labelLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium,
                fontFamily = fontFamily, fontSynthesis = FontSynthesis.None),
        ),
        shapes = Shapes(medium = RoundedCornerShape(12.dp)),
        content = {
            // Foundation watch surfaces do not inherit Material button/Surface content colors.
            CompositionLocalProvider(LocalContentColor provides PrimaryText, content = content)
        },
    )
}

/** Keep launch geometry independent of temporary AUTO values while storage is unconfirmed. */
@Composable
private fun ProbeStartupReadRecovery(
    preferences: PreferencesEditorState,
    preferencesModel: PreferencesViewModel,
    appearance: AppearanceEditorState,
    appearanceModel: AppearanceViewModel,
    deadlineReached: Boolean,
) {
    val hasReadFailure = preferences.storage is PreferencesState.Unavailable ||
        appearance.appearanceIssue != null || appearance.themeIssue != null || appearance.backgroundIssue != null
    BoxWithConstraints(Modifier.fillMaxSize().background(Background).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        if (!deadlineReached && !hasReadFailure) {
            Image(painterResource(R.drawable.ic_launcher), contentDescription = null,
                modifier = Modifier.size(minOf(108.dp, maxWidth, maxHeight)))
        } else {
            // A central scrolling column keeps retry reachable on round and small windows.
            LazyColumn(Modifier.width(maxWidth * 0.72f).fillMaxSize(),
                contentPadding = PaddingValues(vertical = maxHeight * 0.2f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                item(key = "startup:icon") {
                    Image(painterResource(R.drawable.ic_launcher), contentDescription = null,
                        modifier = Modifier.size(minOf(72.dp, maxWidth)))
                }
                item(key = "startup:read-required") { WatchText(stringResource(R.string.appearance_read_required)) }
                if (preferences.storage !is PreferencesState.Ready) {
                    item(key = "startup:preferences-status") {
                        WatchText(stringResource(if (preferences.storage is PreferencesState.Loading) R.string.prefs_loading
                            else R.string.prefs_read_failure), error = preferences.storage is PreferencesState.Unavailable)
                    }
                    item(key = "startup:preferences-retry") {
                        WatchActionRow(stringResource(R.string.prefs_retry_read), !preferences.isSaving,
                            onClick = preferencesModel::retryRead)
                    }
                }
                appearance.appearanceIssue?.let { issue ->
                    item(key = "startup:appearance-issue") { WatchText(stringResource(appearanceIssueMessage(issue)), error = true) }
                }
                appearance.themeIssue?.let { issue ->
                    item(key = "startup:theme-issue") { WatchText(stringResource(themeIssueMessage(issue)), error = true) }
                }
                if (appearance.requiresRead || appearance.appearanceIssue != null || appearance.themeIssue != null ||
                    appearance.backgroundIssue != null) {
                    item(key = "startup:appearance-retry") {
                        WatchActionRow(stringResource(R.string.appearance_retry_read), !appearance.busy && appearance.foreground,
                            onClick = appearanceModel::retryRead)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProbeApp(
    viewModel: ProbeViewModel,
    preferencesViewModel: PreferencesViewModel,
    queueViewModel: QueueViewModel,
    libraryViewModel: LibraryViewModel,
    sourcesViewModel: SourcesViewModel,
    fileOperationsViewModel: FileOperationsViewModel,
    libraryTrackLyricsViewModel: LibraryTrackLyricsViewModel,
    libraryTrackPlaylistsViewModel: LibraryTrackPlaylistsViewModel,
    listeningViewModel: ListeningViewModel,
    playlistsViewModel: PlaylistsViewModel,
    playlistEntryViewModel: PlaylistEntryViewModel,
    appearanceViewModel: AppearanceViewModel,
    transferViewModel: WatchTransferViewModel,
    onlineViewModel: OnlineViewModel,
    radioViewModel: io.github.onlinemo.meloxwatch.ui.radio.LocalRadioViewModel,
    metingSettingsViewModel: MetingSettingsViewModel,
    metadataLookupViewModel: LocalMetadataLookupViewModel,
    dspViewModel: DspViewModel,
    aboutViewModel: AboutViewModel,
    backupViewModel: BackupViewModel,
    playbackBackgroundViewModel: PlaybackBackgroundViewModel,
    lyricsEntryViewModel: LyricsEntryViewModel,
    lyricsDisplayEditor: LyricsDisplayEditor,
    lyricsDisplayViewModel: ProbeLyricsDisplayViewModel,
    fontPickerViewModel: ProbeFontPickerViewModel,
    lyricsPickerViewModel: ProbeLyricsPickerViewModel,
    appearancePickerViewModel: ProbeAppearancePickerViewModel,
    pageRuntime: ProbePageRuntime,
    watchWindowRuntime: WatchWindowRuntime,
    activityBinding: ProbeUiPresentation.Binding,
    activity: MainActivity,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val outputs by viewModel.mediaOutput.state.collectAsStateWithLifecycle()
    val libraryNavigation by libraryViewModel.navigation.collectAsStateWithLifecycle()
    val app = activity.application as MeloXApplication
    val hardwareWindowVisibility by watchWindowRuntime.visibility.collectAsStateWithLifecycle()
    val idleDisplayState by watchWindowRuntime.displayState.collectAsStateWithLifecycle()
    val windowVisibility = if (idleDisplayState == WatchDisplayState.ACTIVE) hardwareWindowVisibility
        else hardwareWindowVisibility.copy(focused = false)
    val edgeWindow by pageRuntime.windowEpoch.collectAsStateWithLifecycle()
    val appearance by appearanceViewModel.state.collectAsStateWithLifecycle()
    var appearanceSectionName by rememberSaveable { mutableStateOf(AppearanceSection.OVERVIEW.name) }
    var appearanceLanguagePickerToken by remember { mutableStateOf<Any?>(null) }
    var shapePickerFromAppearance by rememberSaveable { mutableStateOf(false) }
    var shapePickerPending by rememberSaveable { mutableStateOf(false) }
    val appearanceSection = AppearanceSection.entries.firstOrNull { it.name == appearanceSectionName } ?: AppearanceSection.OVERVIEW
    val appearanceBackPane = remember(activityBinding) { ProbeAppearancePaneVisits() }
    val appearanceBackNavigation = remember(activity, activityBinding) { activity.localPaneNavigation(ProbePage.APPEARANCE) }
    DisposableEffect(activity, activityBinding, appearanceBackPane) {
        val exact = activity.bindBackPaneReader(ProbePage.APPEARANCE) {
            appearanceBackPane.read(appearanceSectionName, appearanceLanguagePickerToken)
        }
        onDispose { exact.close() }
    }
    val closeAppearanceLanguage: (Any?) -> Unit = { token ->
        if (token != null && appearanceLanguagePickerToken === token) {
            val from = appearanceBackPane.read(appearanceSectionName, token)
            appearanceLanguagePickerToken = null
            appearanceBackNavigation.returned(from, appearanceBackPane.read(appearanceSectionName, null))
        }
    }
    val openAppearanceLanguage: () -> Unit = {
        val from = appearanceBackPane.read(appearanceSectionName, appearanceLanguagePickerToken)
        val token = Any()
        val target = appearanceBackPane.language(appearanceSectionName, token)
        val resume = {
            if (appearanceBackPane.read(appearanceSectionName, appearanceLanguagePickerToken) == from) {
                appearanceLanguagePickerToken = token
                appearanceBackPane.select(target)
            }
        }
        if (!appearanceBackNavigation.beforeEnter(from, target, from.key, resume = resume)) resume()
    }
    val openAppearance: (AppearanceSection) -> Unit = { section ->
        if (section == AppearanceSection.BACKGROUND) preferencesViewModel.enterEditor()
        appearanceSectionName = section.name
        viewModel.showPage(ProbePage.APPEARANCE)
    }
    val transfer by transferViewModel.state.collectAsStateWithLifecycle()
    val online by onlineViewModel.state.collectAsStateWithLifecycle()
    val radio by radioViewModel.state.collectAsStateWithLifecycle()
    val meting by metingSettingsViewModel.state.collectAsStateWithLifecycle()
    val metadataLookup by metadataLookupViewModel.state.collectAsStateWithLifecycle()
    val dsp by dspViewModel.state.collectAsStateWithLifecycle()
    val dspActual by app.dspRuntime.state.collectAsStateWithLifecycle()
    val about by aboutViewModel.state.collectAsStateWithLifecycle()
    val backup by backupViewModel.state.collectAsStateWithLifecycle()
    val displayState by lyricsDisplayEditor.state.collectAsStateWithLifecycle()
    val displaySettings by lyricsDisplayEditor.settings.collectAsStateWithLifecycle()
    val entryState by lyricsEntryViewModel.uiState.collectAsStateWithLifecycle()
    val libraryLyrics by libraryTrackLyricsViewModel.state.collectAsStateWithLifecycle()
    val trackPlaylists by libraryTrackPlaylistsViewModel.state.collectAsStateWithLifecycle()
    // System result registrations remain mounted while the Window/page resource owners retire.
    val launchFontPicker = rememberProbeFontPickerLauncher(fontPickerViewModel)
    val launchLyricsPicker = rememberProbeLyricsPickerLauncher(lyricsPickerViewModel, lyricsEntryViewModel)
    val launchAppearancePicker = rememberProbeAppearancePickerLauncher(appearancePickerViewModel, appearanceViewModel)
    val launchHelpExportPicker = rememberHelpExportPickerLauncher(aboutViewModel)
    val launchBrowserCertificatePicker = rememberBrowserCertificatePicker(transferViewModel)
    LaunchedEffect(transfer.certificateExport.pickerToken, transfer.visible) {
        if (transfer.visible) transfer.certificateExport.pickerToken?.let(launchBrowserCertificatePicker)
    }
    val backupInputPicker = rememberLauncherForActivityResult(BackupInputContract(), backupViewModel::inputPicked)
    val backupDestinationPicker = rememberLauncherForActivityResult(BackupDestinationContract(), backupViewModel::destinationPicked)
    val fullWindowCircle = completeRoundClipInWindow(activity)
    val physicalCircle = fullWindowCircle.takeIf { LocalConfiguration.current.isScreenRound }
    val hardwarePresented = activityBinding.isCurrent && hardwareWindowVisibility.visible
    val presented = hardwarePresented && idleDisplayState == WatchDisplayState.ACTIVE
    val edgeUiEpoch = activity.edgeBackUiEpoch
    val edgeUiVisible = !activity.edgeBackInProgress
    DisposableEffect(watchWindowRuntime, hardwarePresented) {
        val lease = if (hardwarePresented) watchWindowRuntime.acquirePowerLease() else null
        onDispose { lease?.close() }
    }
    val systemPower = if (hardwarePresented) {
        val actual by watchWindowRuntime.powerState.collectAsStateWithLifecycle()
        actual
    } else WatchPowerSnapshot()
    val manualPowerMode = remember(activity) {
        androidx.lifecycle.ViewModelProvider(activity)[WatchManualPowerMode::class.java]
    }
    val manualPower by manualPowerMode.state.collectAsStateWithLifecycle()
    SideEffect {
        val actual = appearanceViewModel.state.value
        manualPowerMode.reconcile(actual.appearance.effective, watchWindowRuntime.powerState.value.batteryPercent,
            savedRevision = actual.appearance.settings?.revision, editorVisible = actual.editorVisible,
            working = actual.operation == io.github.onlinemo.meloxwatch.ui.themes.AppearanceOperation.SAVE_APPEARANCE,
            failed = actual.appearanceIssue != null || actual.appearance.issue != null,
            requiresRead = actual.requiresRead,
            saveSucceeded = actual.savedFeedback == io.github.onlinemo.meloxwatch.ui.themes.AppearanceOperation.SAVE_APPEARANCE)
        watchWindowRuntime.setApplicationPowerSaving(manualPowerMode.state.value.enabled)
        watchWindowRuntime.setDisplayPolicy(actual.appearance.settings?.takeIf { actual.appearance.issue == null }?.let {
            actual.appearance.effective.copy(lowPowerMode = manualPowerMode.state.value.enabled)
        })
    }
    val powerSnapshot = systemPower.copy(powerSaveMode = manualPower.enabled)
    val toast = remember(watchWindowRuntime, activityBinding) {
        WatchToastPresentation(
            canPresent = { activityBinding.isCurrent && watchWindowRuntime.visibility.value.visible &&
                watchWindowRuntime.displayState.value == WatchDisplayState.ACTIVE },
            canBlur = { appearanceViewModel.state.value.appearance.effective.dynamicBlurEnabled &&
                !manualPowerMode.state.value.enabled },
        )
    }
    DisposableEffect(toast) {
        val binding = activity.bindToastPresentation(toast)
        onDispose { binding.close() }
    }
    SideEffect { toast.policyChanged() }
    val toastVisual = rememberWatchToastVisual(toast, presented && edgeUiVisible && powerSnapshot.powerSaveMode != true)
    val actionFeedback = remember(activity, activityBinding, watchWindowRuntime) {
        WatchActionFeedbackOwner(activity.window.decorView,
            canPresent = { activityBinding.isCurrent && watchWindowRuntime.visibility.value.visible &&
                watchWindowRuntime.displayState.value == WatchDisplayState.ACTIVE },
            readSavedOptions = {
                appearanceViewModel.state.value.appearance.let { snapshot -> snapshot.settings?.options.takeIf { snapshot.issue == null } }
            })
    }
    DisposableEffect(actionFeedback) { onDispose { actionFeedback.close() } }
    val frameworkHapticFeedback = LocalHapticFeedback.current
    val guardedHapticFeedback = remember(actionFeedback, frameworkHapticFeedback) {
        object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                if (actionFeedback.permitsHaptics()) frameworkHapticFeedback.performHapticFeedback(hapticFeedbackType)
            }
        }
    }
    LaunchedEffect(about.pickerRequest, state.page, presented) {
        if (presented && state.page == ProbePage.HELP) about.pickerRequest?.let(launchHelpExportPicker)
    }
    val mainProgress by viewModel.playbackInput.mainState.collectAsStateWithLifecycle()
    val independentProgress by viewModel.playbackInput.independentState.collectAsStateWithLifecycle()
    val rotaryPending by viewModel.playbackInput.rotaryPending.collectAsStateWithLifecycle()
    val inputBusy = rotaryPending || mainProgress.phase != PlaybackProgressInputPhase.IDLE ||
        independentProgress.phase != PlaybackProgressInputPhase.IDLE
    val preferences by preferencesViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.page, preferences.canEdit, preferences.picker, preferences.isSaving,
        shapePickerFromAppearance, shapePickerPending) {
        if (!activityBinding.isCurrent) return@LaunchedEffect
        if (state.page != ProbePage.APPEARANCE) appearanceLanguagePickerToken = null
        if (state.page == ProbePage.SETTINGS_WATCH && shapePickerFromAppearance) {
            if (shapePickerPending && preferencesViewModel.uiState.value.canEdit) {
                preferencesViewModel.openPicker(PreferencesPicker.SCREEN_SHAPE)
                shapePickerPending = preferencesViewModel.uiState.value.picker == null
            } else if (!shapePickerPending && preferences.picker == null && !preferences.isSaving) {
                shapePickerFromAppearance = false
                preferencesViewModel.clearDraft()
                appearanceSectionName = AppearanceSection.LAYOUT.name
                viewModel.showPage(ProbePage.APPEARANCE)
            }
        } else if (state.page !in setOf(ProbePage.APPEARANCE, ProbePage.SETTINGS_WATCH)) {
            shapePickerFromAppearance = false
            shapePickerPending = false
        }
    }
    val queue by queueViewModel.uiState.collectAsStateWithLifecycle()
    val library by libraryViewModel.uiState.collectAsStateWithLifecycle()
    val fileVisibleKeys = if (library.screen == LibraryScreen.DETAIL) listOfNotNull(library.detail?.trackKey)
        else library.page?.tracks.orEmpty().map { it.trackKey }
    LaunchedEffect(fileOperationsViewModel, presented, state.page, fileVisibleKeys) {
        if (presented && state.page == ProbePage.LIBRARY) fileOperationsViewModel.visibleTracks(fileVisibleKeys)
    }
    val sources by sourcesViewModel.uiState.collectAsStateWithLifecycle()
    val listening by listeningViewModel.uiState.collectAsStateWithLifecycle()
    val playlists by playlistsViewModel.uiState.collectAsStateWithLifecycle()
    val playlistEntry by playlistEntryViewModel.uiState.collectAsStateWithLifecycle()
    val folderMaintenanceIssue by (activity.application as MeloXApplication)
        .folderPlaylistMaintenanceIssue.collectAsStateWithLifecycle()
    val screenShape = if (state.page == ProbePage.SETTINGS_WATCH) {
        preferences.previewScreenShape ?: preferences.effective.screenShape
    } else {
        preferences.effective.screenShape
    }
    val appearancePreferencesEditing = state.page == ProbePage.APPEARANCE &&
        appearanceSection == AppearanceSection.BACKGROUND && appearanceLanguagePickerToken == null
    LaunchedEffect(state.page, appearancePreferencesEditing) {
        if (!activityBinding.isCurrent) return@LaunchedEffect
        if (state.page.isPreferencesEditorPage() || state.page == ProbePage.SLEEP_TIMER_NOTIFICATIONS || appearancePreferencesEditing) {
            preferencesViewModel.enterEditor()
        } else if (preferences.isEditing && !viewModel.keepsPreferencesDraftForAppearance()) preferencesViewModel.clearDraft()
    }
    LaunchedEffect(state.page) {
        if (activityBinding.isCurrent && state.page == ProbePage.SEARCH && library.screen != LibraryScreen.SEARCH) {
            libraryViewModel.clearSearch()
        }
    }
    val searchResultsVisible = state.page == ProbePage.SEARCH &&
        online.screen in setOf(OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG)
    // Capture the visit rather than rereading a delegated State from a retired lifecycle callback.
    val sharedReadWindow = edgeWindow
    val sharedReadPage = state.page
    val sharedReadNavigation = libraryNavigation
    val sharedReadSourcesHost = sourcesHostPage(sharedReadPage)
    fun sharedReadWindowCurrent(): Boolean = activityBinding.isCurrent &&
        pageRuntime.windowEpoch.value === sharedReadWindow && activity.isEdgeBackUiEpochCurrent(edgeUiEpoch)
    fun sharedReadPageCurrent(): Boolean = sharedReadWindowCurrent() &&
        viewModel.uiState.value.page == sharedReadPage && !activity.edgeBackInProgress &&
        watchWindowRuntime.visibility.value.visible && watchWindowRuntime.displayState.value == WatchDisplayState.ACTIVE
    fun sharedReadLibraryPageCurrent(): Boolean = sharedReadPageCurrent() && sharedReadNavigation.isCurrent &&
        libraryViewModel.navigation.value === sharedReadNavigation
    LifecycleStartEffect(state.page, searchResultsVisible, backup.targetPickerPending, windowVisibility.visible, edgeUiEpoch, sharedReadWindow) {
        val libraryVisible = edgeUiVisible && (state.page == ProbePage.LIBRARY || searchResultsVisible || state.page == ProbePage.BACKUP && backup.targetPickerPending) &&
            windowVisibility.visible
        if (sharedReadPageCurrent() && libraryVisible) libraryViewModel.onVisible()
        onStopOrDispose {
            if (sharedReadWindowCurrent() && libraryVisible) libraryViewModel.onHidden()
        }
    }
    LifecycleStartEffect(playlistsViewModel, state.page, windowVisibility.visible, edgeUiEpoch, sharedReadWindow) {
        val visible = edgeUiVisible && state.page == ProbePage.PLAYLISTS && windowVisibility.visible
        if (sharedReadPageCurrent() && visible) playlistsViewModel.onVisible()
        onStopOrDispose {
            if (sharedReadWindowCurrent() && visible) playlistsViewModel.onHidden(retainEdgeBack = activity.retainsPlaylistBack())
        }
    }
    LaunchedEffect(state.page, library.screen, library.detail) {
        if (!activityBinding.isCurrent) return@LaunchedEffect
        playlistEntryViewModel.setLibraryFavorite(library.detail?.takeIf {
            state.page == ProbePage.LIBRARY && library.screen == LibraryScreen.DETAIL
        }?.playlistReference())
    }
    LaunchedEffect(state.playback.mediaId) {
        if (activityBinding.isCurrent) playlistEntryViewModel.setPlayingEntry(state.playback.mediaId)
    }
    val synchronizeSourcesRoute = {
        val page = viewModel.uiState.value.page
        sourcesViewModel.notePageSelected(page == ProbePage.LIBRARY &&
            libraryViewModel.uiState.value.screen == LibraryScreen.SOURCES || page == ProbePage.SETTINGS_LIBRARY,
            libraryViewModel.navigation.value, sourcesHostPage(page))
    }
    SideEffect { synchronizeSourcesRoute() }
    val listenNowVisible = state.page == ProbePage.LISTEN_NOW && online.screen == OnlineScreen.HOME
    LifecycleStartEffect(state.page, library.screen, library.level, listenNowVisible, libraryNavigation, windowVisibility.visible, edgeUiEpoch, sharedReadWindow) {
        val sourcesVisible = edgeUiVisible && windowVisibility.visible && (state.page == ProbePage.LIBRARY && library.screen == LibraryScreen.SOURCES ||
            state.page == ProbePage.SETTINGS_LIBRARY)
        val localSummaryVisible = state.page == ProbePage.LIBRARY && library.level == LibraryLevel.LOCAL_HOME
        val listeningVisible = edgeUiVisible && windowVisibility.visible && (localSummaryVisible || state.page == ProbePage.LIBRARY &&
            library.screen in setOf(LibraryScreen.HISTORY, LibraryScreen.STATISTICS) ||
            state.page == ProbePage.LISTEN_NOW && online.screen == OnlineScreen.HOME)
        if (sharedReadLibraryPageCurrent() && sourcesVisible) {
            synchronizeSourcesRoute()
            if (sharedReadLibraryPageCurrent())
                sourcesViewModel.onVisible(sharedReadNavigation, sharedReadSourcesHost)
        }
        if (sharedReadLibraryPageCurrent() && listeningVisible) {
            if (localSummaryVisible) listeningViewModel.onSummaryVisible()
            else listeningViewModel.onVisible(if (state.page == ProbePage.LISTEN_NOW) LibraryScreen.HISTORY else library.screen)
        }
        onStopOrDispose {
            if (sharedReadWindowCurrent() && sourcesVisible)
                sourcesViewModel.onHidden(sharedReadNavigation, sharedReadSourcesHost)
            if (sharedReadWindowCurrent() && listeningVisible) listeningViewModel.onHidden()
        }
    }
    val savedPages = rememberSaveableStateHolder()
    val playlistImportPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        playlistEntryViewModel.documentResult(PlaylistDocumentPurpose.IMPORT,
            data?.data.takeIf { result.resultCode == Activity.RESULT_OK }, data?.flags ?: 0)
    }
    val playlistExportPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        playlistEntryViewModel.documentResult(PlaylistDocumentPurpose.EXPORT,
            data?.data.takeIf { result.resultCode == Activity.RESULT_OK }, data?.flags ?: 0)
    }
    LifecycleStartEffect(playlistEntry.documentRequest?.requestId) {
        playlistEntry.documentRequest?.let { ready ->
            playlistEntryViewModel.takeDocumentRequest(ready.requestId)?.let { request ->
                val mime = if (request.format == PlaylistTransferFormat.JSON) "application/json" else "audio/x-mpegurl"
                val intent = if (request.purpose == PlaylistDocumentPurpose.IMPORT) {
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                } else {
                    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
                        .putExtra(Intent.EXTRA_TITLE, request.suggestedName)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                try {
                    if (request.purpose == PlaylistDocumentPurpose.IMPORT) playlistImportPicker.launch(intent)
                    else playlistExportPicker.launch(intent)
                } catch (_: ActivityNotFoundException) { playlistEntryViewModel.pickerUnavailable(request.requestId) }
            }
        }
        onStopOrDispose { }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && data != null && uri != null) {
            viewModel.selectDocument(uri, data.flags)
        } else {
            viewModel.pickerCancelled()
        }
    }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && data != null && uri != null) {
            viewModel.readTreeSample(uri, data.flags)
        } else {
            viewModel.pickerCancelled()
        }
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            viewModel.readMediaSample()
        } else {
            viewModel.permissionDenied(
                permanently = !activity.shouldShowRequestPermissionRationale(viewModel.audioPermission),
            )
        }
    }
    val sourceLaunchers = rememberSourcesEntryLaunchers(sourcesViewModel, activity, synchronizeSourcesRoute) {
        activityBinding.isCurrent
    }
    val dispatchLibraryPlay: (LibraryQueueCommand) -> Unit = { command ->
        if (activityBinding.isCurrent) {
            val navigationCurrent = libraryViewModel.capturePlayNavigation(command)
            viewModel.playLibraryView(command) { activityBinding.isCurrent && navigationCurrent() }
        }
    }
    val openDocument = {
        if (state.hasDocumentPicker) {
            val request = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("audio/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            try {
                documentPicker.launch(request)
            } catch (_: ActivityNotFoundException) {
                viewModel.noPicker(isTree = false)
            }
        } else {
            viewModel.noPicker(isTree = false)
        }
    }
    val openTree = {
        if (state.hasTreePicker) {
            val request = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            try {
                treePicker.launch(request)
            } catch (_: ActivityNotFoundException) {
                viewModel.noPicker(isTree = true)
            }
        } else {
            viewModel.noPicker(isTree = true)
        }
    }
    val openMedia = {
        if (viewModel.hasAudioPermission()) viewModel.readMediaSample()
        else audioPermission.launch(viewModel.audioPermission)
    }
    val openSettings = {
        val request = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri())
        try {
            activity.startActivity(request)
        } catch (_: ActivityNotFoundException) {
            viewModel.permissionDenied(permanently = true)
        }
    }
    val returnHome = {
        if (state.page != ProbePage.APPEARANCE || !preferencesViewModel.uiState.value.isSaving) {
            if (state.page.isPreferencesEditorPage() || state.page == ProbePage.SLEEP_TIMER_NOTIFICATIONS || state.page == ProbePage.APPEARANCE) {
                preferencesViewModel.clearDraft()
            }
            viewModel.showPage(ProbePage.HOME)
        }
    }
    var returningNavigation by remember { mutableStateOf<Pair<ProbePage, ProbePage>?>(null) }
    // 只保存入口类型；实际调用页沿既有父页关系，重建后不增加帮助总览层。
    var directHelpEntry by rememberSaveable { mutableStateOf(false) }
    val openMenu = { returningNavigation = null; viewModel.openMenu() }
    val openPlaylists = {
        playlistsViewModel.showCatalog()
        viewModel.showPage(ProbePage.PLAYLISTS)
    }
    val showAddTargets = { viewModel.showPage(ProbePage.PLAYLISTS) }
    val openLibrarySources = {
        playlistEntryViewModel.closePicker()
        viewModel.showPage(ProbePage.LIBRARY)
        libraryViewModel.show(LibraryScreen.SOURCES)
    }
    val backupActions = BackupUiActions.bind(backupViewModel,
        chooseDestination = {
            try { backupDestinationPicker.launch(Unit) }
            catch (_: ActivityNotFoundException) { backupViewModel.pickerUnavailable() }
            catch (_: SecurityException) { backupViewModel.pickerUnavailable() }
        },
        chooseInput = {
            try { backupInputPicker.launch(Unit) }
            catch (_: ActivityNotFoundException) { backupViewModel.pickerUnavailable() }
            catch (_: SecurityException) { backupViewModel.pickerUnavailable() }
        },
        chooseExistingTarget = { libraryViewModel.show(LibraryScreen.ALL) },
        openSources = openLibrarySources,
        openAppearance = { openAppearance(AppearanceSection.OVERVIEW) },
        retryStorage = backupViewModel::retryStorage)
    val back: () -> Unit = {
        val previousRoute = viewModel.uiState.value.page
        val currentPreferencesPicker = preferencesViewModel.uiState.value.picker
        val currentHelpPage = aboutViewModel.state.value.page
        when {
            previousRoute.isPreferencesEditorPage() && currentPreferencesPicker != null ->
                preferencesViewModel.closePicker(currentPreferencesPicker)
            previousRoute == ProbePage.APPEARANCE && appearanceLanguagePickerToken != null -> closeAppearanceLanguage(appearanceLanguagePickerToken)
            state.page == ProbePage.LIBRARY && fileOperationsViewModel.state.value.single != null -> fileOperationsViewModel.closeTrackOperation()
            state.page == ProbePage.LIBRARY && fileOperationsViewModel.state.value.batch != null -> fileOperationsViewModel.closeBatchSelection()
            state.page == ProbePage.LIBRARY && library.screen == LibraryScreen.DETAIL && library.detailPanel == LibraryDetailPanel.TRACK &&
                library.detailSection == LibraryDetailSection.MORE && libraryTrackPlaylistsViewModel.ownsTrack(library.detail?.trackKey, libraryNavigation) &&
                libraryTrackPlaylistsViewModel.back { if (viewModel.uiState.value.page == ProbePage.LIBRARY) libraryViewModel.back() } -> Unit
            state.page == ProbePage.LIBRARY && libraryViewModel.uiState.value.screen == LibraryScreen.DETAIL &&
                libraryViewModel.uiState.value.detailPanel == LibraryDetailPanel.LYRICS -> {
                if (!libraryTrackLyricsViewModel.back()) libraryViewModel.closeDetailPanel()
            }
            state.page == ProbePage.LIBRARY && library.screen == LibraryScreen.DETAIL && library.detailPanel == LibraryDetailPanel.TRACK &&
                library.detailSection == LibraryDetailSection.LYRICS -> {
                if (!libraryTrackLyricsViewModel.back()) libraryViewModel.back()
            }
            state.page == ProbePage.RADIO && radioViewModel.back() -> Unit
            state.page == ProbePage.BACKUP && backup.targetPickerPending -> {
                backupViewModel.pendingRelinkTargetRequest?.let { backupViewModel.relinkTargetPicked(it, null) }
            }
            state.page == ProbePage.BACKUP && backup.working -> backupViewModel.cancel()
            state.page.isPreferencesEditorPage() && preferences.isSaving -> Unit
            state.page == ProbePage.BACKUP && backup.page != BackupUiPage.HOME -> backupViewModel.back()
            state.page in ProbeLyricsEntryRoutes && entryState.saving -> Unit
            state.page == ProbePage.LYRICS_OFFSET -> {
                lyricsEntryViewModel.cancelOffset()
                viewModel.showPage(ProbePage.LYRICS_OPTIONS)
            }
            state.page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW) && onlineViewModel.back() -> Unit
            state.page == ProbePage.SEARCH && online.screen in setOf(OnlineScreen.TRACK_ACTION, OnlineScreen.LOGIN,
                OnlineScreen.LOGOUT_CONFIRM) && onlineViewModel.back() -> Unit
            state.page == ProbePage.SEARCH && (library.playDraft != null || library.playPreparing) -> libraryViewModel.cancelPlay()
            state.page == ProbePage.SEARCH -> {
                libraryViewModel.cancelSearch()
                viewModel.returnFromPage()
            }
            previousRoute == ProbePage.HELP && currentHelpPage == HelpPage.CORE_HELP && directHelpEntry -> {
                directHelpEntry = false
                viewModel.returnFromPage()
            }
            previousRoute == ProbePage.HELP && currentHelpPage != HelpPage.OVERVIEW -> {
                aboutViewModel.show(if (currentHelpPage == HelpPage.LICENSE_TEXT) HelpPage.LICENSES else HelpPage.OVERVIEW)
            }
            state.page == ProbePage.LYRICS_ASSOCIATION -> {
                entryState.associationPreview?.let { lyricsEntryViewModel.cancelAssociation(it.previewId) }
                viewModel.showPage(ProbePage.LYRICS_OPTIONS)
            }
            state.page == ProbePage.LYRICS_OPTIONS -> viewModel.returnFromPage()
            state.page == ProbePage.LYRICS -> viewModel.showPage(ProbePage.PLAYBACK)
            state.page == ProbePage.LYRICS_SETTINGS && displayState.working -> Unit
            state.page == ProbePage.LYRICS_SETTINGS -> {
                lyricsDisplayEditor.cancel()
                viewModel.returnFromPage()
            }
            state.page == ProbePage.LYRICS_FONTS -> viewModel.returnFromPage()
            state.page == ProbePage.LOCAL_LYRICS_LOOKUP -> viewModel.returnFromPage()
            state.page == ProbePage.LOCAL_ARTWORK_LOOKUP -> viewModel.returnFromPage()
            state.page == ProbePage.APPEARANCE && (appearance.busy || preferencesViewModel.uiState.value.isSaving) -> Unit
            state.page == ProbePage.APPEARANCE -> {
                preferencesViewModel.clearDraft()
                viewModel.returnFromPage()
            }
            state.page in setOf(ProbePage.DSP, ProbePage.METING) -> viewModel.returnFromPage()
            state.page == ProbePage.PLAYLISTS && playlistEntryViewModel.back() -> Unit
            state.page == ProbePage.PLAYLISTS && playlists.playDraft != null -> {
                if (playlists.playPending) viewModel.pause() else playlistsViewModel.cancelPlay()
            }
            state.page == ProbePage.PLAYLISTS && playlists.saving -> Unit
            state.page == ProbePage.PLAYLISTS && playlists.screen != PlaylistScreen.CATALOG -> when (playlists.screen) {
                PlaylistScreen.DETAILS, PlaylistScreen.ADD_TARGETS -> playlistsViewModel.showCatalog()
                PlaylistScreen.ADD_CONFIRM -> playlistsViewModel.returnToAddTargets()
                else -> if (playlists.playlistId == null) playlistsViewModel.showCatalog() else playlistsViewModel.returnToDetails()
            }
            state.page == ProbePage.QUEUE && queue.editor != null -> queueViewModel.cancelEdit()
            state.page == ProbePage.SLEEP_TIMER_NOTIFICATIONS -> {
                preferencesViewModel.clearDraft()
                viewModel.showPage(ProbePage.SLEEP_TIMER)
            }
            state.page in setOf(ProbePage.SEEK, ProbePage.VOLUME, ProbePage.OUTPUT, ProbePage.SLEEP_TIMER,
                ProbePage.PLAYBACK_ACTIONS, ProbePage.PLAYBACK_DETAILS, ProbePage.QUEUE, ProbePage.HOME) -> viewModel.returnFromPage()
            state.page == ProbePage.LIBRARY && libraryViewModel.back() -> {
                if (libraryViewModel.uiState.value.screen == LibraryScreen.SEARCH && viewModel.libraryReturnsToSearch()) {
                    viewModel.returnFromPage()
                }
            }
            state.page == ProbePage.LIBRARY || state.page == ProbePage.PLAYLISTS || state.page.isSettingsRoute() -> viewModel.returnFromPage()
            state.page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.RADIO, ProbePage.TRANSFER, ProbePage.BACKUP, ProbePage.HELP, ProbePage.DEVICE,
                ProbePage.INPUT, ProbePage.MEDIA, ProbePage.TREE) -> viewModel.returnFromPage()
            else -> returnHome()
        }
        val nextRoute = viewModel.uiState.value.page
        if (nextRoute != previousRoute) returningNavigation = previousRoute to nextRoute
    }
    // 聆听主页交还系统返回；菜单消费返回恢复来源页，避免主页与菜单循环。
    BackHandler(enabled = state.page != ProbePage.PLAYBACK, onBack = back)
    var exactSelection by remember(pageRuntime) { mutableStateOf<ProbePageRuntime.SelectionBinding?>(null) }
    var playbackBackgroundPage by remember(pageRuntime) { mutableStateOf<ProbePageRuntime.PageBinding?>(null) }
    val edgeDensity = LocalDensity.current
    val edgeIme = WindowInsets.ime
    val edgeRound = screenShape == ScreenShape.ROUND || LocalConfiguration.current.isScreenRound
    var edgeGeometry by remember(activityBinding) { mutableStateOf<WatchEdgeBackGeometry?>(null) }
    val edgeSource by pageRuntime.sourceEpoch.collectAsStateWithLifecycle()
    val visualSource = ProbePageRuntime.SourceStamp.of(state).copy(route = ProbePage.PLAYBACK)
    val visualConnectionGeneration = viewModel.playbackConnectionGeneration
    val visualBackendGeneration = state.backend?.generation
    val visualBackend = state.backend?.actualBackend
    val visualAccountRevision by app.onlineAccountChanges.revision.collectAsStateWithLifecycle()
    val visualWindow = edgeWindow
    val visualTheme = appearance.theme
    val visualBackground = if (manualPower.enabled) appearance.background.effective.copy(
        mode = io.github.onlinemo.meloxwatch.data.themes.ThemeBackgroundMode.BLACK, blurLevel = 0)
    else appearance.background.effective
    val visualArtworkPath = preferences.effective.artworkReadPath
    val visualArtworkRevision = library.artworkRevision
    val playbackVisualMemory = remember(activityBinding, visualSource, visualConnectionGeneration, visualBackendGeneration, visualBackend,
        visualWindow, visualAccountRevision,
        visualTheme, visualBackground, physicalCircle, fullWindowCircle,
        visualArtworkPath, visualArtworkRevision) {
        WatchPlaybackVisualMemory {
            val currentState = viewModel.uiState.value
            activityBinding.isCurrent && watchWindowRuntime.visibility.value.visible && !activity.edgeBackInProgress &&
                ProbePageRuntime.SourceStamp.of(currentState).copy(route = ProbePage.PLAYBACK) == visualSource &&
                viewModel.playbackConnectionGeneration == visualConnectionGeneration &&
                currentState.backend?.generation == visualBackendGeneration && currentState.backend?.switching != true &&
                visualBackend != null && currentState.backend?.actualBackend == visualBackend &&
                app.onlineAccountChanges.revision.value == visualAccountRevision &&
                pageRuntime.windowEpoch.value === visualWindow &&
                preferencesViewModel.uiState.value.effective.artworkReadPath == visualArtworkPath &&
                libraryViewModel.uiState.value.artworkRevision == visualArtworkRevision &&
                appearanceViewModel.state.value.theme == visualTheme &&
                appearanceViewModel.state.value.background.effective.let {
                    if (manualPowerMode.state.value.enabled) it.copy(
                        mode = io.github.onlinemo.meloxwatch.data.themes.ThemeBackgroundMode.BLACK, blurLevel = 0) else it
                } == visualBackground
        }
    }
    DisposableEffect(playbackVisualMemory) { onDispose { playbackVisualMemory.close() } }
    DisposableEffect(playbackVisualMemory, presented) {
        if (!presented) playbackVisualMemory.hide()
        onDispose { if (!presented) playbackVisualMemory.hide() }
    }
    LifecycleStartEffect(playbackVisualMemory) {
        onStopOrDispose { playbackVisualMemory.hide() }
    }
    val lyricsMotionLayer = rememberGraphicsLayer()
    val playbackDrawingValues = remember(visualConnectionGeneration, visualBackendGeneration, visualBackend,
        visualTheme) { NowPlayingDrawingValues(playlistEntry) }
    DisposableEffect(playbackDrawingValues, presented) {
        if (!presented) playbackDrawingValues.clearVolumeDrawing()
        onDispose { if (!presented) playbackDrawingValues.clearVolumeDrawing() }
    }
    LifecycleStartEffect(playbackDrawingValues) {
        onStopOrDispose { playbackDrawingValues.clearVolumeDrawing() }
    }
    val lyricsMotionDrawing = remember(lyricsMotionLayer, playbackVisualMemory) {
        WatchLyricsMotionDrawing(lyricsMotionLayer, playbackVisualMemory::canDraw) {
            val epoch = app.backupMutationBarrier.captureReadyEpoch()
            val source = lyricsEntryViewModel.drawingSource()
            if (epoch == null || source == null) null else WatchLyricsMotionScope(source,
                app.lyricsDisplay.state.value, appearanceViewModel.state.value.appearance.effective,
                app.lyricsFontEditor.state.value.saved, viewModel.uiState.value.backend?.generation, epoch,
                lyricsEntryViewModel.uiState.value.takeIf { it.identity != null }?.mapping,
                manualPowerMode.state.value.enabled)
        }
    }
    SideEffect { playbackVisualMemory.attachLyrics(lyricsMotionDrawing) }
    DisposableEffect(lyricsMotionDrawing, playbackVisualMemory) {
        onDispose { playbackVisualMemory.detachLyrics(lyricsMotionDrawing); lyricsMotionDrawing.close() }
    }
    val edgeEpoch = remember(state.page, activityBinding, exactSelection, edgeSource, edgeWindow) { Any() }
    val edgeGraphics = androidx.compose.ui.platform.LocalGraphicsContext.current
    val edgeDrawing = remember(edgeEpoch, edgeGeometry, edgeGraphics) {
        ProbeEdgeBackDrawing(edgeGraphics.createGraphicsLayer(), activity::currentEdgeBackDrawingScope) { activity.edgeBackInProgress }
            .ownsLayer(edgeGraphics::releaseGraphicsLayer)
    }
    DisposableEffect(edgeDrawing) { onDispose { activity.releaseBackPreviewSource(edgeDrawing); edgeDrawing.close() } }
    var navigationSettled by remember(activityBinding) { mutableStateOf(false) }
    val backingGraphics = androidx.compose.ui.platform.LocalGraphicsContext.current
    val backingConfiguration = LocalConfiguration.current
    val backingDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val backingContext = remember(activityBinding, edgeWindow, edgeGeometry, edgeDensity,
        backingDirection, backingConfiguration.locales.toLanguageTags(), backingConfiguration.isScreenRound,
        screenShape, physicalCircle, fullWindowCircle, appearance.theme, appearance.appearance.effective, powerSnapshot,
        visualSource.mediaId, visualConnectionGeneration, visualBackendGeneration, visualAccountRevision) { Any() }
    val currentBackingContext by rememberUpdatedState(backingContext)
    val currentNavigationSettled by rememberUpdatedState(navigationSettled)
    // Immutable pixels may survive this app's dim/wake cycle; real Window hiding still clears them.
    val previewContext = remember(activityBinding, edgeGeometry, edgeDensity.density, backingDirection,
        backingConfiguration.isScreenRound, physicalCircle, fullWindowCircle, visualAccountRevision) { Any() }
    val currentPreviewContext by rememberUpdatedState(previewContext)
    SideEffect { if (presented && navigationSettled && !activity.edgeBackInProgress)
        activity.noteBackPreviewSource(edgeDrawing, previewContext) }
    val backAnchors = remember(backingContext) { ProbeStaticBackAnchors() }
    var backFactory by remember(activityBinding) {
        mutableStateOf<((WatchEdgeBackGeometry) -> ProbeStaticBackScene?)?>(null)
    }
    val queueDrawingValues = remember(queueViewModel) { QueueDrawingValues(queue) }
    SideEffect { if (presented && state.page == ProbePage.QUEUE) queueDrawingValues.state = queue }
    val renderPage: @Composable (ProbePage, Boolean, ProbePageRuntime.SelectionBinding?) -> Unit = { page, active, selection ->
        val latestPreferences = preferences
        var retainedPreferences by remember(page) { mutableStateOf(latestPreferences) }
        SideEffect { if (active && presented) retainedPreferences = latestPreferences }
        val preferences = if (active) latestPreferences else retainedPreferences
        val queueStateForDrawing = if (page == ProbePage.QUEUE && !state.page.isPlaybackPager()) queueDrawingValues.state else queue
        val queue = queueStateForDrawing
        val exactPage = rememberProbePresentedPage(pageRuntime, page.presentationKind(), selection, active && presented)
        var backingPaneSettled by remember(page, selection) { mutableStateOf(!page.isPreferencesEditorPage()) }
        val currentBackingPaneSettled by rememberUpdatedState(backingPaneSettled)
        val parentAnchor: ((io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor?) -> Unit)? =
                remember(page, exactPage, backAnchors, backingContext) {
                    { anchor ->
                        if (anchor != null && exactPage?.visibleNow == true && selection != null &&
                            selection.selectedNow(page) && viewModel.uiState.value.page == page &&
                            pageRuntime.windowEpoch.value === edgeWindow && currentBackingContext === backingContext) {
                            if (viewModel.uiState.value.hasStaticBackOperationStatus()) backAnchors.forget(page)
                            else backAnchors.note(page, anchor)
                        }
                        activity.noteEdgeBackTargetAnchor(page, selection, anchor)
                    }
                }
        val visiblePage = exactPage?.visibleNow == true
        val lyricsSettingsEvents = rememberCoroutineScope()
        SideEffect {
            if (visiblePage && page in setOf(ProbePage.SETTINGS, ProbePage.SETTINGS_PLAYER) &&
                viewModel.uiState.value.hasStaticBackOperationStatus()) backAnchors.forget(page)
        }
        val storage = if (page == ProbePage.SETTINGS_DATA) rememberStorageControls(visiblePage) else null
        val artworkSettings = if (page == ProbePage.SETTINGS_LIBRARY)
            rememberLibraryArtworkSettings(visiblePage && preferences.picker == null, libraryViewModel)
            else null
        var libraryManagementExpanded by rememberSaveable(page) { mutableStateOf(false) }
        val visibleFileManagement = if (visiblePage && page == ProbePage.LIBRARY) {
            fileOperationsViewModel.state.collectAsStateWithLifecycle().value
        } else null
        val libraryManagementVisible = libraryManagementExpanded || visibleFileManagement?.let {
            it.busy || it.batch != null || it.preview != null || it.progress != null || it.editor != null || it.draft != null || it.issue != null ||
                it.runtime is io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationsState.Unavailable ||
                (it.runtime as? io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationsState.Ready)?.recoveryRequired == true
        } == true
        val batchResultResources = LocalResources.current
        LaunchedEffect(exactPage, queue.editMessage, queue.snapshot?.generationId, queue.snapshot?.queueRevision) {
            val snapshot = queue.snapshot
            if (page == ProbePage.QUEUE && exactPage?.visibleNow == true &&
                queue.editMessage == io.github.onlinemo.meloxwatch.ui.queue.QueueEditMessage.MODE_SAVED) {
                toast.submit("queue-mode:${snapshot?.generationId}:${snapshot?.queueRevision}",
                    batchResultResources.getString(R.string.queue_mode_saved)) {
                    queueViewModel.acknowledgeModeMessage(snapshot?.generationId, snapshot?.queueRevision)
                }
            }
        }
        val libraryLyricsTitle = stringResource(if (libraryLyrics.busy) R.string.watch_track_lyrics else when (libraryLyrics.summary?.kind) {
            io.github.onlinemo.meloxwatch.data.lyrics.LyricsKind.SYNCHRONIZED ->
                if (libraryLyrics.summary?.hasWordTimings == true) R.string.watch_track_word_lyrics else R.string.watch_track_line_lyrics
            io.github.onlinemo.meloxwatch.data.lyrics.LyricsKind.PLAIN_TEXT -> R.string.watch_track_text_lyrics
            else -> R.string.watch_track_lyrics_unassociated
        })
        val libraryLyricsText = libraryLyrics.summary?.let { summary ->
            libraryLyricsSourceText(summary, hasAssociation = libraryLyrics.preferences?.primary != null) + if (summary.lineCount > 0) " · " +
                pluralStringResource(if (summary.kind == io.github.onlinemo.meloxwatch.data.lyrics.LyricsKind.PLAIN_TEXT)
                    R.plurals.watch_library_lyrics_plain_lines else if (summary.hasWordTimings) R.plurals.watch_library_lyrics_word_lines else R.plurals.watch_library_lyrics_lines,
                    summary.lineCount, summary.lineCount) else ""
        }
        LaunchedEffect(exactPage, visiblePage, visibleFileManagement?.batch != null) {
            if (page == ProbePage.LIBRARY && visiblePage && exactPage?.visibleNow == true) {
                playlistEntryViewModel.onVisible(if (visibleFileManagement?.batch != null) PlaylistEntrySurface.OTHER else PlaylistEntrySurface.LIBRARY)
            }
        }
        LaunchedEffect(exactPage, visiblePage, visibleFileManagement?.batchRefreshOperationId) {
            val operationId = visibleFileManagement?.batchRefreshOperationId
            if (operationId != null && page == ProbePage.LIBRARY && visiblePage && exactPage?.visibleNow == true) {
                libraryViewModel.reload()
                fileOperationsViewModel.acknowledgeBatchRefresh(operationId)
            }
        }
        LaunchedEffect(exactPage, visiblePage, visibleFileManagement?.singleRefresh, library.loading) {
            val refresh = visibleFileManagement?.singleRefresh
            if (refresh != null && page == ProbePage.LIBRARY && visiblePage && exactPage?.visibleNow == true &&
                libraryViewModel.refreshTrackAfterFileOperation(refresh.operationId, refresh.trackKey, refresh.returnToBrowse)) {
                fileOperationsViewModel.acknowledgeSingleRefresh(refresh.operationId)
            }
        }
        LaunchedEffect(exactPage, visiblePage, visibleFileManagement?.tagReadMessage) {
            val message = visibleFileManagement?.tagReadMessage
            if (message != null && page == ProbePage.LIBRARY && visiblePage && exactPage?.visibleNow == true) {
                val text = if (message.fieldCount == 0) batchResultResources.getString(R.string.watch_track_no_readable_tags)
                    else batchResultResources.getQuantityString(R.plurals.watch_track_tag_fields_read, message.fieldCount, message.fieldCount)
                toast.submit("tag-read:${message.id}", text) { fileOperationsViewModel.acknowledgeTagReadMessage(message.id) }
            }
        }
        LaunchedEffect(exactPage, visiblePage, trackPlaylists.message) {
            val message = trackPlaylists.message
            if (message != null && page == ProbePage.LIBRARY && visiblePage && exactPage?.visibleNow == true) {
                toast.submit("track-playlist:${message.id}", batchResultResources.getString(when (message.notice) {
                    TrackPlaylistNotice.ADDED -> R.string.watch_track_playlist_added
                    TrackPlaylistNotice.CREATED_AND_ADDED -> R.string.watch_track_playlist_created_added
                    TrackPlaylistNotice.CREATED_RETAINED -> R.string.watch_track_playlist_created_unconfirmed
                    TrackPlaylistNotice.CREATION_PENDING -> R.string.watch_track_playlist_creation_pending
                }, message.createdName.orEmpty())) { libraryTrackPlaylistsViewModel.acknowledgeMessage(message.id) }
            }
        }
        LaunchedEffect(exactPage, visiblePage, visibleFileManagement?.batchAddResult, visibleFileManagement?.batchFileResult,
            visibleFileManagement?.batchMessage) {
            val result = visibleFileManagement?.batchAddResult
            val fileResult = visibleFileManagement?.batchFileResult
            val message = visibleFileManagement?.batchMessage
            if (page == ProbePage.LIBRARY && visiblePage && exactPage?.visibleNow == true) {
                if (fileResult != null) {
                    val text = batchResultResources.getQuantityString(
                        if (fileResult.kind == io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind.DELETE_ORIGINAL)
                            R.plurals.watch_batch_result_deleted else R.plurals.watch_batch_result_removed,
                        fileResult.completed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), fileResult.completed)
                    toast.submit("batch-file-result:${fileResult.operationId}", text) {
                        fileOperationsViewModel.acknowledgeBatchFileResult(fileResult.operationId)
                    }
                } else if (result != null) {
                    val commit = result.commit
                    val text = when {
                        commit.wasReplay -> batchResultResources.getString(R.string.watch_batch_result_replay, commit.addedCount, commit.duplicateCount)
                        commit.addedCount > 0 -> batchResultResources.getQuantityString(R.plurals.watch_batch_result_added,
                            commit.addedCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), commit.addedCount)
                        else -> batchResultResources.getString(R.string.watch_batch_result_duplicate)
                    }
                    toast.submit("batch-result:${result.operationId}", text) {
                        fileOperationsViewModel.acknowledgeBatchAddResult(result.operationId)
                    }
                } else if (message != null) {
                    val text = when (message.notice) {
                        io.github.onlinemo.meloxwatch.ui.fileoperations.LibraryBatchNotice.EMPTY_SELECTION -> R.string.watch_batch_empty_selection
                        io.github.onlinemo.meloxwatch.ui.fileoperations.LibraryBatchNotice.CHOOSE_TARGET -> R.string.watch_batch_choose_target
                        io.github.onlinemo.meloxwatch.ui.fileoperations.LibraryBatchNotice.READ_ONLY_TARGET -> R.string.playlist_error_automatic
                    }
                    toast.submit("batch-notice:${message.id}", batchResultResources.getString(text)) {
                        fileOperationsViewModel.acknowledgeBatchMessage(message.id)
                    }
                }
            }
        }
        val headerBackdropHost = remember(exactPage, edgeDrawing) {
            WatchHeaderBackdropHost(exactPage, edgeDrawing, activity::currentHeaderDrawingScope)
        }
        DisposableEffect(headerBackdropHost) { onDispose { headerBackdropHost.close() } }
        SideEffect { if (page == state.page) edgeDrawing.notePresented(exactPage) }
        DisposableEffect(exactPage, visiblePage, page) {
            if (visiblePage && page in setOf(ProbePage.QUEUE, ProbePage.PLAYBACK, ProbePage.LYRICS)) {
                playbackBackgroundPage = exactPage
            }
            onDispose { if (playbackBackgroundPage === exactPage) playbackBackgroundPage = null }
        }
        DisposableEffect(exactPage, page, headerBackdropHost, library.detail?.trackKey, library.detail?.location,
            library.detailPanel, library.detailSection, library.page?.view, libraryNavigation, visibleFileManagement?.single?.ownerId) {
            var entryStarted = false
            var queueStarted = false
            var outputStarted = false
            var libraryLyricsStarted = false
            var trackPlaylistsStarted = false
            val registration = exactPage?.installOverviewObservers {
                // Ordinary overview rebinding keeps the current page's header owner alive.
                // Its actual Page/Window retirement still drops native resources synchronously.
                if (exactPage?.visibleNow != true) headerBackdropHost.close()
                if (trackPlaylistsStarted) {
                    trackPlaylistsStarted = false
                    libraryTrackPlaylistsViewModel.hide()
                }
                if (outputStarted) {
                    outputStarted = false
                    viewModel.mediaOutput.onHidden()
                }
                if (libraryLyricsStarted) {
                    libraryLyricsStarted = false
                    libraryTrackLyricsViewModel.setVisible(false)
                }
                try {
                    if (queueStarted) {
                        queueStarted = false
                        queueViewModel.onHidden(preserveEditor = page == ProbePage.QUEUE &&
                            viewModel.uiState.value.page == ProbePage.QUEUE && activityBinding.isCurrent &&
                            watchWindowRuntime.visibility.value.visible)
                    }
                } finally {
                    if (entryStarted) {
                        entryStarted = false
                        playlistEntryViewModel.onHidden(retainEdgeBack = activity.retainsPlaylistBack())
                    }
                }
            }
            if (registration?.isCurrent == true) {
                val track = library.detail
                val view = library.page?.view
                if (page == ProbePage.LIBRARY && library.screen == LibraryScreen.DETAIL && track != null && view != null &&
                    library.detailPanel == LibraryDetailPanel.TRACK && library.detailSection == LibraryDetailSection.MORE && visibleFileManagement?.single == null) {
                    libraryTrackPlaylistsViewModel.show(track, view, libraryNavigation)
                    trackPlaylistsStarted = true
                }
                if (page == ProbePage.LIBRARY && library.screen == LibraryScreen.DETAIL && track != null &&
                    visibleFileManagement?.single == null && (library.detailPanel == LibraryDetailPanel.LYRICS ||
                        library.detailPanel == LibraryDetailPanel.TRACK && library.detailSection == LibraryDetailSection.LYRICS)) {
                    libraryTrackLyricsViewModel.begin(track)
                    libraryTrackLyricsViewModel.setVisible(true)
                    libraryLyricsStarted = true
                }
                if (page == ProbePage.OUTPUT) {
                    outputStarted = true
                    viewModel.mediaOutput.onVisible()
                }
                entryStarted = true
                playlistEntryViewModel.onVisible(when (page) {
                    ProbePage.PLAYLISTS -> PlaylistEntrySurface.PLAYLISTS
                    ProbePage.LIBRARY, ProbePage.SEARCH -> PlaylistEntrySurface.LIBRARY
                    ProbePage.QUEUE, ProbePage.LYRICS -> PlaylistEntrySurface.PLAYBACK_BACKGROUND
                    ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.PLAYBACK_DETAILS -> PlaylistEntrySurface.PLAYBACK
                    else -> PlaylistEntrySurface.OTHER
                })
                if (registration.isCurrent && page in setOf(ProbePage.QUEUE, ProbePage.HOME)) {
                    queueStarted = true
                    queueViewModel.onVisible(readRows = page == ProbePage.QUEUE)
                }
            }
            onDispose { registration?.close() }
        }
        val dspFontText = remember(exactPage, page) {
            if (page == ProbePage.DSP && exactPage != null) DspVisibleFontText { exactPage.visibleNow } else null
        }
        DisposableEffect(dspFontText) {
            onDispose { dspFontText?.close() }
        }
        val dspText = dspFontText?.snapshot ?: DspFontTextSnapshot.EMPTY
        val retireDspText = remember(dspFontText) { { dspFontText?.close(); Unit } }
        DisposableEffect(exactPage, metadataLookupViewModel, page) {
            val kind = when (page) {
                ProbePage.LOCAL_LYRICS_LOOKUP -> LocalMetadataKind.LYRICS
                ProbePage.LOCAL_ARTWORK_LOOKUP -> LocalMetadataKind.ARTWORK
                else -> null
            }
            val ticket = if (kind != null && exactPage?.visibleNow == true) metadataLookupViewModel.bindPresentation(kind) else null
            val registered = if (ticket != null) exactPage?.installUiWork(ticket::close) else null
            if (registered?.isCurrent == true) ticket?.show() else ticket?.close()
            onDispose { registered?.close(); ticket?.close() }
        }
        LaunchedEffect(exactPage, visiblePage, active, presented, backup.targetPickerPending) {
            if (page == ProbePage.BACKUP && activityBinding.isCurrent) {
                val selected = viewModel.uiState.value.page == ProbePage.BACKUP
                backupViewModel.setPageSelected(selected)
                // The target chooser retains the route and ticket while the backup controls retire.
                // A queued result resumes only after the actual backup page is presented again.
                backupViewModel.setVisible(selected && exactPage?.visibleNow == true && active && presented &&
                    !backupViewModel.state.value.targetPickerPending, retainEdgeBack = activity.retainsPageBack(ProbePage.BACKUP))
            }
        }
        val entryPresentation = rememberProbeLyricsEntry(exactPage, page, lyricsEntryViewModel, viewModel)
        savedPages.SaveableStateProvider(page.name) {
            val queuePanels = rememberSaveableStateHolder()
            val libraryPanels = rememberSaveableStateHolder()
            val preferencesPanels = rememberSaveableStateHolder()
            val playlistPanels = rememberSaveableStateHolder()
            val onlinePanels = rememberSaveableStateHolder()
            val backupPanels = rememberSaveableStateHolder()
            val appearancePanels = rememberSaveableStateHolder()
            val preferencesPickerVisit = remember(preferences.picker) {
                preferences.picker?.let { java.util.UUID.randomUUID().toString() }
            }
            val languagePickerVisit = remember(appearanceLanguagePickerToken) {
                appearanceLanguagePickerToken?.let { java.util.UUID.randomUUID().toString() }
            }
            var libraryPanelHistory by rememberSaveable(libraryPanels) { mutableStateOf(emptyList<String>()) }
            val libraryPanelKey = visibleFileManagement?.single?.takeUnless {
                io.github.onlinemo.meloxwatch.ui.library.isInlineTrackDeletion(library, visibleFileManagement)
            }?.let {
                "SINGLE:${it.track.trackKey}:${it.ownerId}:${visibleFileManagement.singleStage}"
            } ?: visibleFileManagement?.batch?.let { "BATCH:${it.fileKind ?: "ADD"}" }
                ?: if (library.screen == LibraryScreen.DETAIL)
                    "DETAIL:${library.detail?.trackKey}:${libraryNavigation.savedStateId}:${library.detailPanel}:${library.detailSection}:${trackPlaylists.create?.ownerId}"
                else if (library.isGroupBrowse) "GROUP:${library.browseScrollId}"
                else library.level.name
            LaunchedEffect(libraryPanels, libraryPanelKey, library.groupScrollIds) {
                if (libraryPanelKey.startsWith("DETAIL:") || libraryPanelKey.startsWith("SINGLE:") || libraryPanelKey.startsWith("GROUP:")) {
                    val recent = (libraryPanelHistory.filterNot { it == libraryPanelKey } + libraryPanelKey).toMutableList()
                    val sources = library.groupScrollIds.map { "GROUP:$it" }.toSet()
                    // 两层来源和当前分组保持返位，详情变体优先退休；动态保存槽仍最多四个。
                    while (recent.size > 4) {
                        val retired = recent.firstOrNull { it != libraryPanelKey && it !in sources } ?: break
                        recent.remove(retired)
                        libraryPanels.removeState(retired)
                    }
                    libraryPanelHistory = recent
                }
            }
            var visibleKeys by remember(page) { mutableStateOf<List<Any>>(emptyList()) }
            val queueRowsIdentity = queue.rowsIdentity
            val recordVisibleKeys = remember(exactPage, page, libraryViewModel, queueViewModel, queueRowsIdentity) {
                { keys: List<Any> ->
                    if (exactPage?.visibleNow == true) {
                        visibleKeys = keys
                        if (page in setOf(ProbePage.LIBRARY, ProbePage.SEARCH)) libraryViewModel.setVisibleItemKeys(keys)
                        if (page == ProbePage.QUEUE) queueViewModel.setVisibleItemKeys(queueRowsIdentity, keys)
                    }
                }
            }
            LaunchedEffect(exactPage, page, entryState.associationPreview?.previewId) {
                if (page == ProbePage.LYRICS_OPTIONS && exactPage?.visibleNow == true &&
                    entryState.associationPreview != null) viewModel.showPage(ProbePage.LYRICS_ASSOCIATION)
            }
            val resetScroll = when (page) {
                ProbePage.QUEUE -> {
                    val draft = queue.editor
                    val generation = queue.snapshot?.generationId
                    val lane = if (draft == null || draft.action == QueueEditAction.CHOOSE_ENTRY) generation
                        else "$generation:${draft.action}:${draft.operationId}"
                    lane to queue.pageStart
                }
                ProbePage.LIBRARY -> visibleFileManagement?.single?.takeUnless {
                    io.github.onlinemo.meloxwatch.ui.library.isInlineTrackDeletion(library, visibleFileManagement)
                }?.let { single ->
                    "single:${single.ownerId}:${visibleFileManagement.singleStage}" to 0L
                } ?: visibleFileManagement?.batch?.let { batch ->
                    "batch:${batch.fileKind ?: "ADD"}:${batch.draft.draftId}" to batch.pageStart
                } ?: if (library.screen == LibraryScreen.DETAIL)
                    "detail:${library.detail?.trackKey}:${libraryNavigation.savedStateId}:${library.detailPanel}:${library.detailSection}:${trackPlaylists.create?.ownerId}" to 0L
                    else if (library.level != LibraryLevel.BROWSE) library.level.name to 0L
                    else if (library.isGroupBrowse)
                        "group:${library.browseScrollId}:${library.browseWindowIdentity}:${library.artworkRefreshPreview?.refreshId}" to 0L
                    else "${library.level}:${library.screen}:${library.page?.view?.viewId}:${library.artworkRefreshPreview?.refreshId}" to library.pageStart
                ProbePage.APPEARANCE -> (languagePickerVisit ?: appearanceSection.name) to 0L
                ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS,
                ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_LIBRARY, ProbePage.SETTINGS_DATA ->
                    preferencesPickerVisit?.let { it to 0L }
                ProbePage.ONLINE, ProbePage.LISTEN_NOW -> "${online.screen}:${online.snapshot?.id}" to online.pageStart
                ProbePage.SEARCH -> "${online.screen}:${online.snapshot?.id}:${library.page?.view?.viewId}:${online.pageStart}:${library.pageStart}" to 0L
                ProbePage.RADIO -> {
                    val stage = when {
                        radio.cleanupPending -> "cleanup"
                        radio.submitting -> "submitting"
                        radio.working -> "preparing"
                        radio.confirmation != null -> "confirm"
                        else -> "browse"
                    }
                    "radio:$stage:${radio.confirmation?.command?.operationId}" to 0L
                }
                ProbePage.HELP -> "${about.page}:${about.guideStep}:${about.licenseId}" to 0L
                ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP ->
                    "${metadataLookup.kind}:${metadataLookup.preview?.id}:${metadataLookup.candidates.firstOrNull()?.id}" to 0L
                ProbePage.PLAYLISTS -> "${playlists.screen}:${playlists.view?.viewId}:${playlists.importDraft?.preview?.previewId}:" +
                    "${playlistEntry.screen}:${playlistEntry.folder?.nodeId}:${playlistEntry.replacements?.nextCursor}" to playlists.pageStart
                else -> null
            }
            val renderContent: @Composable () -> Unit = {
            if (page in setOf(ProbePage.BACKUP, ProbePage.LYRICS, ProbePage.PLAYBACK_ACTIONS, ProbePage.PLAYBACK)) {
                SideEffect { if (visiblePage) activity.noteIdlePane(page, page) }
            }
            val protectsRoundRows = screenShape == ScreenShape.ROUND || LocalConfiguration.current.isScreenRound
            val rowEdges = remember(exactPage, fullWindowCircle, protectsRoundRows) {
                fullWindowCircle?.takeIf { protectsRoundRows }?.let { circle ->
                    WatchRowEdgeContext(circle) { exactPage?.visibleNow == true }
                }
            }
            val idleScene = activity.currentIdleScene()
            val wake = activity.idleViewport.pendingWake(idleScene)
            val drawnWindow = exactPage?.windowEpoch
            val bodyDrawn = {
                if (wake != null && exactPage?.visibleNow == true &&
                    watchWindowRuntime.visibility.value.visible && watchWindowRuntime.displayState.value == WatchDisplayState.ACTIVE &&
                    pageRuntime.windowEpoch.value === drawnWindow && viewModel.uiState.value.page == page &&
                    !activity.edgeBackInProgress && activity.currentIdleScene() == idleScene) {
                    activity.idleViewport.didDrawBody(wake, idleScene)
                }
            }
            CompositionLocalProvider(LocalWatchRowEdgeContext provides rowEdges,
                LocalWatchBodyDrawn provides bodyDrawn,
                LocalWatchPowerSnapshot provides powerSnapshot,
                LocalWatchHeaderBackdropHost provides headerBackdropHost,
                LocalWatchPlaybackVisualMemory provides playbackVisualMemory.takeIf { page == ProbePage.PLAYBACK },
                LocalWatchLyricsMotionDrawing provides lyricsMotionDrawing.takeIf { page == ProbePage.LYRICS }) {
            WatchToastScene(toast, visiblePage, protectsRoundRows, toastVisual) {
            if (page == ProbePage.BACKUP) {
                val backupPane = ProbeBackupPaneState(backup, backupViewModel.pendingRelinkTargetRequest, library,
                    activity.currentBackPane(page))
                SideEffect { if (visiblePage) activity.noteIdlePane(page, backup.page) }
                ProbePaneTransition(backupPane, visiblePage,
                    contentKey = { it.visit?.key ?: it.state.page },
                    isReturning = { from, to -> activity.isPaneReturning(page, from.visit, to.visit) },
                    skipTransition = { from, to -> activity.completedPaneReturn(page, from.visit, to.visit) },
                    onSettled = { activity.paneNavigationSettled(page, backupPane.visit, it) }) { shown, paneActive ->
                val backup = shown.state
                val library = shown.library
                val targetRequest = shown.targetRequest
                val visiblePage = visiblePage && paneActive
                val backupLane = activity.capturedPaneSaveableKey(shown.visit,
                    "backup:${backup.page}:${backup.selectedMissing?.trackId}:${backup.selectedMissing?.hintId}")
                backupPanels.SaveableStateProvider("$backupLane:target:${targetRequest?.missingTrackId}") {
                Box(Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    if (visiblePage && !activity.edgeBackInProgress) {
                        activity.noteEdgeBackPaneTargetAnchor(page, shown.visit, exactSelection, null)
                        activity.onEdgeBackPaneTargetDrawn(page, shown.visit, exactSelection)
                    }
                }) {
                if (targetRequest != null) {
                    ProbePageContent(screenShape, "${targetRequest.missingTrackId}:${library.page?.view?.viewId}" to library.pageStart,
                        visible = visiblePage, ownerKey = exactPage?.identity, physicalCircle = physicalCircle,
                        headerTitle = stringResource(R.string.backup_ui_choose_relink),
                        headerLeftLabel = stringResource(R.string.probe_back), onHeaderLeft = back,
                        headerMayUse = { exactPage?.visibleNow == true }) {
                        item {
                            if (library.loading) WatchText(stringResource(R.string.library_loading))
                            if (library.showingPreviousData) WatchText(stringResource(R.string.library_previous_data))
                            library.issue?.let { WatchText(stringResource(libraryIssueText(it)), error = true) }
                            ProbeButton(stringResource(R.string.library_reload), enabled = !library.loading, onClick = libraryViewModel::reload)
                        }
                        val tracks = library.page?.tracks.orEmpty()
                        if (!library.loading && tracks.isEmpty()) item { WatchText(stringResource(R.string.library_empty)) }
                        items(tracks, key = { "backup-target:${it.trackKey.providerId}:${it.trackKey.trackId}" }) { track ->
                            WatchContentRow(enabled = !library.loading && !library.showingPreviousData && library.issue == null &&
                                (track.availability in setOf(LibraryAvailability.AVAILABLE, LibraryAvailability.UNKNOWN) ||
                                    targetRequest.cueTarget && track.cueReference != null),
                                onClick = { backupViewModel.relinkTargetPicked(targetRequest, track.trackKey) }) {
                                WatchText(track.title, primary = true)
                                WatchText(track.displayArtist ?: stringResource(R.string.library_unknown))
                                WatchText(track.filename)
                            }
                            if (targetRequest.cueTarget && track.cueReference != null) WatchActionRow(
                                stringResource(R.string.cue_relink_original_native), enabled = !library.loading &&
                                    !library.showingPreviousData && library.issue == null,
                                onClick = { backupViewModel.relinkTargetPicked(targetRequest, track.trackKey, preferRegisteredNative = true) })
                        }
                        item {
                            ProbeButton(stringResource(R.string.library_previous_page), library.hasPrevious, onClick = libraryViewModel::previousPage)
                            ProbeButton(stringResource(R.string.library_next_page), library.hasNext, onClick = libraryViewModel::nextPage)
                        }
                    }
                } else WatchBackupSettings(backup, screenShape, visiblePage, backupActions, onBack = back)
                }
                }
                }
            } else if (page == ProbePage.LYRICS) {
                ProbeLyricsScreen(app, exactPage, entryPresentation, lyricsEntryViewModel, state, screenShape,
                    presented = active && presented,
                    onBack = { if (exactPage?.visibleNow == true) viewModel.showPage(ProbePage.PLAYBACK) },
                    onOptions = { if (exactPage?.visibleNow == true) viewModel.showPage(ProbePage.LYRICS_OPTIONS) },
                    onMenu = { if (exactPage?.visibleNow == true) openMenu() },
                    confirmation = { play, cancel ->
                        ProbePageContent(screenShape, null, visible = visiblePage, ownerKey = exactPage?.identity,
                            physicalCircle = physicalCircle) {
                            item { ProbeLyricsPlayControls(play, lyricsEntryViewModel, cancel) }
                        }
                    })
            } else if (page == ProbePage.PLAYBACK_ACTIONS) {
                PlaybackActionsPage(screenShape, state, viewModel, visiblePage,
                    visibleNow = { exactPage?.visibleNow == true }, physicalCircle = physicalCircle, onBack = back) {
                    PlaybackActionMenu(state, viewModel, playlistEntry, playlistEntryViewModel,
                        visiblePage, visibleNow = { exactPage?.visibleNow == true }, openDocument = openDocument,
                        onAddPlaying = { playlistEntryViewModel.addPlaying(showAddTargets) }, onPlaylists = openPlaylists)
                }
            } else if (page == ProbePage.PLAYBACK) {
                NowPlayingContent(screenShape, state, viewModel, playlistEntry,
                    preferences.effective.artworkReadPath, library.artworkRevision, visiblePage,
                    retained = playbackDrawingValues,
                    physicalCircle = physicalCircle, visibleNow = { exactPage?.visibleNow == true },
                    hasCrown = preferences.effective.hasCrown == true, onMenu = openMenu, theme = appearance.theme)
            } else {
                val paneKey: Any = when {
                    page.isPreferencesEditorPage() -> preferences.picker?.kind?.name ?: "root"
                    page == ProbePage.APPEARANCE -> if (appearanceLanguagePickerToken == null) appearanceSection.name else "language"
                    page == ProbePage.HELP -> "${about.page}:${about.guideStep}:${about.licenseId}"
                    page == ProbePage.LIBRARY -> libraryPanelKey
                    page == ProbePage.PLAYLISTS -> "${playlists.screen}:${playlistEntry.screen}"
                    page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH) -> online.screen
                    page == ProbePage.QUEUE -> queue.editor?.action ?: "rows"
                    else -> page
                }
                SideEffect { if (visiblePage) activity.noteIdlePane(page, paneKey) }
                val paneDepth = when {
                    page.isPreferencesEditorPage() -> if (preferences.picker == null) 0 else 1
                    page == ProbePage.APPEARANCE -> if (appearanceLanguagePickerToken != null) 2
                        else if (appearanceSection == AppearanceSection.OVERVIEW) 0 else 1
                    page == ProbePage.HELP -> when (about.page) {
                        HelpPage.OVERVIEW -> 0
                        HelpPage.LICENSES -> 1
                        HelpPage.LICENSE_TEXT -> 2
                        else -> 1
                    }
                    page == ProbePage.LIBRARY -> when {
                        library.screen == LibraryScreen.DETAIL -> 3
                        library.level == LibraryLevel.ROOT -> 0
                        library.level == LibraryLevel.LOCAL_HOME -> 1
                        else -> 2
                    }
                    page == ProbePage.PLAYLISTS -> if (playlistEntry.screen != PlaylistPickerScreen.NONE) 3
                        else if (playlists.screen == PlaylistScreen.CATALOG) 0
                        else if (playlists.screen == PlaylistScreen.DETAILS) 1 else 2
                    page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH) -> when (online.screen) {
                        OnlineScreen.HOME -> 0
                        OnlineScreen.SEARCH, OnlineScreen.CATALOG -> if (page == ProbePage.SEARCH) 0 else 1
                        else -> 2
                    }
                    page == ProbePage.QUEUE -> if (queue.editor == null) 0 else 1
                    else -> 0
                }
                val revealFirstItemId = if (page == ProbePage.LIBRARY &&
                    libraryShowsSourcesContent(library, visibleFileManagement, hasFileOperationsModel = true))
                    sources.playPreviewSelection?.entry?.queueEntryId else null
                val pane = ProbeInnerPaneState(paneKey, paneDepth, libraryPanelKey, resetScroll, revealFirstItemId, preferences,
                    appearance, appearanceSection, about, library, appearanceLanguagePickerToken, activity.currentBackPane(page),
                    queue, online, playlists, playlistEntry)
                val listContent: @Composable (ProbeInnerPaneState, Boolean) -> Unit = { shown, paneActive ->
                    val preferences = shown.preferences
                    val appearance = shown.appearance
                    val appearanceSection = shown.appearanceSection
                    val about = shown.about
                    val library = shown.library
                    val queue = shown.queue
                    val online = shown.online
                    val playlists = shown.playlists
                    val playlistEntry = shown.playlistEntry
                    val resetScroll = shown.resetScroll
                    val visiblePage = visiblePage && paneActive
                    val listNavigation = libraryNavigation.takeIf { page == ProbePage.LIBRARY }
                    val listVisibleKeys = remember(recordVisibleKeys, listNavigation) {
                        { keys: List<Any> -> if (listNavigation?.isCurrent != false) recordVisibleKeys(keys) }
                    }
                    val hasOperationStatus = state.notice != null || state.fileIssue != null ||
                        (state.queueIssue ?: state.sessionQueueIssue) != null || state.startupRecoveryRequired ||
                        state.listeningIssue != null || state.isReading
                    val statusWithinSources = page == ProbePage.LIBRARY &&
                        libraryShowsSourcesContent(library, visibleFileManagement, hasFileOperationsModel = true)
                    val appearanceRows = if (page == ProbePage.APPEARANCE) {
                        val languageToken = shown.languageToken
                        if (languageToken != null) rememberWatchAppearanceLanguageListContent(
                            appearance, appearanceViewModel, visiblePage, languageToken,
                            onClose = closeAppearanceLanguage)
                        else rememberWatchAppearanceListContent(appearance, appearanceViewModel, visiblePage, launchAppearancePicker,
                            onOpenScreenShape = {
                                if (exactPage?.visibleNow == true) {
                                    preferencesViewModel.enterEditor()
                                    shapePickerFromAppearance = true
                                    shapePickerPending = true
                                    viewModel.showPage(ProbePage.SETTINGS_WATCH)
                                }
                            }, onBack = back,
                            preview = {
                                if (exactPage != null) ProbeCandidateThemeFontPreview(app, exactPage, appearance, appearanceViewModel)
                            }, section = appearanceSection, onSectionChange = {
                                if (exactPage?.visibleNow == true && !preferencesViewModel.uiState.value.isSaving) {
                                    if (it == AppearanceSection.BACKGROUND) preferencesViewModel.enterEditor()
                                    else preferencesViewModel.clearDraft()
                                    appearanceSectionName = it.name
                                }
                            }, hostOwnsHeader = true,
                            onOpenLanguagePicker = { if (exactPage?.visibleNow == true) openAppearanceLanguage() })
                    } else null
                    val powerRows = if (page == ProbePage.SETTINGS_BATTERY)
                        io.github.onlinemo.meloxwatch.ui.watch.rememberWatchPowerSettingsListContent(appearance, appearanceViewModel, visiblePage)
                        else null
                    val sleepSummaryRows = if (page == ProbePage.SLEEP_TIMER_NOTIFICATIONS)
                        rememberSleepTimerSummaryListContent(preferencesViewModel) { viewModel.showPage(ProbePage.SLEEP_TIMER) }
                        else null
                    ProbePageContent(screenShape, resetScroll, visible = visiblePage,
                        ownerKey = listNavigation ?: page,
                        physicalCircle = physicalCircle,
                        revealFirstItemId = shown.revealFirstItemId,
                        onInputFocus = { within, direct ->
                            if (page in setOf(ProbePage.HOME, ProbePage.SEEK, ProbePage.VOLUME)) viewModel.setPlaybackInputFocused(page, within, direct)
                        },
                        onVisibleKeys = listVisibleKeys, onVisibleAnchor = { anchor ->
                            parentAnchor?.invoke(anchor)
                            activity.noteEdgeBackPaneTargetAnchor(page, shown.backPreviewPane, exactSelection, anchor)
                        }, onDrawn = {
                            if (visiblePage && !activity.edgeBackInProgress)
                                activity.onEdgeBackPaneTargetDrawn(page, shown.backPreviewPane, exactSelection)
                        },
                        compactRows = page in setOf(ProbePage.HOME, ProbePage.LIBRARY, ProbePage.QUEUE, ProbePage.LISTEN_NOW,
                            ProbePage.SEARCH, ProbePage.OUTPUT, ProbePage.APPEARANCE, ProbePage.LYRICS_SETTINGS) || page.isSettingsRoute(),
                        transparent = page == ProbePage.QUEUE,
                        headerTitle = when {
                            page.isPreferencesEditorPage() && preferences.picker != null -> preferencesPickerTitle(preferences.picker.kind)
                            page == ProbePage.APPEARANCE && shown.languageToken != null -> stringResource(R.string.appearance_language)
                            page == ProbePage.HELP -> watchHelpPageTitle(about)
                            else -> stringResource(when (page) {
                            ProbePage.LIBRARY -> visibleFileManagement?.single?.takeUnless {
                                io.github.onlinemo.meloxwatch.ui.library.isInlineTrackDeletion(library, visibleFileManagement)
                            }?.let { single ->
                                if (single.kind == io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind.WRITE_TAGS) R.string.watch_track_tags
                                else io.github.onlinemo.meloxwatch.ui.fileoperations.kindText(visibleFileManagement.preview?.kind ?: single.kind)
                            } ?: visibleFileManagement?.batch?.let { batch -> when (batch.fileKind) {
                                io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind.REMOVE_FROM_INDEX -> R.string.file_remove_index
                                io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind.DELETE_ORIGINAL -> R.string.file_delete_original
                                else -> R.string.watch_batch_add
                            } } ?: if (library.screen == LibraryScreen.DETAIL) when (library.detailPanel) {
                                LibraryDetailPanel.TRACK -> if (trackPlaylists.trackKey == library.detail?.trackKey && trackPlaylists.create != null)
                                    R.string.watch_track_create_playlist else R.string.watch_track_page
                                LibraryDetailPanel.LYRICS -> R.string.watch_track_lyrics
                                LibraryDetailPanel.DISPLAY_NAME -> R.string.watch_track_display_name
                            } else libraryPageTitle(library)
                            ProbePage.APPEARANCE -> appearancePageTitle(appearanceSection)
                            else -> pageTitle(page)
                        }) },
                        showHeaderTitle = page != ProbePage.QUEUE,
                        headerLeftLabel = stringResource(if (page == ProbePage.QUEUE) R.string.watch_open_menu else R.string.probe_back),
                        headerLeftGlyph = if (page == ProbePage.QUEUE) WatchGlyph.QUEUE else WatchGlyph.BACK,
                        onHeaderLeft = if (page == ProbePage.QUEUE) openMenu else ({ activity.onBackPressedDispatcher.onBackPressed() }),
                        headerRightLabel = if (page == ProbePage.QUEUE && queue.editor == null) queueHeaderDescription(queue.snapshot) else null,
                        headerRightGlyph = when {
                            queue.snapshot?.mode?.repeat == QueueRepeatMode.SINGLE -> WatchGlyph.REPEAT_ONE
                            queue.snapshot?.mode?.repeat == QueueRepeatMode.LIST -> WatchGlyph.REPEAT
                            queue.snapshot?.mode?.shuffle == true -> WatchGlyph.SHUFFLE
                            else -> WatchGlyph.SEQUENCE
                        },
                        headerRightEnabled = queue.canSelect && !queue.editorConflict && !state.playbackCommandPending,
                        headerRightIconColor = if (page == ProbePage.QUEUE) {
                            val palette = LocalWatchThemeColors.current
                            if (queue.snapshot?.mode?.let { it.shuffle || it.repeat != QueueRepeatMode.OFF } == true)
                                watchVolumeAccent(palette.accent, palette.text, palette.background) else palette.secondary
                        } else null,
                        onHeaderRight = if (page == ProbePage.QUEUE && queue.editor == null) ({
                            if (exactPage?.visibleNow == true) applyMenuMode(queue.snapshot, queueViewModel, viewModel) { mode ->
                                when {
                                    mode.repeat == QueueRepeatMode.SINGLE -> mode.copy(repeat = QueueRepeatMode.OFF, cycleLimit = null)
                                    mode.repeat == QueueRepeatMode.LIST -> mode.copy(repeat = QueueRepeatMode.SINGLE, cycleLimit = null)
                                    mode.shuffle -> mode.copy(shuffle = false, repeat = QueueRepeatMode.LIST, cycleLimit = null)
                                    else -> mode.copy(shuffle = true)
                                }
                            }
                        }) else null,
                        headerMayUse = { exactPage?.visibleNow == true && listNavigation?.isCurrent != false }) {
                        if (page !in setOf(ProbePage.HELP, ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP) &&
                            hasOperationStatus && !statusWithinSources) item {
                            OperationStatus(
                                state,
                                onCancel = viewModel::cancelFileRead,
                                onRetryQueue = viewModel::retryQueueRestore,
                            )
                        }
                        when (page) {
                            ProbePage.HOME -> {
                                if (preferences.storage is PreferencesState.Ready &&
                                    preferences.effective.help.offerInitialGuide && preferences.effective.help.showTips) {
                                    item(key = "help:first-use") {
                                        WatchText(stringResource(R.string.help_first_use))
                                        ProbeButton(stringResource(R.string.help_begin_guide), primary = true) {
                                            directHelpEntry = false
                                            aboutViewModel.beginGuide()
                                            viewModel.showPage(ProbePage.HELP)
                                        }
                                    }
                                }
                                homeContent(state, viewModel, playlistEntry, playlistEntryViewModel, queue, queueViewModel,
                                    onLibrary = { libraryViewModel.showHub(); viewModel.showPage(ProbePage.LIBRARY) },
                                    onListenNow = {
                                        if (onlineViewModel.prepareListenNow()) viewModel.showPage(ProbePage.LISTEN_NOW)
                                    },
                                    onSearch = {
                                        if (onlineViewModel.prepareSharedSearch()) {
                                            libraryViewModel.clearSearch()
                                            viewModel.showPage(ProbePage.SEARCH)
                                        }
                                    },
                                    visible = visiblePage, visibleNow = { exactPage?.visibleNow == true })
                            }
                            ProbePage.HELP -> watchHelpContent(about, aboutViewModel, onBack = back,
                                onLibrary = { viewModel.showPage(ProbePage.LIBRARY) }, onExternal = activity::openProjectPage,
                                onSettings = { viewModel.showPage(ProbePage.SETTINGS) }, hostOwnsHeader = true)
                            ProbePage.RADIO -> localRadioContent(radio, radioViewModel,
                                visiblePage && !state.playbackCommandPending && state.playback.isConnected,
                                visibleNow = { exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.RADIO) },
                                onLibrary = { if (exactPage?.visibleNow == true) viewModel.showPage(ProbePage.LIBRARY) })
                            ProbePage.LISTEN_NOW -> {
                                onlineContent(online, onlineViewModel, visiblePage, visibleKeys = visibleKeys, listenNow = true)
                                if (online.screen == OnlineScreen.HOME) listenNowRecentContent(listening, listeningViewModel,
                                    openTrack = { key -> if (exactPage?.visibleNow == true) {
                                        libraryViewModel.show(LibraryScreen.HISTORY)
                                        libraryViewModel.openTrackFromHistory(key)
                                        viewModel.showPage(ProbePage.LIBRARY)
                                    } }, openHistory = { if (exactPage?.visibleNow == true) {
                                        libraryViewModel.show(LibraryScreen.HISTORY)
                                        viewModel.showPage(ProbePage.LIBRARY)
                                    } })
                            }
                            ProbePage.SEARCH -> {
                                val resultsVisible = online.screen in setOf(OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG)
                                val submitSearch = {
                                    if (exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.SEARCH) &&
                                        library.searchInputValid && library.searchDraft.isNotBlank()) {
                                        libraryViewModel.submitSearch()
                                        onlineViewModel.searchShared(library.searchDraft)
                                    }
                                }
                                if (resultsVisible) item(key = "search:input", contentType = WatchStaticListItem) {
                                    WatchSearchField(library.searchDraft, { value ->
                                        if (exactPage?.visibleNow == true) {
                                            libraryViewModel.updateSearch(value)
                                            onlineViewModel.editSharedSearch(value)
                                        }
                                    }, submitSearch, visiblePage, placeholder = R.string.watch_search_placeholder)
                                    WatchActionRow(stringResource(R.string.library_search),
                                        enabled = visiblePage && library.searchInputValid && library.searchDraft.isNotBlank(), onClick = submitSearch)
                                    if (library.searchDraft.isNotEmpty()) WatchActionRow(stringResource(R.string.library_search_clear), enabled = visiblePage) {
                                        if (exactPage?.visibleNow == true) {
                                            libraryViewModel.clearSearch()
                                            onlineViewModel.editSharedSearch("")
                                        }
                                    }
                                }
                                if (resultsVisible) item(key = "search:online-title", contentType = WatchTextListItem) {
                                    WatchSectionTitle(stringResource(R.string.watch_search_online))
                                }
                                onlineContent(online, onlineViewModel, visiblePage, visibleKeys = visibleKeys, sharedSearch = true,
                                    onSearchHistorySelection = libraryViewModel::updateSearch)
                                if (resultsVisible) {
                                    item(key = "search:local-title", contentType = WatchTextListItem) { WatchSectionTitle(stringResource(R.string.watch_search_local)) }
                                    librarySearchResults(library, libraryViewModel, state.playbackCommandPending || !state.playback.isConnected,
                                        dispatchLibraryPlay, currentTrackKey = libraryCurrentTrackKey(state, playlistEntry),
                                        isPlaying = state.playback.isPlaying, onDetail = { track -> if (exactPage?.visibleNow == true) {
                                            libraryViewModel.openDetail(track)
                                            if (libraryViewModel.uiState.value.screen == LibraryScreen.DETAIL) viewModel.showPage(ProbePage.LIBRARY)
                                        } }, onSources = { if (exactPage?.visibleNow == true) {
                                            onlineViewModel.editSharedSearch("")
                                            libraryViewModel.show(LibraryScreen.SOURCES)
                                            viewModel.showPage(ProbePage.LIBRARY)
                                        } })
                                }
                            }
                            ProbePage.ONLINE -> onlineContent(online, onlineViewModel, visiblePage, visibleKeys = visibleKeys,
                                onMetingSettings = { viewModel.showPage(ProbePage.METING) })
                            ProbePage.METING -> item(key = "meting:settings", contentType = WatchStaticListItem) {
                                WatchMetingSettings(meting, visiblePage, metingSettingsViewModel, onBack = back, hostOwnsHeader = true)
                            }
                            ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP -> item(key = "local-metadata:lookup", contentType = WatchStaticListItem) {
                                WatchLocalMetadataLookup(metadataLookup, app.themeBitmaps, visiblePage,
                                    metadataLookupViewModel::setEnabled, metadataLookupViewModel::setTitle, metadataLookupViewModel::setArtist,
                                    metadataLookupViewModel::setSendTitle, metadataLookupViewModel::setSendArtist,
                                    metadataLookupViewModel::search, metadataLookupViewModel::more, metadataLookupViewModel::preview,
                                    metadataLookupViewModel::previewPage, metadataLookupViewModel::confirm,
                                    metadataLookupViewModel::cancelPreview, metadataLookupViewModel::clear, metadataLookupViewModel::retry, back)
                            }
                            ProbePage.MEDIA -> mediaContent(state, viewModel, openMedia, openSettings)
                            ProbePage.TREE -> treeContent(state, viewModel, openTree)
                            ProbePage.INPUT -> item(contentType = WatchStaticListItem) { InputCheck() }
                            ProbePage.PLAYBACK_ACTIONS -> Unit // The dedicated page presents a new selection before ordinary actions.
                            ProbePage.PLAYBACK_DETAILS -> item(key = "playback:details", contentType = WatchStaticListItem) {
                                PlaybackDetails(state, playbackMetadataLabels(state, playlistEntry), playlistEntry.playingTrack,
                                    viewModel, visiblePage, visibleNow = { exactPage?.visibleNow == true })
                            }
                            ProbePage.PLAYBACK -> Unit // Dedicated viewport above; business actions keep the same owners.
                            ProbePage.LYRICS -> Unit
                            ProbePage.BACKUP -> Unit
                            ProbePage.LYRICS_OPTIONS -> item(contentType = WatchStaticListItem) {
                                ProbeButton(stringResource(R.string.watch_open_menu), onClick = openMenu)
                                var encodingName by rememberSaveable { mutableStateOf(LyricsEncodingChoice.AUTO_BOM_OR_UTF8.name) }
                                val encoding = LyricsEncodingChoice.entries.firstOrNull { it.name == encodingName }
                                    ?: LyricsEncodingChoice.AUTO_BOM_OR_UTF8
                                WatchSystemFontControls {
                                    WatchLyricsOptions(entryState, encoding, visiblePage,
                                        onEncoding = { encodingName = it.name },
                                        onChoose = { purpose, choice ->
                                            if (exactPage?.visibleNow == true) {
                                                lyricsEntryViewModel.requestDocument(purpose, choice)?.let { id ->
                                                    lyricsEntryViewModel.uiState.value.documentRequest?.takeIf {
                                                        it.requestId == id
                                                    }?.let(launchLyricsPicker)
                                                }
                                            }
                                        },
                                        onClear = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.clearAssociation(it) },
                                        onOffset = {
                                            if (exactPage?.visibleNow == true && lyricsEntryViewModel.beginOffset()) {
                                                viewModel.showPage(ProbePage.LYRICS_OFFSET)
                                            }
                                        },
                                        onDisplay = { viewModel.showPage(ProbePage.LYRICS_SETTINGS) },
                                        onFonts = { viewModel.showPage(ProbePage.LYRICS_FONTS) },
                                        onLookup = { if (exactPage?.visibleNow == true) viewModel.showPage(ProbePage.LOCAL_LYRICS_LOOKUP) },
                                        displayPreferences = displaySettings.confirmedPreferences(),
                                        onBack = back)
                                }
                            }
                            ProbePage.LYRICS_ASSOCIATION -> item(contentType = WatchStaticListItem) {
                                WatchSystemFontControls {
                                    WatchLyricsAssociationConfirmation(entryState, visiblePage,
                                        onConfirm = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.confirmAssociation(it) },
                                        onCancel = { id ->
                                            if (exactPage?.visibleNow == true) {
                                                lyricsEntryViewModel.cancelAssociation(id)
                                                viewModel.showPage(ProbePage.LYRICS_OPTIONS)
                                            }
                                        }, preview = { ProbeLyricsExcerpt(entryState) })
                                    if (entryState.associationPreview == null) {
                                        BodyText(stringResource(if (entryState.loading || entryState.saving) R.string.lyrics_settings_working
                                            else if (entryState.notice == io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsEntryNotice.SAVED)
                                                R.string.lyrics_settings_saved else R.string.lyrics_entry_changed))
                                    }
                                }
                            }
                            ProbePage.LYRICS_OFFSET -> item(contentType = WatchStaticListItem) {
                                WatchSystemFontControls {
                                    WatchLyricsOffsetSettings(entryState, visiblePage,
                                        onAdjust = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.adjustOffset(it) },
                                        onZero = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.resetOffset() },
                                        onSave = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.saveOffset() },
                                        onReview = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.reviewOffsetDraft() },
                                        onRetry = { if (exactPage?.visibleNow == true) lyricsEntryViewModel.retry() },
                                        onCancel = back, preview = { ProbeLyricsExcerpt(entryState) })
                                }
                            }
                            ProbePage.LYRICS_SETTINGS -> {
                                watchLyricsDisplaySettings(displayState, displaySettings, visiblePage,
                                    onBegin = { if (exactPage?.visibleNow == true) lyricsDisplayEditor.begin() },
                                    onPreview = {
                                        if (exactPage?.visibleNow == true &&
                                            (lyricsDisplayEditor.state.value.draft != null || lyricsDisplayEditor.begin())) {
                                            lyricsDisplayEditor.preview(it)
                                        }
                                    },
                                    onDefaults = { if (exactPage?.visibleNow == true) lyricsDisplayEditor.previewDefaults() },
                                    onSave = {
                                        if (exactPage != null) lyricsSettingsEvents.launch { lyricsDisplayViewModel.save(exactPage) }
                                    },
                                    onReviewRetry = { if (exactPage?.visibleNow == true) lyricsDisplayEditor.reviewRetry() },
                                    onRetryRead = { if (exactPage?.visibleNow == true) lyricsDisplayEditor.retryRead() },
                                    onCancel = back,
                                    onFonts = { if (exactPage?.visibleNow == true) viewModel.showPage(ProbePage.LYRICS_FONTS) },
                                    preview = { preview -> ProbeLyricsDisplayPreview(lyricsDisplayOptions(preview)) },
                                    hostOwnsHeader = true)
                            }
                            ProbePage.LYRICS_FONTS -> item(contentType = WatchStaticListItem) {
                                if (exactPage != null) ProbeLyricsFontPage(app, exactPage, fontPickerViewModel, launchFontPicker,
                                    onBack = back, hostOwnsHeader = true)
                            }
                            ProbePage.APPEARANCE -> {
                                appearance.receivedTheme?.let { received ->
                                    item(contentType = WatchTextListItem) { BodyText(stringResource(R.string.transfer_received_theme, received.displayName)) }
                                    if (appearance.discardReceivedTheme?.operationId == received.operationId) {
                                        item(contentType = WatchTextListItem) { BodyText(stringResource(R.string.transfer_received_discard_confirm)) }
                                        item {
                                            ProbeButton(stringResource(R.string.transfer_received_discard_yes), enabled = visiblePage && appearance.editable) {
                                                if (exactPage?.visibleNow == true) appearanceViewModel.confirmDiscardReceivedTheme(received.operationId)
                                            }
                                        }
                                        item {
                                            ProbeButton(stringResource(R.string.transfer_received_discard_no), enabled = visiblePage && appearance.editable,
                                                onClick = { appearanceViewModel.cancelDiscardReceivedTheme() })
                                        }
                                    } else {
                                        item {
                                            ProbeButton(stringResource(R.string.transfer_received_preview), enabled = visiblePage && appearance.editable) {
                                                if (exactPage?.visibleNow == true) appearanceViewModel.previewReceivedTheme(received.operationId)
                                            }
                                        }
                                        item {
                                            ProbeButton(stringResource(R.string.transfer_received_discard), enabled = visiblePage && appearance.editable) {
                                                if (exactPage?.visibleNow == true) appearanceViewModel.requestDiscardReceivedTheme(received.operationId)
                                            }
                                        }
                                    }
                                }
                                if (appearanceSection == AppearanceSection.BACKGROUND && shown.languageToken == null && preferences.picker == null) {
                                    watchPreferencesControls(preferences, preferencesViewModel, onCancel = back,
                                        section = PreferencesSection.APPEARANCE,
                                        appearanceProgressPresentedNow = {
                                            visiblePage && exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.APPEARANCE) &&
                                                appearanceSectionName == AppearanceSection.BACKGROUND.name && appearanceLanguagePickerToken == null &&
                                                preferencesViewModel.uiState.value.picker == null && !appearanceViewModel.state.value.busy
                                        })
                                }
                                appearanceRows?.invoke(this)
                            }
                            ProbePage.TRANSFER -> watchTransferContent(transfer, transferViewModel, visiblePage,
                                onAppearance = { openAppearance(AppearanceSection.OVERVIEW) })
                            ProbePage.DEVICE -> item { DeviceDetails() }
                            ProbePage.SETTINGS_BATTERY -> powerRows?.invoke(this)
                            ProbePage.SEEK -> item(contentType = WatchStaticListItem) { SeekControls(state, viewModel) }
                            ProbePage.VOLUME -> item(contentType = WatchStaticListItem) { MediaVolumeControls(viewModel) }
                            ProbePage.OUTPUT -> outputSelectionContent(outputs, viewModel.mediaOutput, visiblePage) { exactPage?.visibleNow == true }
                            ProbePage.SLEEP_TIMER -> item(contentType = WatchStaticListItem) {
                                SleepTimerControls(state, viewModel) { viewModel.showPage(ProbePage.SLEEP_TIMER_NOTIFICATIONS) }
                            }
                            ProbePage.SLEEP_TIMER_NOTIFICATIONS -> sleepSummaryRows?.invoke(this)
                            ProbePage.SETTINGS -> {
                                settingsRootContent(viewModel, visiblePage, { exactPage?.visibleNow == true }, openAppearance,
                                    onAbout = {
                                        directHelpEntry = false
                                        aboutViewModel.show(HelpPage.OVERVIEW)
                                        viewModel.showPage(ProbePage.HELP)
                                    })
                            }
                            ProbePage.SETTINGS_PLAYER -> {
                                probeStaticSettingsRows(page, visiblePage, onNavigate = { destination ->
                                    if (viewModel.canUsePage(page)) viewModel.showPage(destination)
                                }, onAppearance = {})
                            }
                            ProbePage.SETTINGS_AUDIO -> {
                                if (preferences.picker == null) {
                                settingsNavigation("settings:volume", R.string.input_media_volume_title, WatchGlyph.VOLUME,
                                    ProbePage.VOLUME, viewModel, visiblePage, origin = page)
                                settingsNavigation("settings:dsp", R.string.dsp_title, WatchGlyph.SETTINGS,
                                    ProbePage.DSP, viewModel, visiblePage, origin = page)
                                }
                                watchPreferencesControls(preferences, preferencesViewModel, onCancel = back,
                                    section = PreferencesSection.AUDIO)
                            }
                            ProbePage.SETTINGS_PLAYBACK -> {
                                if (preferences.picker == null) {
                                settingsNavigation("settings:queue", R.string.watch_menu_queue_modes, WatchGlyph.QUEUE,
                                    ProbePage.QUEUE, viewModel, visiblePage, origin = page)
                                settingsNavigation("settings:timer", R.string.sleep_timer_title, WatchGlyph.MOON,
                                    ProbePage.SLEEP_TIMER, viewModel, visiblePage, origin = page)
                                }
                                watchPreferencesControls(preferences, preferencesViewModel, onCancel = back,
                                    section = PreferencesSection.PLAYBACK,
                                    onBluetoothLyrics = { if (viewModel.canUsePage(ProbePage.SETTINGS_PLAYBACK)) {
                                        activity.startActivity(Intent(activity, BluetoothLyricsSettingsActivity::class.java))
                                    } })
                            }
                            ProbePage.SETTINGS_CONTROLS -> {
                                watchPreferencesControls(preferences, preferencesViewModel, onCancel = back,
                                    section = PreferencesSection.CONTROLS,
                                    controlsBehaviorEntries = {
                                        watchLyricsKeepBrightContent(appearance,
                                            enabled = visiblePage && !preferences.isSaving && !appearance.busy,
                                            model = appearanceViewModel)
                                    })
                            }
                            ProbePage.SETTINGS_APPEARANCE -> {
                                item(key = "settings:themes-background") {
                                    WatchNavigationRow(stringResource(R.string.watch_settings_themes_background), WatchGlyph.ALBUM,
                                        enabled = visiblePage) {
                                        if (exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.SETTINGS_APPEARANCE)) {
                                            openAppearance(AppearanceSection.THEMES)
                                        }
                                    }
                                }
                                item(key = "settings:player-appearance") {
                                    WatchNavigationRow(stringResource(R.string.watch_settings_player_appearance), WatchGlyph.PLAY,
                                        enabled = visiblePage) {
                                        if (exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.SETTINGS_APPEARANCE)) {
                                            openAppearance(AppearanceSection.BACKGROUND)
                                        }
                                    }
                                }
                            }
                            ProbePage.SETTINGS_LYRICS -> {
                                settingsNavigation("settings:lyrics", R.string.lyrics_settings, WatchGlyph.LYRICS,
                                    ProbePage.LYRICS_SETTINGS, viewModel, visiblePage, origin = page)
                            }
                            ProbePage.SETTINGS_LIBRARY -> {
                                if (preferences.picker == null) {
                                item { WatchNavigationRow(stringResource(R.string.library_sources), WatchGlyph.FOLDER,
                                    enabled = visiblePage, onClick = {
                                        if (viewModel.canUsePage(ProbePage.SETTINGS_LIBRARY)) openLibrarySources()
                                    }) }
                                item { WatchNavigationRow(stringResource(R.string.library_history), WatchGlyph.TIMER, enabled = visiblePage) {
                                    if (viewModel.canUsePage(ProbePage.SETTINGS_LIBRARY)) {
                                        libraryViewModel.show(LibraryScreen.HISTORY); viewModel.showPage(ProbePage.LIBRARY)
                                    }
                                } }
                                item { WatchNavigationRow(stringResource(R.string.library_statistics), WatchGlyph.INFO, enabled = visiblePage) {
                                    if (viewModel.canUsePage(ProbePage.SETTINGS_LIBRARY)) {
                                        libraryViewModel.show(LibraryScreen.STATISTICS); viewModel.showPage(ProbePage.LIBRARY)
                                    }
                                } }
                                settingsNavigation("settings:exchange", R.string.watch_settings_exchange, WatchGlyph.QUEUE,
                                    ProbePage.PLAYLISTS, viewModel, visiblePage, origin = page)
                                settingsNavigation("settings:transfer", R.string.transfer_title, WatchGlyph.TRANSFER,
                                    ProbePage.TRANSFER, viewModel, visiblePage, origin = page)
                                settingsNavigation("settings:meting", R.string.online_meting, WatchGlyph.MUSIC,
                                    ProbePage.METING, viewModel, visiblePage, origin = page)
                                }
                                watchPreferencesControls(preferences, preferencesViewModel, onCancel = back,
                                    section = PreferencesSection.LIBRARY)
                                if (preferences.picker == null) artworkSettings?.let {
                                    libraryArtworkSettingsContent(it)
                                }
                                sourcesSettingsContent(sources, sourcesViewModel)
                            }
                            ProbePage.SETTINGS_WATCH -> {
                                watchPreferencesControls(preferences, preferencesViewModel, onCancel = back,
                                    section = PreferencesSection.GENERAL)
                                if (preferences.picker == null) {
                                watchGeneralSettingsContent(appearance, appearanceViewModel, visiblePage)
                                deviceChecksContent(state, viewModel, openDocument, openTree, openMedia, openSettings,
                                    visiblePage, { exactPage?.visibleNow == true })
                                }
                            }
                            ProbePage.SETTINGS_DATA -> {
                                storage?.let { storageControlsContent(it) }
                                settingsNavigation("settings:backup", R.string.backup_ui_title, WatchGlyph.BACKUP,
                                    ProbePage.BACKUP, viewModel, visiblePage, origin = page)
                                item(key = "settings:about") {
                                    WatchNavigationRow(stringResource(R.string.help_core), WatchGlyph.HELP, enabled = visiblePage) {
                                        if (exactPage?.visibleNow == true && viewModel.canUsePage(page)) {
                                            directHelpEntry = true
                                            aboutViewModel.show(HelpPage.CORE_HELP)
                                            viewModel.showPage(ProbePage.HELP)
                                        }
                                    }
                                }
                                watchPreferencesResetControls(preferences, preferencesViewModel)
                            }
                            ProbePage.DSP -> item(key = "dsp:settings", contentType = WatchStaticListItem) {
                                WatchDspSettings(dsp, dspActual, dspViewModel, visiblePage, fontText = dspFontText,
                                    onBack = back, hostOwnsHeader = true)
                            }
                            ProbePage.QUEUE -> queueContent(
                                state = queue,
                                currentEntryId = state.playback.mediaId,
                                playbackCommandPending = state.playbackCommandPending || !state.playback.isConnected,
                                onSelect = viewModel::selectQueueEntry,
                                model = queueViewModel,
                                onMutation = { request ->
                                    viewModel.editQueue(request) { queueViewModel.finishEdit(request.operationId) }
                                },
                                isPlaying = state.playback.isPlaying,
                                artworkPath = preferences.effective.artworkReadPath,
                                modeFeedbackInToast = true,
                            )
                            ProbePage.LIBRARY -> libraryContent(library, libraryViewModel, sources, sourcesViewModel,
                                state.playbackCommandPending || !state.playback.isConnected,
                                dispatchLibraryPlay, viewModel::playSourcePreview,
                                sourceLaunchers.chooseFile, sourceLaunchers.chooseTree, sourceLaunchers.addMedia,
                                listening, listeningViewModel, openSettings, playlistEntry, playlistEntryViewModel, openPlaylists,
                                onAddToPlaylist = { view, track, label -> playlistEntryViewModel.addFromLibrary(view, track, label, showAddTargets) },
                                onSourceHelp = {
                                    if (exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.LIBRARY)) {
                                        directHelpEntry = true
                                        aboutViewModel.show(HelpPage.CORE_HELP)
                                        viewModel.showPage(ProbePage.HELP)
                                    }
                                },
                                onSourceTransfer = { viewModel.showPage(ProbePage.TRANSFER) },
                                currentTrackKey = libraryCurrentTrackKey(state, playlistEntry), isPlaying = state.playback.isPlaying,
                                fileOperations = visibleFileManagement, fileOperationsModel = fileOperationsViewModel,
                                trackLyricsSummary = libraryLyricsText,
                                trackLyricsTitle = libraryLyricsTitle,
                                trackLyricsLoading = libraryLyrics.busy,
                                onTrackLyrics = { track -> if (exactPage?.visibleNow == true) {
                                    libraryTrackLyricsViewModel.begin(track)
                                    libraryViewModel.openDetailLyrics(track.trackKey)
                                } },
                                trackLyricsContent = {
                                    libraryTrackLyricsContent(libraryLyrics, libraryTrackLyricsViewModel,
                                        onChoose = { if (exactPage?.visibleNow == true) activity.launchLibraryLyrics(it) },
                                        onExport = { if (exactPage?.visibleNow == true) activity.launchLibraryLyrics(it) })
                                },
                                trackLyricsOffset = { LibraryTrackLyricsOffsetControls(libraryLyrics, libraryTrackLyricsViewModel) },
                                trackPlaylists = trackPlaylists, trackPlaylistsModel = libraryTrackPlaylistsViewModel,
                                managementExpanded = libraryManagementExpanded, managementVisible = libraryManagementVisible,
                                onManagementToggle = { if (exactPage?.visibleNow == true) libraryManagementExpanded = !libraryManagementExpanded },
                                onOnline = {
                                    if (exactPage?.visibleNow == true && viewModel.canUsePage(ProbePage.LIBRARY)) {
                                        if (onlineViewModel.prepareListenNow()) viewModel.showPage(ProbePage.ONLINE)
                                    }
                                }, hostOwnsHeader = true, sourcePlaybackStatus = {
                                    if (statusWithinSources && hasOperationStatus) sourcePlaybackStatus(state,
                                        onCancel = viewModel::cancelFileRead, onRetryQueue = viewModel::retryQueueRestore)
                                })
                            ProbePage.PLAYLISTS -> {
                                if (playlistEntry.screen != PlaylistPickerScreen.NONE) {
                                    playlistPickerContent(playlistEntry, playlistEntryViewModel, openLibrarySources,
                                        onReauthorize = { source ->
                                            sourcesViewModel.beginReauthorization(source)
                                            viewModel.showPage(ProbePage.LIBRARY)
                                            libraryViewModel.show(LibraryScreen.SOURCES)
                                        })
                                } else {
                                    if (folderMaintenanceIssue != null) {
                                        item(key = "playlists:folder-maintenance") {
                                            BodyText(stringResource(R.string.playlist_folder_maintenance_pending))
                                        }
                                    }
                                    item(key = "playlists:entry-status") { PlaylistEntryStatus(playlistEntry, playlistEntryViewModel) }
                                    val binding = playlistEntry.queue
                                    val mode = playlistEntry.mode
                                    if (binding == null || mode == null) {
                                        item { BodyText(stringResource(R.string.playlist_entry_queue_waiting)) }
                                    }
                                    playlistsContent(playlists, playlistsViewModel, binding, mode,
                                        state.playbackCommandPending || !state.playback.isConnected,
                                        onPlay = { command -> viewModel.playPlaylistView(command) { issue ->
                                            playlistsViewModel.acknowledgePlay(command.operationId, issue)
                                        } }, onChooseFolder = playlistEntryViewModel::chooseFolder,
                                        onChooseImport = playlistEntryViewModel::chooseImport,
                                        onChooseExport = playlistEntryViewModel::chooseExport,
                                        onRecover = playlistEntryViewModel::recover,
                                        onAddToPlaylist = playlistEntryViewModel::addFromMember, showHeading = false)
                                }
                            }
                        }
                    }
                }
                if (page in setOf(ProbePage.QUEUE, ProbePage.PLAYLISTS, ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH) ||
                    page == ProbePage.LIBRARY || page == ProbePage.HELP || page == ProbePage.APPEARANCE ||
                    page.isPreferencesEditorPage()) ProbePaneTransition(pane, visiblePage,
                    contentKey = { if (page == ProbePage.QUEUE &&
                        (it.queue.editor == null || it.queue.editor.action == QueueEditAction.CHOOSE_ENTRY)) "queue:rows"
                        else it.backPreviewPane?.key ?: it.key }, isReturning = { from, to -> to.depth < from.depth ||
                        activity.isPaneReturning(page, from.backPreviewPane, to.backPreviewPane) },
                    skipTransition = { from, to -> activity.completedPaneReturn(page, from.backPreviewPane, to.backPreviewPane) },
                    onSettled = {
                        backingPaneSettled = it
                        activity.paneNavigationSettled(page, pane.backPreviewPane, it)
                    }) { shown, paneActive ->
                    val paneContent: @Composable () -> Unit = { listContent(shown, paneActive) }
                    if (page == ProbePage.QUEUE) {
                        val editor = shown.queue.editor
                        val lane = if (editor == null || editor.action == QueueEditAction.CHOOSE_ENTRY) "rows"
                            else activity.capturedPaneSaveableKey(shown.backPreviewPane,
                                "editor:${editor.action}:${editor.entry?.queueEntryId}")
                        queuePanels.SaveableStateProvider(lane, paneContent)
                    } else if (page == ProbePage.PLAYLISTS) {
                        val entry = shown.playlistEntry
                        val lists = shown.playlists
                        val lane = activity.capturedPaneSaveableKey(shown.backPreviewPane,
                            ("${entry.screen}:${entry.folder?.sourceId}:${entry.folder?.nodeId}:${entry.referenceHistoryPlaylistId}:" +
                            "${entry.recovery?.view?.snapshot?.playlistId}:${entry.recovery?.member?.memberId}:" +
                            "${lists.screen}:${lists.playlistId}:${lists.selected?.member?.memberId}:" +
                            "${lists.nameDraft?.purpose}:${lists.nameDraft?.playlistId}:${lists.folderDraft?.purpose}:" +
                            "${lists.addDraft?.target?.playlistId}"))
                        playlistPanels.SaveableStateProvider(lane, paneContent)
                    } else if (page in setOf(ProbePage.ONLINE, ProbePage.LISTEN_NOW, ProbePage.SEARCH)) {
                        val state = shown.online
                        val lane = activity.capturedPaneSaveableKey(shown.backPreviewPane,
                            "online:${state.screen}:${state.kind}:${state.searchDraft}:${state.selected?.id}:${state.snapshot?.id}")
                        onlinePanels.SaveableStateProvider(lane, paneContent)
                    } else if (page == ProbePage.LIBRARY) {
                    val library = shown.library
                    // 鲜读完成前不领取旧分组的滚动槽，避免临时空列表把保存锚点钳到顶部。
                    val groupWaiting = library.isGroupBrowse && (library.page == null ||
                        (library.screen in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS) || library.isArtistGroup) &&
                            library.groupPage == null || library.browseWindowIdentity == null)
                    val richSlot = shown.librarySlot.startsWith("DETAIL:") || shown.librarySlot.startsWith("SINGLE:") ||
                        shown.librarySlot.startsWith("GROUP:")
                    val slot = if (richSlot) shown.librarySlot else activity.capturedPaneSaveableKey(shown.backPreviewPane, shown.librarySlot)
                    if (groupWaiting) paneContent() else libraryPanels.SaveableStateProvider(slot, paneContent)
                    } else if (page.isPreferencesEditorPage()) {
                        preferencesPanels.SaveableStateProvider(activity.capturedPaneSaveableKey(shown.backPreviewPane,
                            shown.preferences.picker?.kind?.name ?: "root"), paneContent)
                    } else if (page == ProbePage.APPEARANCE) {
                        appearancePanels.SaveableStateProvider(activity.capturedPaneSaveableKey(shown.backPreviewPane,
                            if (shown.languageToken == null) "root:${shown.appearanceSection.name}" else "language:${shown.appearanceSection.name}"), paneContent)
                    } else paneContent()
                } else listContent(pane, true)
            }
            }
            }
            }
            CompositionLocalProvider(LocalProbePageDrawing provides (presented && page == state.page),
                LocalWatchPlaybackVisualMemory provides playbackVisualMemory.takeIf { page == ProbePage.PLAYBACK }) {
                if (page in setOf(ProbePage.LYRICS, ProbePage.LYRICS_FONTS, ProbePage.APPEARANCE)) renderContent()
                else ProbeThemeUiFonts(app, exactPage, appearance.theme,
                    probePageVisibleText(page, state, library, queue, playlists, playlistEntry, visibleKeys,
                        online = online, meting = meting, about = about, dspText = dspText, listening = listening,
                        libraryBatch = visibleFileManagement?.batch,
                        batchFileItems = visibleFileManagement?.items.orEmpty()) + listOfNotNull(toast.message?.text.takeIf { visiblePage }),
                    textIssue = dspText.issue, onRetireText = retireDspText) {
                    val targetFonts = LocalWatchThemeFonts.current
                    val targetColors = LocalWatchThemeColors.current
                    val preparedFactory = remember(page, selection, backingContext, backingGraphics, targetFonts, targetColors) {
                        { geometry: WatchEdgeBackGeometry ->
                            val currentScope = activity.currentEdgeBackDrawingScope()
                            val target = viewModel.staticBackParent(page)
                            val prefs = preferencesViewModel.uiState.value
                            val anchor = target?.let(backAnchors::read)
                            val options = appearance.appearance.effective
                            // Rich/custom targets and software sampling need their own drawing resource hand-off.
                            val staticResources = appearance.theme.effectiveManifest.fonts.isEmpty() &&
                                appearance.theme.effectiveManifest.icons.isEmpty() &&
                                (!options.dynamicBlurEnabled || powerSnapshot.powerSaveMode == true ||
                                    io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropFailure.disabled ||
                                    android.os.Build.VERSION.SDK_INT < 28)
                            if (!ProbeStaticBackScene.canPrepare || target == null || anchor == null || currentScope == null || selection == null ||
                                !selection.selectedNow(page) || currentScope.route != page ||
                                !currentNavigationSettled || !currentBackingPaneSettled || prefs.picker != null ||
                                prefs.isSaving || viewModel.uiState.value.hasStaticBackOperationStatus() || !staticResources || currentBackingContext !== backingContext) null
                            else ProbeStaticBackScene(currentScope, selection, geometry,
                                ProbeStaticBackValues(target, anchor, screenShape, physicalCircle, fullWindowCircle,
                                    targetFonts, targetColors, options, powerSnapshot), backingGraphics,
                                backingGraphics.createGraphicsLayer(),
                                activity::currentEdgeBackDrawingScope, stillTarget = {
                                currentBackingContext === backingContext && currentNavigationSettled &&
                                    currentBackingPaneSettled && !viewModel.uiState.value.hasStaticBackOperationStatus() && viewModel.staticBackParent(page) == target &&
                                    preferencesViewModel.uiState.value.let {
                                        it.picker == null && !it.isSaving && it.baseRevision == prefs.baseRevision && it.draft == prefs.draft
                                    }
                            }, stillContext = {
                                currentBackingContext === backingContext && !viewModel.uiState.value.hasStaticBackOperationStatus()
                            })
                        }
                    }
                    SideEffect { if (visiblePage && exactPage?.visibleNow == true) backFactory = preparedFactory }
                    DisposableEffect(preparedFactory) {
                        onDispose { if (backFactory === preparedFactory) backFactory = null }
                    }
                    renderContent()
                }
            }
        }
    }
    val edgeSettlementScope = rememberCoroutineScope()
    val previewFonts = LocalWatchThemeFonts.current
    val previewColors = LocalWatchThemeColors.current
    val bitmapBackFactory: (WatchEdgeBackGeometry) -> ProbeStaticBackScene? = { geometry ->
        val frame = activity.currentBackPreview(directHelpEntry)
        val scope = activity.currentEdgeBackDrawingScope()
        val selected = exactSelection
        if (frame == null || scope == null || selected == null || !selected.selectedNow(state.page) ||
            !currentNavigationSettled || !activity.isCurrentPaneSettled(state.page) ||
            frame.viewportWidth.toDouble() != geometry.widthPx || frame.viewportHeight.toDouble() != geometry.heightPx ||
            currentBackingContext !== backingContext || currentPreviewContext !== previewContext ||
            !activity.hasBackPreviewContext(previewContext)) null
        else ProbeStaticBackScene(scope, selected, geometry,
            ProbeStaticBackValues(frame.parent,
                frame.anchor ?: io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor(false, 0, 0,
                    geometry.widthPx.toInt(), geometry.heightPx.toInt()),
                screenShape, physicalCircle, fullWindowCircle, previewFonts, previewColors,
                appearance.appearance.effective, powerSnapshot), backingGraphics,
            backingGraphics.createGraphicsLayer(), activity::currentEdgeBackDrawingScope,
            stillTarget = { currentBackingContext === backingContext && currentPreviewContext === previewContext &&
                activity.isCurrentBackPreview(frame) && activity.hasBackPreviewContext(previewContext) },
            stillContext = { currentBackingContext === backingContext && currentPreviewContext === previewContext &&
                activity.hasBackPreviewContext(previewContext) },
            bitmap = frame.bitmap, targetAnchor = frame.anchor, targetPaneKey = frame.parentPane?.key)
    }
    SideEffect { activity.recheckEdgeBack() }
    val edgeCallbacks = WatchEdgeBackCallbacks(
        begin = { exactSelection?.let {
            activity.beginEdgeBack(it, edgeIme.getBottom(edgeDensity) > 0, edgeGeometry, edgeDrawing,
                prepareBack = { geometry -> bitmapBackFactory(geometry) ?: backFactory?.invoke(geometry) }) {
                edgeIme.getBottom(edgeDensity) == 0
            }
        } },
        isCurrent = activity::isCurrentEdgeBack, cancel = activity::cancelEdgeBack, complete = activity::completeEdgeBack,
        drag = activity::moveEdgeBack, settle = { token, navigate, eligible ->
            activity.settleEdgeBack(token, navigate, edgeSettlementScope) {
                eligible() && edgeIme.getBottom(edgeDensity) == 0
            }
        })
    val edgeBackdrop = LocalWatchThemeColors.current.background
    Box(Modifier.fillMaxSize().background(edgeBackdrop).clipToBounds().onGloballyPositioned { coordinates ->
        val size = coordinates.size
        val origin = coordinates.positionInWindow()
        val circle = if (edgeRound) fullWindowCircle?.let {
            WatchEdgeBackCircle((it.centerX - origin.x).toDouble(), (it.centerY - origin.y).toDouble(), it.radius.toDouble())
        } else null
        val nextGeometry = if (size.width <= 0 || size.height <= 0 || edgeRound && circle == null) null else WatchEdgeBackGeometry(
            size.width.toDouble(), size.height.toDouble(), minOf(24.0 * edgeDensity.density, size.width * 0.18), circle)
        activity.onEdgeBackGeometryChanged(nextGeometry)
        edgeGeometry = nextGeometry
    }.then(if (!activity.hasEdgeBackHandoff) Modifier else Modifier
        .onPreviewKeyEvent { true }.pointerInput(activity.currentEdgeBackScene()) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    .changes.forEach { it.consume() }
            }
        })
        .watchEdgeBackInput(!activity.hasEdgeBackHandoff && activity.edgeBackAvailable &&
            !state.page.isPlaybackPager() && edgeIme.getBottom(edgeDensity) == 0,
            edgeEpoch, edgeGeometry, edgeCallbacks)) {
    // 同一静态 sibling 在拖动时位于前页下方，完成后短暂覆盖真实父页，避免图层拆卸和第二次过渡。
    val currentBackScene = activity.currentEdgeBackScene()
    androidx.compose.runtime.LaunchedEffect(currentBackScene, currentBackScene?.completedReturn, presented) {
        val scene = currentBackScene ?: return@LaunchedEffect
        if (scene.completedReturn == null) return@LaunchedEffect
        if (!presented) activity.closeCompletedEdgeBackScene(scene)
        else {
            // 锚点异常也不能无限遮挡输入；最多保留四个实际帧，离窗或变更上下文会更早退休。
            repeat(4) { androidx.compose.runtime.withFrameNanos { } }
            activity.closeCompletedEdgeBackScene(scene, preserveTransition = true)
        }
    }
    currentBackScene?.let { scene ->
        key(scene) {
            Box(Modifier.fillMaxSize().zIndex(if (scene.completedReturn != null) 1f else 0f)) {
                ProbeStaticBackSceneSurface(scene,
                    if (scene.completedReturn != null) 1f else
                        (activity.edgeBackOffsetPx / (edgeGeometry?.widthPx?.toFloat() ?: 1f)).coerceIn(0f, 1f),
                    activity::onEdgeBackSceneLost)
            }
        }
    }
    // The target sibling draws first; the sole live page keeps its existing front graph and retirement.
    Box(Modifier.fillMaxSize().drawWithContent {
        edgeDrawing.draw(this, exactSelection, edgeGeometry, activity.edgeBackInProgress,
            activity.edgeBackOffsetPx, activity::onEdgeBackDrawingLost)
        if (!activity.edgeBackInProgress) activity.onEdgeBackTargetDrawn(state.page, exactSelection)
    }.background(edgeBackdrop)) {
    CompositionLocalProvider(LocalWatchPowerSnapshot provides powerSnapshot, LocalWatchManualPowerMode provides manualPowerMode,
        LocalWatchActionFeedback provides actionFeedback::perform, LocalHapticFeedback provides guardedHapticFeedback,
        LocalWatchEdgeBackDrawing provides edgeDrawing) {
    ProbeNavigationTransition(state.page, presented, returningNavigation,
        completedReturn = activity.completedEdgeBackReturn, onSettled = {
            navigationSettled = it
            activity.onCompletedBackNavigationSettled(state.page, it)
        }) { route, routeActive ->
    CompositionLocalProvider(LocalWatchPlaybackDrawing provides
        (LocalWatchPlaybackDrawing.current || presented && (!routeActive || activity.edgeBackInProgress)),
        io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackVisualMemory provides playbackVisualMemory) {
    if (route.isPlaybackPager()) {
        var queueDrawingRead by remember(queueViewModel) { mutableStateOf<AutoCloseable?>(null) }
        DisposableEffect(queueViewModel) {
            onDispose { queueDrawingRead?.close(); queueDrawingRead = null }
        }
        SideEffect {
            if (routeActive) playbackVisualMemory.settle(route) else playbackVisualMemory.beginMotion()
        }
        PlaybackBackgroundSurface(playbackBackgroundViewModel, appearance.theme, visualBackground,
            appearance.customImageKey(useDraft = false), playlistEntry.playingTrack,
            preferences.effective.artworkReadPath, library.artworkRevision, playbackBackgroundPage, physicalCircle,
            visualMemory = playbackVisualMemory, directMetadata = playlistEntry.directMetadata,
            coverSourceFailed = playlistEntry.playingTrack == null && playlistEntry.directMetadata == null &&
                (playlistEntry.queueIssue != null && playlistEntry.queueIssue != PlaylistUiIssue.BUSY ||
                    playlistEntry.favoriteIssue != null && playlistEntry.favoriteIssue != PlaylistUiIssue.BUSY ||
                    !state.playback.hasMedia)) {
        val lyricsDimAllowed = remember(appearance.theme.effectiveManifest.palette) {
            readingMaskForPalette(appearance.theme.effectiveManifest.palette) != null
        }
        WatchPlaybackPages(route, !state.playbackCommandPending && !inputBusy && queue.editor == null,
            onPage = { page -> if (page != state.page) {
                actionFeedback.perform(WatchActionFeedbackKind.TICK)
                viewModel.showPage(page)
            } }, presented = presented,
            selected = routeActive,
            queueAfterLyrics = appearance.appearance.effective.queueAfterLyrics,
            onQueueDrawing = { drawing ->
                if (drawing) {
                    if (queueDrawingRead == null) queueDrawingRead = queueViewModel.acquireDrawingRead()
                } else {
                    queueDrawingRead?.close()
                    queueDrawingRead = null
                }
            },
            presentationOwner = pageRuntime, bindPresentation = pageRuntime::bindSelection,
            onPresentationBound = { exactSelection = it },
            onPresentationRetired = { retired -> if (exactSelection === retired) exactSelection = null },
            isExternalMotion = { activity.edgeBackInProgress },
            onMotionStarted = playbackVisualMemory::beginMotion,
            onMotionSettled = playbackVisualMemory::settle) { page, active ->
            Box(Modifier.fillMaxSize().drawWithContent {
                if (routeActive && page == state.page) edgeDrawing.notePlaybackProviderForRecording(playbackVisualMemory)
                drawContent()
            }.watchEdgeBackInput(
                enabled = routeActive && page == state.page && activity.edgeBackAvailable && edgeIme.getBottom(edgeDensity) == 0,
                epoch = edgeEpoch, geometry = edgeGeometry, callbacks = edgeCallbacks,
                mode = WatchEdgeBackInputMode.PAGER_CONTENT)) {
                if (page == ProbePage.LYRICS && lyricsDimAllowed) Box(Modifier.matchParentSize()
                    .background(Color.Black.copy(alpha = 0.34f)).clearAndSetSemantics { })
                CompositionLocalProvider(io.github.onlinemo.meloxwatch.ui.watch.LocalWatchGlassDim provides
                    if (page == ProbePage.LYRICS && lyricsDimAllowed) 0.34f else 0f) {
                    renderPage(page, active, exactSelection)
                }
            }
        }
        }
    } else {
        val singleSelection = rememberProbeSingleSelection(pageRuntime, route, presented && routeActive, isMoving = { activity.edgeBackInProgress })
        SideEffect { if (routeActive) exactSelection = singleSelection }
        renderPage(route, presented && routeActive && !activity.edgeBackInProgress, singleSelection)
    }
    }
    }
    }
    }
    SideEffect { activity.idleViewport.sceneChanged(activity.currentIdleScene()) }
    WatchIdleSurface(idleDisplayState, hardwarePresented, activity.idleViewport, activity.currentIdleScene())
    }
}

@Composable
internal fun ProbePageContent(
    screenShape: ScreenShape,
    resetScroll: Pair<String?, Long>?,
    visible: Boolean,
    ownerKey: Any?,
    physicalCircle: BackgroundRoundClip?,
    revealFirstItemId: String? = null,
    watchListState: io.github.onlinemo.meloxwatch.ui.watch.WatchListState? = null,
    onInputFocus: (Boolean, Boolean) -> Unit = { _, _ -> },
    onVisibleKeys: ((List<Any>) -> Unit)? = null,
    onVisibleAnchor: ((io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor?) -> Unit)? = null,
    compactRows: Boolean = false,
    allowTransform: Boolean = true,
    transparent: Boolean = false,
    headerTitle: String? = null,
    showHeaderTitle: Boolean = true,
    headerLeftLabel: String = "",
    headerLeftGlyph: WatchGlyph = WatchGlyph.BACK,
    onHeaderLeft: (() -> Unit)? = null,
    headerRightLabel: String? = null,
    headerRightGlyph: WatchGlyph = WatchGlyph.VOLUME,
    headerRightEnabled: Boolean = true,
    headerRightIconColor: Color? = null,
    onHeaderRight: (() -> Unit)? = null,
    headerMayUse: () -> Boolean = { visible },
    onDrawn: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val listState = watchListState ?: io.github.onlinemo.meloxwatch.ui.watch.rememberWatchListState()
    var appliedScrollSource by rememberSaveable { mutableStateOf(resetScroll?.first) }
    var appliedScrollPage by rememberSaveable { mutableStateOf(resetScroll?.second) }
    var revealedFirstItemId by rememberSaveable { mutableStateOf<String?>(null) }
    if (!visible && !LocalWatchPlaybackDrawing.current && !LocalProbePageDrawing.current) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics { })
        return
    }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val appearance = LocalWatchAppearance.current
    val fullWindowSize = LocalWindowInfo.current.containerSize
    val fullWindowHeight = with(density) { (physicalCircle?.let { it.radius * 2f }
        ?: fullWindowSize.height.toFloat()).toDp() }
    LaunchedEffect(onVisibleKeys, resetScroll, visible) {
        if (visible && onVisibleKeys != null) snapshotFlow { listState.visibleKeys }
            .distinctUntilChanged().collect(onVisibleKeys)
    }
    // Only the actual requesting root can accept the primitive or retire its observer.
    if (visible && onVisibleAnchor != null) LaunchedEffect(listState, ownerKey, onVisibleAnchor) {
        try { snapshotFlow { listState.visibleAnchor() }.distinctUntilChanged().collect(onVisibleAnchor) }
        finally { onVisibleAnchor(null) }
    }
    // A moving pane can retire its viewport before an explicit reveal completes; consumed selections stop observing it.
    val revealLayoutEpoch = if (visible && revealFirstItemId != null && revealFirstItemId != revealedFirstItemId)
        listState.layoutBindingEpoch else null
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().drawWithContent { drawContent(); if (visible) onDrawn?.invoke() }
            .then(if (transparent) Modifier else Modifier.background(Background))
            .safeDrawingPadding().imePadding(),
    ) {
        val isRound = when (screenShape) {
            ScreenShape.AUTO -> configuration.isScreenRound
            ScreenShape.ROUND -> true
            ScreenShape.RECTANGULAR -> false
        }
        // 手动矩形布局不能关闭真实圆屏的边界避让。
        val protectsRoundBounds = isRound || configuration.isScreenRound
        val fixedHeader = headerTitle != null && onHeaderLeft != null && supportsWatchReferenceHeader(
            maxWidth.value, maxHeight.value, protectsRoundBounds, density.fontScale,
            with(density) { fullWindowSize.width.toDp().value }, with(density) { fullWindowSize.height.toDp().value })
        val firstContentIndex = if (!fixedHeader && headerTitle != null && onHeaderLeft != null) 1 else 0
        LaunchedEffect(resetScroll, revealFirstItemId, visible, revealLayoutEpoch, firstContentIndex) {
            val resetChanged = resetScroll != null &&
                (appliedScrollSource != resetScroll.first || appliedScrollPage != resetScroll.second)
            val firstItemChanged = revealFirstItemId != null && revealFirstItemId != revealedFirstItemId
            if (visible && (resetChanged || firstItemChanged)) {
                val requestLayoutEpoch = listState.layoutBindingEpoch
                try {
                    // A scrolling header precedes the first action on constrained windows.
                    listState.scrollToItem(if (firstItemChanged) firstContentIndex else 0)
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    // An input interruption on the same viewport wins; it must not replay after a later layout change.
                    if (firstItemChanged && listState.layoutBindingEpoch === requestLayoutEpoch) {
                        revealedFirstItemId = revealFirstItemId
                        if (resetChanged) {
                            appliedScrollSource = resetScroll?.first
                            appliedScrollPage = resetScroll?.second
                        }
                    }
                    throw cancelled
                }
                if (resetChanged) {
                    appliedScrollSource = resetScroll?.first
                    appliedScrollPage = resetScroll?.second
                }
                // Reading and grant refreshes may temporarily remove the row; only a new ready selection reveals it again.
                if (firstItemChanged) revealedFirstItemId = revealFirstItemId
            }
        }
        val baseWidth = if (fixedHeader) maxWidth - watchSpacing(if (protectsRoundBounds) 44.dp else 4.dp)
            else if (protectsRoundBounds) maxWidth * 0.78f else maxWidth - watchSpacing(24.dp)
        val requestedWidth = baseWidth - appearance.horizontalMarginDp.dp * 2
        val minimumWidth = minOf(48.dp, maxWidth)
        val contentWidth = requestedWidth.coerceIn(minimumWidth, maxWidth)
        // 键盘只收缩可见滚动区域；顶部圆边避让仍以完整窗口计算。
        val roundInset = maxOf(fullWindowHeight, maxHeight) * 0.22f
        val verticalInset = (if (fixedHeader) {
            if (protectsRoundBounds) maxWidth * 0.1575f + watchSpacing(37.dp) else watchSpacing(60.dp)
        } else if (protectsRoundBounds) roundInset else watchSpacing(12.dp)) + appearance.verticalMarginDp.dp
        val footerInset = if (!fixedHeader) verticalInset + watchSpacing(12.dp)
            else watchSpacing(if (protectsRoundBounds) 72.dp else 30.dp) + appearance.verticalMarginDp.dp
        // Row types protect complex controls; the explicit switch changes only the transform engine.
        val transformRows = allowTransform && fixedHeader && protectsRoundBounds
        val headerBackdrop = rememberWatchHeaderBackdrop(verticalInset, listState, fixedHeader && !transparent && visible)
        androidx.compose.runtime.CompositionLocalProvider(
            io.github.onlinemo.meloxwatch.ui.watch.LocalWatchListRound provides protectsRoundBounds,
            LocalWatchPlaybackDrawing provides
                (LocalWatchPlaybackDrawing.current || !visible && LocalProbePageDrawing.current)) {
            WatchHeaderBackdropSource(headerBackdrop) {
                io.github.onlinemo.meloxwatch.ui.watch.WatchTransformingList(
                    modifier = Modifier.width(contentWidth).height(maxHeight).align(Alignment.TopCenter).watchIdleBodyDraw(visible),
                    state = listState, allowTransform = transformRows, visible = visible, ownerKey = ownerKey,
                    captureAnchor = visible && onVisibleAnchor != null,
                    onInputFocus = onInputFocus, isPresentedNow = headerMayUse,
                    contentPadding = PaddingValues(top = verticalInset, bottom = footerInset),
                    verticalArrangement = Arrangement.spacedBy(watchSpacing(if (transformRows || compactRows) 4.dp else 10.dp)),
                ) {
                    if (!fixedHeader && headerTitle != null && onHeaderLeft != null) item(key = "page:scrolling-header") {
                        val topLabel = stringResource(R.string.watch_scroll_to_top)
                        WatchScrollingHeader(headerTitle.takeIf { showHeaderTitle }, headerLeftLabel, headerLeftGlyph,
                            onLeft = { if (headerMayUse()) onHeaderLeft() }, clockDescription = { "$it, $topLabel" },
                            onScrollToTop = { if (headerMayUse()) listState.requestScrollToItem(0) })
                        if (headerRightLabel != null && onHeaderRight != null) WatchActionRow(headerRightLabel,
                            enabled = headerRightEnabled, onClick = { if (headerMayUse()) onHeaderRight() })
                    }
                    content()
                }
            }
        }
        if (fixedHeader) {
            if (!transparent) WatchPageTopFade(verticalInset, headerBackdrop)
            val topLabel = stringResource(R.string.watch_scroll_to_top)
            WatchReferenceHeader(headerTitle.takeIf { showHeaderTitle }, protectsRoundBounds, visible, headerLeftLabel,
                leftGlyph = headerLeftGlyph, onLeft = { if (headerMayUse()) onHeaderLeft() },
                clockDescription = { "$it, $topLabel" },
                onScrollToTop = { if (headerMayUse()) listState.requestScrollToItem(0) },
                rightLabel = headerRightLabel, rightGlyph = headerRightGlyph, rightEnabled = headerRightEnabled,
                rightIconColor = headerRightIconColor,
                onRight = onHeaderRight?.let { action -> { if (headerMayUse()) action() } })
        }
    }
}

@Composable
private fun queueHeaderDescription(snapshot: QueueSnapshot?): String {
    val mode = snapshot?.mode ?: return stringResource(R.string.library_unknown)
    return stringResource(R.string.queue_mode_summary,
        stringResource(if (mode.shuffle) R.string.queue_order_shuffle else R.string.queue_order_sequence),
        stringResource(R.string.queue_repeat, stringResource(when (mode.repeat) {
            QueueRepeatMode.SINGLE -> R.string.queue_repeat_single
            QueueRepeatMode.LIST -> R.string.queue_repeat_list
            QueueRepeatMode.OFF -> R.string.queue_repeat_off
        })))
}

private fun LazyListScope.homeSection(key: String, title: Int) {
    item(key = key, contentType = WatchTextListItem) {
        WatchSectionTitle(stringResource(title))
    }
}

private fun LazyListScope.settingsNavigation(key: String, title: Int, glyph: WatchGlyph, destination: ProbePage,
    model: ProbeViewModel, visible: Boolean, origin: ProbePage, detail: Int? = null) {
    // 来源由父组合已有的页面订阅确定；迟到点击仍校验该来源，不能借新页面导航。
    item(key = key) {
        WatchNavigationRow(stringResource(title), glyph, enabled = visible, detail = detail?.let { stringResource(it) }) {
            if (model.canUsePage(origin)) model.showPage(destination)
        }
    }
}

private fun LazyListScope.settingsRootContent(model: ProbeViewModel, visible: Boolean, visibleNow: () -> Boolean,
    openAppearance: (AppearanceSection) -> Unit, onAbout: () -> Unit) {
    probeStaticSettingsRows(ProbePage.SETTINGS, visible && visibleNow(), onNavigate = { destination ->
        if (visibleNow() && model.canUsePage(ProbePage.SETTINGS)) {
            if (destination == ProbePage.HELP) onAbout() else model.showPage(destination)
        }
    }, onAppearance = { section ->
        if (visibleNow() && model.canUsePage(ProbePage.SETTINGS)) openAppearance(section)
    })
}

private fun LazyListScope.deviceChecksContent(state: ProbeUiState, model: ProbeViewModel,
    openDocument: () -> Unit, openTree: () -> Unit, openMedia: () -> Unit, openSettings: () -> Unit,
    visible: Boolean, visibleNow: () -> Boolean) {
    item(key = "settings:device-checks") {
        var expanded by rememberSaveable { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(8.dp))) {
            WatchNavigationRow(stringResource(R.string.watch_device_checks), WatchGlyph.INFO, enabled = visible) {
                if (visibleNow()) expanded = !expanded
            }
            if (expanded) {
                BodyText(stringResource(R.string.probe_intro))
                ProbeButton(stringResource(R.string.probe_open_audio), !state.isReading) { if (visibleNow()) openDocument() }
                if (!state.hasDocumentPicker) BodyText(stringResource(R.string.probe_no_document_picker))
                ProbeButton(stringResource(R.string.probe_open_media), !state.isReading) { if (visibleNow()) openMedia() }
                BodyText(stringResource(R.string.probe_media_permission_explanation))
                if (state.needsPermissionSettings) ProbeButton(stringResource(R.string.probe_permission_settings)) { if (visibleNow()) openSettings() }
                ProbeButton(stringResource(R.string.probe_open_tree), !state.isReading) { if (visibleNow()) openTree() }
                if (!state.hasTreePicker) BodyText(stringResource(R.string.probe_no_tree_picker))
                ProbeButton(stringResource(R.string.probe_input)) { if (visibleNow()) model.showPage(ProbePage.INPUT) }
                ProbeButton(stringResource(R.string.probe_device)) { if (visibleNow()) model.showPage(ProbePage.DEVICE) }
            }
        }
    }
}

private fun LazyListScope.homeContent(
    state: ProbeUiState,
    viewModel: ProbeViewModel,
    entry: PlaylistEntryUiState,
    entryModel: PlaylistEntryViewModel,
    queue: QueueViewerState,
    queueModel: QueueViewModel,
    onLibrary: () -> Unit,
    onListenNow: () -> Unit,
    onSearch: () -> Unit,
    visible: Boolean,
    visibleNow: () -> Boolean,
) {
    val navigate: (ProbePage) -> Unit = { destination ->
        if (visibleNow()) {
            viewModel.showPage(destination)
        }
    }
    homeSection("menu:group:listen", R.string.watch_menu_listen)
    item(key = "menu:playback:progress") {
        PlaybackProgressControl(state, viewModel, SeekGestureSurface.INDEPENDENT_CONTROLS,
            menuTitle = playbackMetadataLabels(state, entry).title, visibleNow = visibleNow)
    }
    item(key = "menu:playback:favorite") {
        val expectedEntry = state.playback.mediaId
        val playingTrack = entry.playingTrack
        val favoriteKnown = expectedEntry != null && entry.queue?.currentEntryId == expectedEntry &&
            playingTrack != null && entry.favoriteReference?.trackKey == playingTrack.trackKey &&
            entry.favorite != null
        WatchValueActionRow(stringResource(if (entry.favorite == true) R.string.watch_menu_favorited else R.string.watch_menu_favorite),
            if (entry.favorite == true) WatchGlyph.HEART_FILLED else WatchGlyph.HEART,
            enabled = visible && favoriteKnown && !entry.favoritePending, selected = entry.favorite) {
            val current = entryModel.uiState.value
            val currentTrack = current.playingTrack
            if (visibleNow() && viewModel.uiState.value.playback.mediaId == expectedEntry &&
                current.queue?.currentEntryId == expectedEntry && currentTrack != null &&
                current.favoriteReference?.trackKey == currentTrack.trackKey) entryModel.toggleFavorite()
        }
        if (!favoriteKnown) WatchText(stringResource(R.string.watch_menu_favorite_scope))
        if (entry.favoriteIssue != null) PlaylistEntryStatus(entry, entryModel)
    }
    item(key = "menu:playback:shuffle") {
        val mode = queue.snapshot?.mode
        val label = when (mode?.shuffle) {
            true -> R.string.watch_menu_shuffle_off
            false -> R.string.watch_menu_shuffle_on
            null -> R.string.queue_order_shuffle
        }
        WatchValueActionRow(stringResource(label),
            WatchGlyph.SHUFFLE, enabled = visible && queue.canSelect && !queue.editorConflict && !state.playbackCommandPending,
            selected = mode?.shuffle) {
            if (visibleNow()) applyMenuMode(queue.snapshot, queueModel, viewModel) { it.copy(shuffle = !it.shuffle) }
        }
    }
    item(key = "menu:playback:repeat") {
        val mode = queue.snapshot?.mode
        val value = stringResource(when (mode?.repeat) {
            QueueRepeatMode.LIST -> R.string.queue_repeat_list
            QueueRepeatMode.SINGLE -> R.string.queue_repeat_single
            QueueRepeatMode.OFF -> R.string.queue_repeat_off
            null -> R.string.library_unknown
        })
        WatchValueActionRow(stringResource(R.string.watch_menu_repeat),
            if (mode?.repeat == QueueRepeatMode.SINGLE) WatchGlyph.REPEAT_ONE else WatchGlyph.REPEAT, value,
            enabled = visible && queue.canSelect && !queue.editorConflict && !state.playbackCommandPending) {
            if (visibleNow()) applyMenuMode(queue.snapshot, queueModel, viewModel) { current ->
                current.copy(repeat = when (current.repeat) {
                    QueueRepeatMode.OFF -> QueueRepeatMode.LIST
                    QueueRepeatMode.LIST -> QueueRepeatMode.SINGLE
                    QueueRepeatMode.SINGLE -> QueueRepeatMode.OFF
                })
            }
        }
        if (queue.editorConflict) {
            WatchText(stringResource(R.string.queue_edit_conflict), error = true)
            WatchActionRow(stringResource(R.string.queue_reload), !state.playbackCommandPending, onClick = queueModel::retry)
        }
    }
    val showMenuModeStatus = queue.loading || queue.failure != null ||
        (queue.hasLoaded && queue.snapshot == null)
    if (showMenuModeStatus) {
        item(key = "menu:playback:mode-status") {
            if (queue.loading) WatchText(stringResource(R.string.queue_loading))
            queue.failure?.let { failure ->
                WatchText(stringResource(when (failure) {
                    QueueViewerFailure.CONFLICT -> R.string.queue_failure_conflict
                    QueueViewerFailure.STORAGE_FULL -> R.string.queue_failure_storage_full
                    QueueViewerFailure.STORAGE_UNAVAILABLE -> R.string.queue_failure_storage_unavailable
                    QueueViewerFailure.RECOVERY_REQUIRED -> R.string.queue_failure_recovery
                    QueueViewerFailure.READ_FAILED -> R.string.queue_failure_read
                }), error = true)
                WatchActionRow(stringResource(R.string.queue_reload), !state.playbackCommandPending) {
                    if (visibleNow()) queueModel.retry()
                }
            }
            if (queue.hasLoaded && !queue.loading && queue.failure == null && queue.snapshot == null) {
                WatchText(stringResource(R.string.queue_empty))
            }
        }
    }
    item(key = "menu:playback:timer") { MenuSleepTimer(state, viewModel, visible, visibleNow) }
    homeSection("menu:group:discover", R.string.watch_menu_discover)
    item { WatchNavigationRow(stringResource(R.string.watch_listen_now), WatchGlyph.PLAY, enabled = visible) { if (visibleNow()) onListenNow() } }
    item { WatchNavigationRow(stringResource(R.string.library_title), WatchGlyph.LIBRARY, enabled = visible) { if (visibleNow()) onLibrary() } }
    item { WatchNavigationRow(stringResource(R.string.local_radio_title), WatchGlyph.RADIO, enabled = visible) { navigate(ProbePage.RADIO) } }
    item { WatchNavigationRow(stringResource(R.string.library_search), WatchGlyph.SEARCH) { if (visibleNow()) onSearch() } }
    homeSection("menu:group:device", R.string.watch_menu_device)
    item { WatchNavigationRow(stringResource(R.string.output_selection_title), WatchGlyph.OUTPUT) { navigate(ProbePage.OUTPUT) } }
    item { WatchNavigationRow(stringResource(R.string.playback_settings), WatchGlyph.SETTINGS) { navigate(ProbePage.SETTINGS) } }
}

/** One explicit menu intent reuses the queue editor's revision, request ID and service CAS path. */
private fun applyMenuMode(base: QueueSnapshot?, model: QueueViewModel, playback: ProbeViewModel, change: (QueueMode) -> QueueMode) {
    val current = model.uiState.value
    val actual = current.snapshot ?: return
    if (base == null || !current.canSelect || current.editorConflict || !playback.uiState.value.playback.isConnected ||
        playback.uiState.value.playbackCommandPending || actual.currentEntryId != playback.uiState.value.playback.mediaId ||
        actual.generationId != base.generationId || actual.queueRevision != base.queueRevision ||
        actual.currentEntryId != base.currentEntryId) return
    val desired = change(actual.mode)
    model.beginQueueControls()
    model.beginModeEdit()
    model.setShuffle(desired.shuffle)
    model.setRepeat(desired.repeat)
    model.submitEdit { request -> playback.editQueue(request) { model.finishEdit(request.operationId) } }
}

@Composable
private fun MenuSleepTimer(state: ProbeUiState, model: ProbeViewModel, visible: Boolean, visibleNow: () -> Boolean) {
    val timer = state.sleepTimer
    var confirmationMinutes by rememberSaveable { mutableStateOf<Int?>(null) }
    var expectedGeneration by rememberSaveable { mutableStateOf<String?>(null) }
    DisposableEffect(visible) { onDispose { confirmationMinutes = null } }
    BackHandler(enabled = visible && confirmationMinutes != null) {
        if (!state.sleepTimerCommandPending) confirmationMinutes = null
    }
    val remaining = timer?.remainingMinutes(state.sleepTimerElapsedMs) ?: 0
    val value = when {
        timer?.initialized != true -> stringResource(R.string.sleep_timer_loading)
        timer.waitingForTrackEnd -> stringResource(R.string.sleep_timer_waiting_for_end)
        timer.active -> pluralStringResource(R.plurals.sleep_timer_minutes_remaining, remaining, remaining)
        else -> stringResource(R.string.sleep_timer_off)
    }
    val editable = visible && state.playback.isConnected && timer?.initialized == true &&
        !state.sleepTimerCommandPending && (timer.active || timer.issue == null && !timer.conflict)
    val canArm = editable && timer?.issue == null && timer?.conflict == false &&
        timer.persistence != SleepTimerPersistence.SAVING
    WatchValueActionRow(stringResource(R.string.sleep_timer_title), WatchGlyph.MOON, value, enabled = editable) {
        if (visibleNow() && model.uiState.value.sleepTimer?.generationId == timer?.generationId) {
            val next = when {
                timer?.active != true -> 15
                !canArm -> 0
                timer.waitingForTrackEnd -> 0
                remaining <= 15 -> 30
                remaining <= 30 -> 60
                else -> 0
            }
            if (next == 0) model.cancelSleepTimer(timer?.generationId)
            else { confirmationMinutes = next; expectedGeneration = timer?.generationId }
        }
    }
    val current = expectedGeneration == timer?.generationId
    WatchConfirmationPanel(
        title = stringResource(if (timer?.active == true) R.string.sleep_timer_replace_confirm else R.string.sleep_timer_enable_confirm),
        confirmLabel = stringResource(R.string.sleep_timer_enable), cancelLabel = stringResource(R.string.probe_cancel),
        visible = visible && confirmationMinutes != null, confirmEnabled = canArm && current,
        onConfirm = {
            val minutes = confirmationMinutes
            if (minutes != null && visibleNow() && model.uiState.value.sleepTimer?.generationId == expectedGeneration) {
                model.armSleepTimer(minutes, timer?.endMode ?: SleepTimerEndMode.PAUSE_IMMEDIATELY, expectedGeneration) {}
                confirmationMinutes = null
            }
        }, onCancel = { if (!state.sleepTimerCommandPending) confirmationMinutes = null },
    ) {
        confirmationMinutes?.let { WatchText(pluralStringResource(R.plurals.sleep_timer_duration, it, it)) }
        if (!current) WatchText(stringResource(R.string.sleep_timer_changed_while_editing), error = true)
    }
    if (state.sleepTimerCommandPending) WatchText(stringResource(R.string.sleep_timer_command_pending))
    if (timer?.persistence == SleepTimerPersistence.SAVING) WatchText(stringResource(R.string.sleep_timer_saving))
    if (timer?.persistence == SleepTimerPersistence.FAILED) WatchText(stringResource(R.string.sleep_timer_save_failed), error = true)
    if (timer?.conflict == true) WatchText(stringResource(R.string.sleep_timer_disk_conflict), error = true)
    state.sleepTimerCommandIssue?.let { WatchText(stringResource(sleepTimerCommandIssueText(it)), error = true) }
}

private fun LazyListScope.mediaContent(
    state: ProbeUiState,
    viewModel: ProbeViewModel,
    openMedia: () -> Unit,
    openSettings: () -> Unit,
) {
    item {
        BodyText(
            pluralStringResource(R.plurals.probe_media_scope, ProbeFiles.MEDIA_SAMPLE_LIMIT, ProbeFiles.MEDIA_SAMPLE_LIMIT),
        )
    }
    item { ProbeButton(stringResource(R.string.probe_refresh), enabled = !state.isReading, onClick = openMedia) }
    if (state.needsPermissionSettings) {
        item { ProbeButton(stringResource(R.string.probe_permission_settings), onClick = openSettings) }
    }
    if (state.mediaSample.isEmpty() && !state.isReading && state.fileIssue == null) {
        item { BodyText(stringResource(R.string.probe_empty_media)) }
    }
    items(state.mediaSample, key = { document -> document.uri.toString() }) { document ->
        DocumentButton(document, !state.isReading) { viewModel.selectMedia(document) }
    }
}

private fun LazyListScope.treeContent(state: ProbeUiState, viewModel: ProbeViewModel, openTree: () -> Unit) {
    item {
        BodyText(
            pluralStringResource(R.plurals.probe_tree_scope, ProbeFiles.TREE_CHILD_LIMIT, ProbeFiles.TREE_CHILD_LIMIT),
        )
    }
    item { ProbeButton(stringResource(R.string.probe_choose_tree), enabled = !state.isReading, onClick = openTree) }
    val sample = state.treeSample
    if (sample != null) {
        item {
            BodyText(
                pluralStringResource(R.plurals.probe_tree_checked, sample.inspectedChildren, sample.inspectedChildren),
            )
        }
        item { BodyText(pluralStringResource(R.plurals.probe_tree_candidates, sample.audio.size, sample.audio.size)) }
        item { BodyText(stringResource(accessText(sample.access))) }
        if (sample.reachedLimit) item { BodyText(stringResource(R.string.probe_tree_more)) }
        if (sample.access != ProbeAccess.PERSISTED) {
            item {
                ProbeButton(
                    stringResource(R.string.probe_keep_tree_access),
                    enabled = !state.isReading,
                    onClick = viewModel::persistTreeAccess,
                )
            }
        }
        if (sample.audio.isEmpty()) item { BodyText(stringResource(R.string.probe_empty_tree)) }
        items(sample.audio, key = { document -> document.uri.toString() }) { document ->
            DocumentButton(document, !state.isReading) { viewModel.selectTreeAudio(document) }
        }
    }
}

private data class PlaybackMetadataLabels(val title: String, val artist: String, val album: String, val localTrack: Boolean)

private fun libraryCurrentTrackKey(state: ProbeUiState, entry: PlaylistEntryUiState): TrackKey? {
    val playback = state.playback
    if (!playback.isConnected || !playback.hasMedia || playback.mediaId.isNullOrBlank() ||
        entry.queueIssue != null || entry.queue?.currentEntryId != playback.mediaId) return null
    return entry.playingTrack?.trackKey
}

@Composable
private fun playbackMetadataLabels(state: ProbeUiState, entry: PlaylistEntryUiState): PlaybackMetadataLabels {
    val playback = state.playback
    val track = entry.playingTrack
    val direct = entry.directMetadata
    val title = if (!playback.hasMedia) stringResource(R.string.watch_choose_music) else
        playback.title?.takeIf(String::isNotBlank) ?: track?.title ?: direct?.title ?: stringResource(R.string.probe_unnamed_audio)
    val artist = (if (track != null) track.displayArtist else direct?.metadata?.artists?.firstOrNull()
        ?: direct?.metadata?.artist ?: playback.artist)?.takeIf(String::isNotBlank)
        ?: stringResource(R.string.library_unknown_artist)
    val album = (if (track != null) track.displayAlbum else direct?.metadata?.album ?: playback.album)?.takeIf(String::isNotBlank)
        ?: stringResource(R.string.library_unknown_album)
    return PlaybackMetadataLabels(title, artist, album,
        track?.trackKey?.providerId == TrackKey.LOCAL_PROVIDER || direct?.read?.trackKey?.providerId == TrackKey.LOCAL_PROVIDER ||
            state.selectedQueueEntry?.takeIf { it.queueEntryId == playback.mediaId }?.trackKey?.providerId == TrackKey.LOCAL_PROVIDER)
}

/** 内层过渡只保留已显示的界面状态，不取得观察、编辑或媒体所有权。 */
private data class ProbeInnerPaneState(
    val key: Any,
    val depth: Int,
    val librarySlot: String,
    val resetScroll: Pair<String?, Long>?,
    val revealFirstItemId: String?,
    val preferences: PreferencesEditorState,
    val appearance: AppearanceEditorState,
    val appearanceSection: AppearanceSection,
    val about: io.github.onlinemo.meloxwatch.ui.about.AboutUiState,
    val library: io.github.onlinemo.meloxwatch.ui.library.LibraryUiState,
    val languageToken: Any?,
    val backPreviewPane: ProbePaneVisit?,
    val queue: QueueViewerState,
    val online: io.github.onlinemo.meloxwatch.ui.online.OnlineUiState,
    val playlists: io.github.onlinemo.meloxwatch.ui.playlists.PlaylistUiState,
    val playlistEntry: PlaylistEntryUiState,
)

private data class ProbeBackupPaneState(
    val state: io.github.onlinemo.meloxwatch.ui.backup.BackupUiState,
    val targetRequest: io.github.onlinemo.meloxwatch.ui.backup.BackupRelinkTargetRequest?,
    val library: io.github.onlinemo.meloxwatch.ui.library.LibraryUiState,
    val visit: ProbePaneVisit?,
)

private class ProbeAppearancePaneVisits {
    private data class Key(val section: String, val language: Boolean)
    private var visit = ProbePaneVisit(Key(AppearanceSection.OVERVIEW.name, false), Any())
    fun read(section: String, language: Any?): ProbePaneVisit {
        val key = Key(section, language != null)
        if (visit.key != key) visit = ProbePaneVisit(key, language ?: Any())
        return visit
    }
    fun language(section: String, token: Any) = ProbePaneVisit(Key(section, true), token)
    fun select(target: ProbePaneVisit) { visit = target }
}

/** 导航退出层只保留一个已显示的有界队列窗口。 */
private class QueueDrawingValues(var state: QueueViewerState)

/** 仅保存已绘制值；没有队列、资源请求或媒体控制所有权。 */
internal class NowPlayingDrawingValues(var entry: PlaylistEntryUiState) {
    var probeState: ProbeUiState? = null
    var volume = ServiceMediaVolumeUiState()
    var volumeMode = false
    var hasCrown = true
    var progress = PlaybackProgressInputState()
    var volumeRead: MediaVolumeSnapshot? = null
    var volumeReadScope: NowPlayingVolumeDrawingScope? = null

    fun clearVolumeDrawing() {
        volume = ServiceMediaVolumeUiState()
        volumeMode = false
        volumeRead = null
        volumeReadScope = null
    }
}

internal data class NowPlayingVolumeDrawingScope(val mediaId: String, val connectionGeneration: Long,
    val backend: PlaybackBackendKind, val backendGeneration: Long, val route: PlaybackRouteSessionState, val theme: ThemeSnapshot)

@Composable
internal fun NowPlayingContent(
    screenShape: ScreenShape,
    state: ProbeUiState,
    viewModel: ProbeViewModel,
    entry: PlaylistEntryUiState,
    artworkPath: ArtworkReadPath,
    artworkRevision: Long,
    visible: Boolean,
    retained: NowPlayingDrawingValues,
    physicalCircle: BackgroundRoundClip?,
    visibleNow: () -> Boolean,
    hasCrown: Boolean = true,
    onMenu: () -> Unit,
    theme: ThemeSnapshot? = null,
) {
    if (!visible && retained.probeState == null) {
        // Startup has no admitted player frame; track changes reuse this drawing holder instead.
        BoxWithConstraints(Modifier.fillMaxSize().background(Background).safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.ic_launcher), contentDescription = null,
                modifier = Modifier.size(minOf(108.dp, maxWidth, maxHeight)))
        }
        return
    }
    val incomingState = state
    val state = if (visible) incomingState else retained.probeState ?: incomingState
    SideEffect { if (visible) retained.probeState = incomingState }
    val crownPresent = if (visible) hasCrown else retained.hasCrown
    SideEffect { if (visible) retained.hasCrown = hasCrown }
    val playback = state.playback
    val awaitingMetadata = entry.playingTrack == null && entry.directMetadata == null &&
        (retained.entry.playingTrack != null || retained.entry.directMetadata != null) && entry.queueIssue == null
    val shownEntry = if (!visible || awaitingMetadata) retained.entry else entry
    val rotaryAxis = rememberRotaryAxisSteps()
    val track = shownEntry.playingTrack
    val direct = shownEntry.directMetadata
    val labels = playbackMetadataLabels(state, shownEntry)
    val appearance = LocalWatchAppearance.current
    val heroTitle = compactPlaybackTitle(labels.title, appearance.compactPlaybackTitle)
    // Debug diagnostics use their own card; release confirmations stay on the standard player.
    val confirmation = state.outputSafety?.confirmationId
    val failedNotice = when (state.notice) {
        null, ProbeNotice.READING, ProbeNotice.READY, ProbeNotice.CANCELLED -> false
        ProbeNotice.TIMEOUT, ProbeNotice.NO_DOCUMENT_PICKER, ProbeNotice.NO_TREE_PICKER,
        ProbeNotice.PERMISSION_DENIED, ProbeNotice.CONNECTION_FAILED, ProbeNotice.COMMAND_REJECTED,
        ProbeNotice.BACKGROUND_START_DENIED -> true
    }
    val backendNeedsAttention = state.backend?.let {
        it.switching || it.speed.pending || it.issue != null || it.speed.issue != null
    } == true
    val diagnosticConfirmation = BuildConfig.DEBUG && confirmation != null
    val outputNeedsAttention = playback.hasMedia && (confirmation == null || BuildConfig.DEBUG) && when (state.outputSafety?.issue) {
        PlaybackOutputSafetyIssue.HEADPHONES_DISCONNECTED, PlaybackOutputSafetyIssue.OUTPUT_CHANGED -> true
        PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE, PlaybackOutputSafetyIssue.CONFIRM_OUTPUT -> BuildConfig.DEBUG
        null -> false
    }
    val needsAttention = diagnosticConfirmation || playback.hasError || state.queueIssue != null ||
        state.sessionQueueIssue != null || state.startupRecoveryRequired || state.isReading ||
        (BuildConfig.DEBUG && state.playbackCommandPending) ||
        state.fileIssue != null || state.listeningIssue != null ||
        (failedNotice && (confirmation == null || BuildConfig.DEBUG)) || backendNeedsAttention ||
        outputNeedsAttention
    if (needsAttention) {
        val attentionStage = when {
            confirmation != null -> 0L
            state.isReading || state.playbackCommandPending -> 1L
            else -> 2L
        }
        ProbePageContent(screenShape, "playback-attention" to attentionStage, visible,
            ownerKey = ProbePage.PLAYBACK, physicalCircle = physicalCircle, compactRows = true, transparent = true,
            headerTitle = stringResource(R.string.watch_music_title), showHeaderTitle = false,
            headerLeftLabel = stringResource(R.string.watch_open_menu), headerLeftGlyph = WatchGlyph.MENU,
            onHeaderLeft = onMenu, headerMayUse = visibleNow) {
            confirmation?.takeIf { BuildConfig.DEBUG }?.let { token ->
                item(key = "playback:confirm-output") {
                    ProbeButton(stringResource(R.string.playback_output_confirm_play),
                        enabled = visible && !state.playbackCommandPending && playback.isConnected) {
                        if (visibleNow()) viewModel.confirmOutputAndPlay(token)
                    }
                    BodyText(stringResource(R.string.playback_output_confirmation))
                }
            }
            item(key = "playback:attention-status") {
                PlaybackStatus(state, viewModel, visibleNow, showConfirmation = false)
                OperationStatus(state,
                    onCancel = { if (visibleNow()) viewModel.cancelFileRead() },
                    onRetryQueue = { if (visibleNow()) viewModel.retryQueueRestore() })
                BackendOperationStatus(state.backend)
            }
            if ((confirmation == null || !BuildConfig.DEBUG) && !state.isReading && !state.playbackCommandPending) {
                item(key = "playback:attention-transport") {
                    WatchTransport(state, viewModel, 48.dp, horizontal = true, visibleNow = visibleNow)
                }
            }
        }
        return
    }
    val coverScale = if (appearance.shrinkPaused && playback.hasMedia && !playback.playWhenReady) 0.94f else 1f
    // 拖动和菜单退出层使用最后一次显示值；退役后不订阅媒体输入，也不替换为另一套占位布局。
    val liveVolume = if (visible) viewModel.mediaVolume.state.collectAsStateWithLifecycle().value else null
    val volume = liveVolume ?: retained.volume
    val liveVolumeMode = if (visible) viewModel.playbackVolumeMode.collectAsStateWithLifecycle().value else retained.volumeMode
    val pendingVolumeReturn = visible && viewModel.playbackVolumeReturnPending.collectAsStateWithLifecycle().value
    val volumeContext = if (visible) viewModel.mediaVolume.drawingContext() else null
    val volumeBackend = state.backend
    val volumeScope = if (theme != null && playback.mediaId != null && volumeContext?.backendGeneration != null &&
        volumeBackend?.actualBackend != null && volumeContext.backendGeneration == volumeBackend.generation && !volumeBackend.switching)
        NowPlayingVolumeDrawingScope(playback.mediaId, volumeContext.connectionGeneration,
            volumeBackend.actualBackend, volumeContext.backendGeneration, volumeContext.route, theme) else null
    val holdingVolumeRead = visible && !volume.readFailed && (pendingVolumeReturn || volume.readPending) && volume.snapshot == null && volumeScope != null &&
        retained.volumeReadScope == volumeScope && retained.volumeRead != null
    val volumeDrawing = if (holdingVolumeRead) ServiceMediaVolumeUiState(snapshot = retained.volumeRead) else volume
    val volumeMode = liveVolumeMode || pendingVolumeReturn
    val progress = if (visible) viewModel.playbackInput.mainState.collectAsStateWithLifecycle().value else retained.progress
    val volumeDrawingOnly = LocalWatchPlaybackDrawing.current
    LaunchedEffect(visible, pendingVolumeReturn, liveVolume?.phase, liveVolume?.readPending, liveVolume?.readFailed, liveVolume?.issue) {
        if (visible && visibleNow()) {
            val current = viewModel.mediaVolume.state.value
            if (current.readFailed || !pendingVolumeReturn && !current.readPending &&
                current.phase == MediaVolumeClientPhase.IDLE && current.issue != null)
                viewModel.dismissPlaybackVolumeMode()
        }
    }
    SideEffect {
        if (visible) {
            if (!awaitingMetadata) retained.entry = entry
            retained.volume = volumeDrawing.copy(ownerId = null, gestureId = null)
            retained.volumeMode = volumeMode
            if (volume.readFailed || retained.volumeReadScope != volumeScope || !pendingVolumeReturn && !volume.readPending &&
                volume.phase !in setOf(MediaVolumeClientPhase.PREVIEW, MediaVolumeClientPhase.COMMITTING)) {
                retained.volumeRead = null
                retained.volumeReadScope = null
            }
            if (volumeScope != null && volume.phase == MediaVolumeClientPhase.IDLE && volume.issue == null &&
                volume.snapshot?.route == volumeScope.route) {
                retained.volumeRead = volume.snapshot
                retained.volumeReadScope = volumeScope
            }
            retained.progress = progress
        } else if (!volumeDrawingOnly) retained.clearVolumeDrawing()
    }
    val volumeFraction = mediaVolumeSliderFraction(volumeDrawing)
    val volumeReason = stringResource(when {
        pendingVolumeReturn || volume.readPending -> R.string.input_volume_busy
        volume.issue == ServiceMediaVolumeIssue.UNAVAILABLE -> R.string.input_volume_unavailable
        volume.phase !in setOf(MediaVolumeClientPhase.IDLE, MediaVolumeClientPhase.PREVIEW) -> R.string.input_volume_busy
        volume.issue != null -> volumeIssueText(volume.issue)
        volume.snapshot?.values?.adjustable == true && volume.snapshot?.route?.known == false -> R.string.input_volume_route_unknown
        else -> R.string.input_volume_unavailable
    })
    val volumeStatus = volumeFraction?.let { fraction ->
        stringResource(if (volumeDrawing.preview != null) R.string.watch_volume_preview_percent else R.string.watch_volume_percent,
            (fraction * 100.0).roundToInt())
    } ?: stringResource(R.string.watch_volume_unknown)
    val duration = playback.durationMs?.takeIf { it > 0L }
    val scrubbing = visible && progress.phase != PlaybackProgressInputPhase.IDLE
    val progressPosition = progress.previewPositionMs ?: duration?.let { total ->
        progress.previewFraction?.let { (it * total.toDouble()).toLong().coerceIn(0L, total) }
    } ?: playback.positionMs
    val status = when {
        !BuildConfig.DEBUG && confirmation != null -> stringResource(R.string.watch_confirm_play)
        volumeMode -> volumeStatus
        scrubbing -> stringResource(R.string.watch_playback_position_status, elapsedTime(progressPosition),
            duration?.let(::elapsedTime) ?: stringResource(R.string.probe_unknown_duration))
        state.inputControls.sleepTimerSummary && state.sleepTimer?.active == true -> {
            val timer = state.sleepTimer
            if (timer.waitingForTrackEnd) stringResource(R.string.sleep_timer_waiting_for_end)
            else timer.remainingMinutes(state.sleepTimerElapsedMs).let { remaining ->
                pluralStringResource(R.plurals.sleep_timer_minutes_remaining, remaining, remaining)
            }
        }
        else -> null
    }
    fun mayAdjustVolume() = visibleNow() && viewModel.canUsePage(ProbePage.PLAYBACK)
    WatchNowPlayingPage(screenShape, heroTitle, labels.artist.takeIf { playback.hasMedia && appearance.showArtist },
        stringResource(R.string.watch_open_menu), { if (visibleNow() && viewModel.canUsePage(ProbePage.PLAYBACK)) onMenu() },
        volumeLabel = stringResource(if (volumeMode) R.string.watch_volume_close else R.string.watch_volume_open),
        onVolume = { if (mayAdjustVolume()) viewModel.togglePlaybackVolumeMode() },
        volumeControlsLabel = stringResource(R.string.input_media_volume_title),
        onVolumeControls = { if (mayAdjustVolume()) viewModel.showPage(ProbePage.VOLUME) },
        volumeMode = volumeMode, volumeFraction = volumeFraction, statusText = status,
        showVolumeButton = appearance.showVolumeButton,
        hasCrown = crownPresent,
        volumeRail = { modifier, maximumHeight, round, showClosedButton ->
            WatchPlaybackVolumeRail(volumeFraction, volumeMode, appearance.showVolumeButton && showClosedButton,
                visible && liveVolume?.absoluteAdjustable == true, liveVolume?.ownerId,
                stringResource(if (volumeMode) R.string.watch_volume_close else R.string.watch_volume_open),
                stringResource(R.string.input_media_volume_title), volumeStatus, volumeReason, maximumHeight,
                onToggle = { if (mayAdjustVolume()) viewModel.togglePlaybackVolumeMode() },
                onBegin = { if (mayAdjustVolume()) viewModel.mediaVolume.begin()?.also { viewModel.keepPlaybackVolumeMode() } else null },
                onDrag = { id, fraction -> mayAdjustVolume() && viewModel.mediaVolume.drag(id, fraction).also {
                    if (it) viewModel.keepPlaybackVolumeMode()
                } },
                onRelease = { id ->
                    if (mayAdjustVolume()) viewModel.mediaVolume.release(id).also { if (it) viewModel.keepPlaybackVolumeMode() }
                    else { viewModel.mediaVolume.cancel(id); false }
                },
                onCancel = viewModel.mediaVolume::cancel,
                onSetProgress = { fraction -> mayAdjustVolume() && viewModel.mediaVolume.setProgress(fraction).also {
                    if (it) viewModel.keepPlaybackVolumeMode()
                } }, modifier = modifier, round = round, animate = visible,
                commitPending = volume.phase == MediaVolumeClientPhase.COMMITTING && volume.preview != null,
                drawEnabled = holdingVolumeRead || volumeDrawing.issue == null && volumeDrawing.snapshot?.absoluteAdjustable == true,
                toggleEnabled = visible)
        },
        artwork = { size ->
            val scale = if (coverScale == 1f) Modifier else Modifier.graphicsLayer {
                scaleX = coverScale; scaleY = coverScale
            }
            Box(scale) {
                if (track == null && direct == null && playback.mediaId != null) OnlineNowPlayingArtwork(playback.mediaId, visible, size)
                else NowPlayingArtwork(track, artworkPath, artworkRevision, visible, size, direct)
            }
        },
        transport = { centerSize, horizontal, reference -> WatchTransport(state, viewModel, centerSize, horizontal, reference, visibleNow) },
        isPresentedNow = visibleNow,
        visible = visible,
        progressFraction = if ((state.inputControls.showMainProgress || scrubbing) && playback.hasMedia) {
            duration?.let { total -> progressPosition.coerceIn(0L, total).toDouble() / total.toDouble() }
        } else null,
        physicalCircle = physicalCircle,
        scrollRequest = state.nowPlayingScrollRequest,
        isScrollRequestCurrent = viewModel::isNowPlayingScrollRequestCurrent,
        onInputFocus = { within, direct -> viewModel.setPlaybackInputFocused(ProbePage.PLAYBACK, within, direct) },
        onListPriority = { viewModel.setPlaybackListPriority(ProbePage.PLAYBACK, it) },
        onRotaryPlayback = { event -> rotaryAxis(event)?.let {
            viewModel.playbackInput.rotary(SystemClock.elapsedRealtime(), it)
        } ?: false }) {
        OperationStatus(state, onCancel = viewModel::cancelFileRead, onRetryQueue = viewModel::retryQueueRestore)
        PlaybackStatus(state, viewModel)
        if (state.inputControls.showMainProgress) PlaybackProgressControl(state, viewModel, SeekGestureSurface.MAIN_PROGRESS)
        WatchNavigationRow(stringResource(if (volumeMode) R.string.watch_volume_close else R.string.watch_volume_open), WatchGlyph.VOLUME) {
            if (mayAdjustVolume()) viewModel.togglePlaybackVolumeMode()
        }
        WatchNavigationRow(stringResource(R.string.watch_playback_actions), WatchGlyph.MENU) { viewModel.showPage(ProbePage.PLAYBACK_ACTIONS) }
        WatchNavigationRow(stringResource(R.string.watch_playback_details), WatchGlyph.INFO) { viewModel.showPage(ProbePage.PLAYBACK_DETAILS) }
    }
}

@Composable
private fun PlaybackStatus(state: ProbeUiState, viewModel: ProbeViewModel, visibleNow: () -> Boolean = { true },
    showConfirmation: Boolean = true) {
    val playback = state.playback
    if (playback.hasMedia || !playback.isConnected || playback.hasError) {
        BodyText(stringResource(playbackText(playback)))
    }
    if (!playback.isConnected) ProbeButton(stringResource(R.string.probe_reconnect), enabled = !state.isReading) {
        if (visibleNow()) viewModel.reconnectPlayback()
    }
    if (playback.hasError) BodyText(stringResource(R.string.probe_playback_error), isError = true)
    state.outputSafety?.let { safety ->
        val reason = when (safety.issue) {
            PlaybackOutputSafetyIssue.HEADPHONES_DISCONNECTED -> R.string.playback_output_headphones_removed
            PlaybackOutputSafetyIssue.OUTPUT_CHANGED -> R.string.playback_output_changed
            PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE -> if (BuildConfig.DEBUG) R.string.playback_output_unavailable else null
            PlaybackOutputSafetyIssue.CONFIRM_OUTPUT, null -> null
        }
        reason?.let { BodyText(stringResource(it), isError = true) }
        if (BuildConfig.DEBUG && !safety.deviceObservationAvailable) BodyText(stringResource(R.string.playback_output_observation_missing))
        if (BuildConfig.DEBUG && playback.hasMedia && !safety.actualOutputKnown && safety.confirmationId == null) {
            BodyText(stringResource(if (safety.expectedOutputKnown) R.string.playback_output_expected else R.string.playback_output_unverified))
        }
        if (BuildConfig.DEBUG && showConfirmation) safety.confirmationId?.let { token ->
            BodyText(stringResource(R.string.playback_output_confirmation))
            ProbeButton(stringResource(R.string.playback_output_confirm_play), enabled = !state.playbackCommandPending && playback.isConnected) {
                if (visibleNow()) viewModel.confirmOutputAndPlay(token)
            }
        }
    }
    if (state.playbackCommandPending) {
        BodyText(stringResource(R.string.playback_preparing_queue))
        ProbeButton(stringResource(R.string.playback_cancel_prepare)) { if (visibleNow()) viewModel.pause() }
    }
}

/** A new picked instance opens its review first; revisiting ordinary actions keeps their scroll. */
@Composable
internal fun PlaybackActionsPage(screenShape: ScreenShape, state: ProbeUiState, viewModel: ProbeViewModel,
    visible: Boolean, visibleNow: () -> Boolean, physicalCircle: BackgroundRoundClip?, onBack: () -> Unit,
    actions: @Composable () -> Unit) {
    val reviewId = state.selectedQueueEntry?.queueEntryId.takeIf { state.selectedAudio != null }
    // A grouped document review can exceed the viewport; plain scrolling preserves its top and controls.
    ProbePageContent(screenShape, reviewId?.let { "selected-audio:$it" to 0L }, visible,
        ownerKey = ProbePage.PLAYBACK_ACTIONS, physicalCircle = physicalCircle, allowTransform = false,
        headerTitle = stringResource(R.string.watch_playback_actions),
        headerLeftLabel = stringResource(R.string.probe_back), onHeaderLeft = onBack,
        headerMayUse = visibleNow) {
        if (state.selectedAudio != null) item(key = "playback:selected-audio") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SelectedDocumentActions(state, viewModel, visible, visibleNow)
            }
        }
        item { OperationStatus(state, onCancel = viewModel::cancelFileRead, onRetryQueue = viewModel::retryQueueRestore) }
        item(key = "playback:actions") { actions() }
    }
}

@Composable
private fun PlaybackActionMenu(state: ProbeUiState, viewModel: ProbeViewModel,
    entry: PlaylistEntryUiState, entryModel: PlaylistEntryViewModel, visible: Boolean, visibleNow: () -> Boolean,
    openDocument: () -> Unit, onAddPlaying: () -> Unit, onPlaylists: () -> Unit) {
    val playback = state.playback
    val labels = playbackMetadataLabels(state, entry)
    val navigate: (ProbePage) -> Unit = { if (visibleNow()) viewModel.showPage(it) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BodyText(labels.title, isPrimary = true)
        PlaybackStatus(state, viewModel, visibleNow)
        if (!playback.canSeek) BodyText(stringResource(R.string.watch_seek_unavailable))
        ProbeButton(stringResource(R.string.playback_seek_open), enabled = visible && playback.canSeek && !state.playbackCommandPending) {
            navigate(ProbePage.SEEK)
        }
        ProbeButton(stringResource(R.string.input_media_volume_title), enabled = visible) { navigate(ProbePage.VOLUME) }
        ProbeButton(stringResource(R.string.sleep_timer_title), enabled = visible) { navigate(ProbePage.SLEEP_TIMER) }
        ProbeButton(stringResource(R.string.watch_listening_lyrics), enabled = visible && playback.hasMedia) { navigate(ProbePage.LYRICS) }
        ProbeButton(stringResource(R.string.lyrics_settings), enabled = visible) { navigate(ProbePage.LYRICS_OPTIONS) }
        ProbeButton(stringResource(R.string.playback_queue), enabled = visible) { navigate(ProbePage.QUEUE) }
        if (labels.localTrack) {
            ProbeButton(stringResource(R.string.metadata_lookup_artwork_title), enabled = visible) { navigate(ProbePage.LOCAL_ARTWORK_LOOKUP) }
            ProbeButton(stringResource(R.string.metadata_lookup_lyrics_title), enabled = visible) { navigate(ProbePage.LOCAL_LYRICS_LOOKUP) }
        }
        if (playback.hasMedia) {
            PlaylistEntryStatus(entry, entryModel)
            PlaylistTrackControls(entry, entryModel,
                onAdd = onAddPlaying, onPlaylists = onPlaylists, canAdd = visible, isPresented = visibleNow)
        }
        ProbeButton(stringResource(R.string.probe_choose_another), enabled = visible && !state.isReading) {
            if (visibleNow()) openDocument()
        }
        ProbeButton(stringResource(R.string.watch_playback_details), enabled = visible) { navigate(ProbePage.PLAYBACK_DETAILS) }
        ProbeButton(stringResource(R.string.playback_settings), enabled = visible) { navigate(ProbePage.SETTINGS) }
    }
}

/** 另选文档保留独立对象及明确播放动作，不把其元数据当作当前会话。 */
@Composable
private fun SelectedDocumentActions(state: ProbeUiState, viewModel: ProbeViewModel, visible: Boolean,
    visibleNow: () -> Boolean) {
    val selected = state.selectedAudio
    if (selected != null) {
        BodyText(stringResource(R.string.probe_selected_audio))
        BodyText(selected.displayName.ifBlank { stringResource(R.string.probe_unnamed_audio) }, isPrimary = true)
        if (state.selectedQueueEntry?.queueEntryId != state.playback.mediaId) {
            ProbeButton(stringResource(R.string.playback_replace_with_selection), visible && state.playback.isConnected &&
                !state.isReading && !state.playbackCommandPending) { if (visibleNow()) viewModel.playSelection() }
        }
    }
    if (selected != null && selected.access != ProbeAccess.MEDIA_PERMISSION && selected.access != ProbeAccess.PERSISTED) {
        BodyText(stringResource(accessText(selected.access)))
        ProbeButton(stringResource(R.string.probe_keep_access), visible && !state.isReading) {
            if (visibleNow()) viewModel.persistSelectedAccess()
        }
    }
}

@Composable
private fun PlaybackDetails(state: ProbeUiState, labels: PlaybackMetadataLabels, track: LibraryTrack?,
    viewModel: ProbeViewModel, visible: Boolean, visibleNow: () -> Boolean) {
    val playback = state.playback
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BodyText(stringResource(R.string.probe_current_audio))
        BodyText(labels.title, isPrimary = true)
        if (playback.hasMedia || !playback.isConnected || playback.hasError) {
            BodyText(stringResource(playbackText(playback)))
        }
        if (playback.hasMedia) {
            BodyText(labels.artist)
            BodyText(stringResource(R.string.watch_playback_album, labels.album))
            BodyText(stringResource(R.string.library_duration_value,
                playback.durationMs?.takeIf { it > 0L }?.let(::elapsedTime)
                    ?: stringResource(R.string.probe_unknown_duration)))
            track?.let {
                BodyText(stringResource(R.string.library_file_value, it.filename))
                BodyText(stringResource(R.string.library_format_value, it.metadata.mimeType ?: stringResource(R.string.library_unknown)))
            }
        }
        BackendStatus(state.backend)
        if (labels.localTrack) {
            ProbeButton(stringResource(R.string.metadata_lookup_artwork_title), enabled = visible) {
                if (visibleNow()) viewModel.showPage(ProbePage.LOCAL_ARTWORK_LOOKUP)
            }
            ProbeButton(stringResource(R.string.metadata_lookup_lyrics_title), enabled = visible) {
                if (visibleNow()) viewModel.showPage(ProbePage.LOCAL_LYRICS_LOOKUP)
            }
        }
    }
}

@Composable
private fun NowPlayingArtwork(track: LibraryTrack?, path: ArtworkReadPath, artworkRevision: Long,
    visible: Boolean, size: androidx.compose.ui.unit.Dp, direct: DirectPlaybackMetadata? = null) {
    if (direct != null) {
        DirectTrackArtwork(direct, path, revision = artworkRevision, size = size, visible = visible, cornerRadius = 7.dp)
    } else if (track == null) {
        Box(Modifier.size(size).clip(RoundedCornerShape(7.dp)).background(LocalWatchThemeColors.current.raised),
            contentAlignment = Alignment.Center) {
            io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol(WatchGlyph.MUSIC,
                LocalWatchThemeColors.current.text, Modifier.size(size * 0.42f))
        }
    } else TrackArtwork(track, path, revision = artworkRevision, size = size, visible = visible, cornerRadius = 7.dp)
}

/** A release confirmation remains an explicit press on the same player, never an automatic retry. */
private fun playbackPrimaryAction(viewModel: ProbeViewModel) {
    val state = viewModel.uiState.value
    val confirmation = state.outputSafety?.confirmationId
    when {
        state.playback.playWhenReady -> viewModel.pause()
        !BuildConfig.DEBUG && confirmation != null -> viewModel.confirmOutputAndPlay(confirmation)
        else -> viewModel.resumeCurrent()
    }
}

@Composable
internal fun WatchTransport(state: ProbeUiState, viewModel: ProbeViewModel,
    centerSize: androidx.compose.ui.unit.Dp, horizontal: Boolean, reference: HeroTransport? = null,
    visibleNow: () -> Boolean = { true }) {
    val playback = state.playback
    val previousLabel = stringResource(R.string.playback_previous)
    val nextLabel = stringResource(R.string.playback_next)
    val centerLabel = stringResource(if (playback.playWhenReady) R.string.probe_pause
        else if (!BuildConfig.DEBUG && state.outputSafety?.confirmationId != null) R.string.watch_confirm_play
        else R.string.probe_play)
    if (reference != null) {
        val controls = listOf(Triple(reference.previous, previousLabel, WatchGlyph.PREVIOUS),
            Triple(reference.center, centerLabel, if (playback.playWhenReady) WatchGlyph.PAUSE else WatchGlyph.PLAY),
            Triple(reference.next, nextLabel, WatchGlyph.NEXT))
        Box(Modifier.fillMaxSize()) {
            controls.forEachIndexed { index, (slot, label, glyph) ->
                val enabled = playback.isConnected && when (index) {
                    0 -> playback.hasPrevious && !state.playbackCommandPending
                    2 -> playback.hasNext && !state.playbackCommandPending
                    else -> (playback.hasMedia || playback.playWhenReady) && (!state.playbackCommandPending || playback.playWhenReady)
                }
                WatchCircleButton(label, glyph, modifier = Modifier.absoluteOffset(slot.left.dp, slot.top.dp),
                    enabled = enabled, size = slot.size.dp, emphasized = index == 1, visualSize = slot.visualSize.dp,
                    visualOffset = androidx.compose.ui.unit.DpOffset(slot.visualOffsetX.dp, slot.visualOffsetY.dp)) {
                    if (visibleNow() && viewModel.canUsePage(ProbePage.PLAYBACK)) when (index) {
                        0 -> viewModel.previous()
                        2 -> viewModel.next()
                        else -> playbackPrimaryAction(viewModel)
                    }
                }
            }
        }
        return
    }
    val center: @Composable () -> Unit = {
        WatchCircleButton(centerLabel, if (playback.playWhenReady) WatchGlyph.PAUSE else WatchGlyph.PLAY,
            enabled = playback.isConnected && (playback.hasMedia || playback.playWhenReady) &&
                (!state.playbackCommandPending || playback.playWhenReady),
            size = centerSize, emphasized = true) {
            if (visibleNow()) playbackPrimaryAction(viewModel)
        }
    }
    val previous: @Composable () -> Unit = {
        WatchCircleButton(previousLabel, WatchGlyph.PREVIOUS,
            enabled = playback.isConnected && playback.hasPrevious && !state.playbackCommandPending,
            onClick = { if (visibleNow()) viewModel.previous() })
    }
    val next: @Composable () -> Unit = {
        WatchCircleButton(nextLabel, WatchGlyph.NEXT,
            enabled = playback.isConnected && playback.hasNext && !state.playbackCommandPending,
            onClick = { if (visibleNow()) viewModel.next() })
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = watchSpacing(8.dp)
        val sideControlsFitRow = maxWidth >= 96.dp + gap
        if (horizontal) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                previous()
                center()
                next()
            }
        } else {
            // Narrow windows keep full independent targets by placing the center above the two side controls.
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap)) {
                center()
                if (sideControlsFitRow) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    previous()
                    next()
                } else Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    previous()
                    next()
                }
            }
        }
    }
}

@Composable
private fun SeekControls(state: ProbeUiState, viewModel: ProbeViewModel) {
    val main by viewModel.playbackInput.mainState.collectAsStateWithLifecycle()
    val independent by viewModel.playbackInput.independentState.collectAsStateWithLifecycle()
    val rotary by viewModel.playbackInput.rotaryPending.collectAsStateWithLifecycle()
    val surface = SeekGestureSurface.INDEPENDENT_CONTROLS
    val context = viewModel.playbackInput.progressContext(surface)
    val duration = state.playback.durationMs
    val enabled = context.foreground && context.ownerId != null && context.canSeek && !rotary &&
        main.phase == PlaybackProgressInputPhase.IDLE && independent.phase == PlaybackProgressInputPhase.IDLE &&
        duration != null && duration > 0L
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BodyText(stringResource(R.string.input_seek_scope))
        PlaybackProgressControl(state, viewModel, surface)
        ProbeButton(stringResource(R.string.probe_seek_back), enabled && state.playback.positionMs > 0L) {
            viewModel.playbackInput.seekBy(surface, -10_000L)
        }
        ProbeButton(stringResource(R.string.probe_seek_forward), enabled && state.playback.positionMs < (duration ?: 0L)) {
            viewModel.playbackInput.seekBy(surface, 10_000L)
        }
        ProbeButton(stringResource(R.string.playback_seek_start), enabled && state.playback.positionMs > 0L) {
            viewModel.playbackInput.setProgress(surface, 0.0)
        }
    }
}

@Composable
private fun PlaybackProgressControl(state: ProbeUiState, model: ProbeViewModel, surface: SeekGestureSurface,
    menuTitle: String? = null, visibleNow: () -> Boolean = { true }) {
    val main by model.playbackInput.mainState.collectAsStateWithLifecycle()
    val independent by model.playbackInput.independentState.collectAsStateWithLifecycle()
    val rotary by model.playbackInput.rotaryPending.collectAsStateWithLifecycle()
    val progress = if (surface == SeekGestureSurface.MAIN_PROGRESS) main else independent
    val other = if (surface == SeekGestureSurface.MAIN_PROGRESS) independent else main
    val context = model.playbackInput.progressContext(surface)
    val duration = state.playback.durationMs?.takeIf { it > 0L }
    val submitting = progress.phase in setOf(PlaybackProgressInputPhase.COMMITTING, PlaybackProgressInputPhase.CANCELLING)
    val otherBusy = rotary || other.phase != PlaybackProgressInputPhase.IDLE
    val enabled = context.foreground && context.ownerId != null && context.canSeek && !submitting && !otherBusy && duration != null
    val preview = progress.previewPositionMs ?: duration?.let { total ->
        progress.previewFraction?.let { (it * total.toDouble()).toLong().coerceIn(0L, total) }
    }
    val fraction = duration?.let { total ->
        progress.previewFraction ?: ((preview ?: state.playback.positionMs).coerceIn(0L, total).toDouble() / total.toDouble())
    }
    val reason = stringResource(when {
        duration == null -> R.string.input_seek_unknown_duration
        submitting || otherBusy || state.playbackCommandPending -> R.string.input_seek_busy
        !context.foreground || context.ownerId == null && state.seekAuthority?.ownerId != null -> R.string.input_seek_unfocused
        else -> R.string.probe_seek_unavailable
    })
    if (menuTitle != null) {
        if (BuildConfig.DEBUG) {
            val last = remember { arrayOfNulls<String>(1) }
            val rowEnabled = io.github.onlinemo.meloxwatch.ui.watch.LocalWatchItemInteraction.current?.enabled != false
            val sample = "enabled=$enabled foreground=${context.foreground} owner=${context.ownerId != null}" +
                " authority=${state.seekAuthority?.ownerId != null} canSeek=${context.canSeek}" +
                " duration=${duration != null} phase=${progress.phase} other=${other.phase}" +
                " rotary=$rotary command=${state.playbackCommandPending} row=$rowEnabled mode=${context.settings.mode}"
            SideEffect { if (last[0] != sample) {
                last[0] = sample
                android.util.Log.d("MeloXWatchMenuSeek", sample)
            } }
        }
        val shownPosition = preview ?: state.playback.positionMs
        io.github.onlinemo.meloxwatch.ui.watch.WatchMenuPlaybackProgress(menuTitle, elapsedTime(shownPosition),
            duration?.let { "-${elapsedTime((it - shownPosition).coerceAtLeast(0L))}" }
                ?: stringResource(R.string.probe_unknown_duration),
            fraction, context.settings.mode, enabled, context.ownerId to context.controlsStateKey,
            stringResource(R.string.input_seek_progress), reason,
            onBegin = {
                val id = if (visibleNow()) model.playbackInput.begin(surface) else null
                if (BuildConfig.DEBUG) android.util.Log.d("MeloXWatchMenuSeek", "begin admitted=${id != null}")
                id
            },
            onDrag = { id, value ->
                val accepted = visibleNow() && model.playbackInput.drag(surface, id, value)
                if (BuildConfig.DEBUG && !accepted) android.util.Log.d("MeloXWatchMenuSeek", "drag rejected")
                accepted
            },
            onRelease = { id ->
                val accepted = visibleNow() && model.playbackInput.release(surface, id)
                if (BuildConfig.DEBUG) android.util.Log.d("MeloXWatchMenuSeek", "release accepted=$accepted")
                accepted
            },
            onTap = { id, value -> visibleNow() && model.playbackInput.tap(surface, id, value) },
            onCancel = { model.playbackInput.cancel(surface, it) },
            onSetProgress = { visibleNow() && model.playbackInput.setProgress(surface, it) },
            commitPending = progress.phase == PlaybackProgressInputPhase.COMMITTING && preview != null)
        progress.issue?.takeIf { progress.issueOwnerId == context.ownerId }?.let {
            WatchText(stringResource(progressIssueText(it)), error = true)
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BodyText(stringResource(R.string.probe_position, elapsedTime(preview ?: state.playback.positionMs),
            duration?.let(::elapsedTime) ?: stringResource(R.string.probe_unknown_duration)))
        WatchProgressBar(fraction, context.settings.mode, enabled,
            context.ownerId to context.controlsStateKey, stringResource(R.string.input_seek_progress), reason,
            onBegin = { model.playbackInput.begin(surface) },
            onDrag = { id, value -> model.playbackInput.drag(surface, id, value) },
            onRelease = { model.playbackInput.release(surface, it) },
            onTap = { id, value -> model.playbackInput.tap(surface, id, value) },
            onCancel = { model.playbackInput.cancel(surface, it) },
            onSetProgress = { model.playbackInput.setProgress(surface, it) },
            commitPending = progress.phase == PlaybackProgressInputPhase.COMMITTING && preview != null)
        if (preview != null) BodyText(stringResource(R.string.probe_seek_preview, elapsedTime(preview)))
        if (progress.phase == PlaybackProgressInputPhase.ACQUIRING) BodyText(stringResource(R.string.input_seek_acquiring))
        if (progress.phase == PlaybackProgressInputPhase.CANCELLING || rotary) BodyText(stringResource(R.string.input_seek_busy))
        progress.issue?.takeIf { progress.issueOwnerId == context.ownerId }?.let {
            BodyText(stringResource(progressIssueText(it)), isError = true)
        }
        progress.gestureId?.takeIf { progress.phase in setOf(PlaybackProgressInputPhase.ACQUIRING, PlaybackProgressInputPhase.PREVIEW) }?.let { id ->
            ProbeButton(stringResource(R.string.probe_cancel)) { model.playbackInput.cancel(surface, id) }
        }
    }
}

@Composable
private fun MediaVolumeControls(model: ProbeViewModel) {
    val volume by model.mediaVolume.state.collectAsStateWithLifecycle()
    val maximum = volume.maximum
    val current = volume.current
    val fraction = mediaVolumeSliderFraction(volume)
    val absoluteEnabled = volume.absoluteAdjustable
    val relativeEnabled = volume.relativeAdjustable && !model.mediaVolume.busy
    val reason = stringResource(when {
        volume.issue == ServiceMediaVolumeIssue.UNAVAILABLE -> R.string.input_volume_unavailable
        volume.phase !in setOf(MediaVolumeClientPhase.IDLE, MediaVolumeClientPhase.PREVIEW) -> R.string.input_volume_busy
        volume.issue != null -> volumeIssueText(volume.issue)
        volume.snapshot?.values?.adjustable == true && volume.snapshot?.route?.known == false -> R.string.input_volume_route_unknown
        else -> R.string.input_volume_unavailable
    })
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BodyText(stringResource(R.string.input_volume_scope))
        if (current != null && maximum != null) BodyText(stringResource(R.string.input_volume_value, current, maximum), isPrimary = true)
        if (volume.muted) BodyText(stringResource(R.string.input_volume_muted))
        WatchProgressBar(fraction, SeekGestureMode.DRAG_TO_COMMIT, absoluteEnabled, volume.ownerId,
            stringResource(R.string.input_media_volume_title), reason,
            onBegin = model.mediaVolume::begin, onDrag = model.mediaVolume::drag,
            onRelease = model.mediaVolume::release, onTap = model.mediaVolume::tap,
            onCancel = model.mediaVolume::cancel, onSetProgress = model.mediaVolume::setProgress)
        volume.preview?.let { BodyText(stringResource(R.string.input_volume_preview, it)) }
        ProbeButton(stringResource(R.string.input_volume_less), relativeEnabled && current != null && current > volume.minimum) {
            model.mediaVolume.change(-1)
        }
        ProbeButton(stringResource(R.string.input_volume_more), relativeEnabled && current != null && maximum != null && current < maximum) {
            model.mediaVolume.change(1)
        }
        if (absoluteEnabled && volume.issue != null) BodyText(reason, isError = volume.issue != ServiceMediaVolumeIssue.AT_LIMIT)
        ProbeButton(stringResource(R.string.input_volume_refresh), onClick = model::refreshMediaVolume)
        volume.gestureId?.let { id -> ProbeButton(stringResource(R.string.probe_cancel)) { model.mediaVolume.cancel(id) } }
    }
}

private fun progressIssueText(issue: PlaybackProgressInputIssue): Int = when (issue) {
    PlaybackProgressInputIssue.BINDING_UNAVAILABLE -> R.string.input_seek_binding_changed
    PlaybackProgressInputIssue.INVALID_FRACTION -> R.string.input_seek_invalid_position
    PlaybackProgressInputIssue.SEEK_REJECTED, PlaybackProgressInputIssue.REQUEST_FAILED -> R.string.input_seek_unconfirmed
}

private fun volumeIssueText(issue: ServiceMediaVolumeIssue?): Int = when (issue) {
    ServiceMediaVolumeIssue.FIXED -> R.string.input_volume_fixed
    ServiceMediaVolumeIssue.REMOTE_OUTPUT -> R.string.input_volume_remote
    ServiceMediaVolumeIssue.OUTPUT_CHANGED -> R.string.input_volume_output_changed
    ServiceMediaVolumeIssue.SET_REJECTED -> R.string.input_volume_unconfirmed
    ServiceMediaVolumeIssue.AT_LIMIT -> R.string.input_volume_at_limit
    ServiceMediaVolumeIssue.UNAVAILABLE, null -> R.string.input_volume_unavailable
}

@Composable
private fun BackendStatus(backend: PlaybackBackendState?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BodyText(stringResource(R.string.cue_backend_precision))
        if (backend == null) {
            BodyText(stringResource(R.string.playback_backend_waiting))
            return@Column
        }
        BodyText(stringResource(R.string.playback_backend_requested, stringResource(backendLabel(backend.requestedBackend))))
        val actual = backend.actualBackend
        if (actual == null) BodyText(stringResource(R.string.playback_backend_none))
        else {
            BodyText(stringResource(R.string.playback_backend_actual, stringResource(backendLabel(actual))))
            BodyText(stringResource(R.string.playback_speed_actual,
                backend.speed.requestedTenths / 10f, backend.speed.actualSpeed, backend.speed.actualPitch))
            if (backend.gaplessRequested) BodyText(stringResource(
                if (backend.gaplessAvailable) R.string.playback_gapless_active else gaplessIssueText(backend.gaplessIssue),
            ))
        }
        BackendOperationStatus(backend)
    }
}

@Composable
private fun BackendOperationStatus(backend: PlaybackBackendState?) {
    if (backend != null) {
        if (backend.switching) BodyText(stringResource(R.string.playback_backend_switching))
        if (backend.speed.pending) BodyText(stringResource(R.string.playback_speed_pending))
        backend.speed.issue?.let { BodyText(stringResource(backendIssueText(it)), isError = true) }
        backend.issue?.takeIf { it != backend.speed.issue }?.let {
            BodyText(stringResource(backendIssueText(it)), isError = true)
        }
    }
}

private fun gaplessIssueText(issue: GaplessPlaybackIssue?): Int = when (issue) {
    GaplessPlaybackIssue.BACKEND_UNSUPPORTED -> R.string.playback_gapless_backend
    GaplessPlaybackIssue.TIMER_ACTIVE -> R.string.playback_gapless_timer
    GaplessPlaybackIssue.MODE_REQUIRES_SETTLEMENT -> R.string.playback_gapless_repeat
    GaplessPlaybackIssue.SOURCE_UNSUPPORTED -> R.string.playback_gapless_sources
    GaplessPlaybackIssue.QUEUE_BOUNDARY, GaplessPlaybackIssue.SUCCESSOR_UNAVAILABLE -> R.string.playback_gapless_successor
    GaplessPlaybackIssue.PREPARING, GaplessPlaybackIssue.HANDOVER_PENDING -> R.string.playback_gapless_preparing
    GaplessPlaybackIssue.PREFERENCE_DISABLED, null -> R.string.playback_gapless_fallback
}

private fun backendLabel(kind: PlaybackBackendKind): Int = when (kind) {
    PlaybackBackendKind.MEDIA3 -> R.string.prefs_backend_media3
    PlaybackBackendKind.SYSTEM_MEDIA_PLAYER -> R.string.prefs_backend_system
}

private fun backendIssueText(issue: PlaybackBackendIssue): Int = when (issue) {
    PlaybackBackendIssue.FOCUS_DENIED -> R.string.playback_focus_denied
    PlaybackBackendIssue.FOREGROUND_DENIED -> R.string.probe_background_start_denied
    PlaybackBackendIssue.SOURCE_UNAVAILABLE -> R.string.playback_source_unavailable
    PlaybackBackendIssue.SOURCE_NOT_SEEKABLE -> R.string.probe_seek_unavailable
    PlaybackBackendIssue.PREPARATION_FAILED -> R.string.playback_engine_prepare_failed
    PlaybackBackendIssue.SEEK_FAILED -> R.string.playback_seek_failed
    PlaybackBackendIssue.SPEED_UNSUPPORTED -> R.string.playback_speed_unsupported
    PlaybackBackendIssue.SWITCH_FAILED -> R.string.playback_engine_switch_failed
    PlaybackBackendIssue.OUTPUT_POLICY_FAILED -> R.string.playback_output_policy_failed
    PlaybackBackendIssue.CLOSED -> R.string.playback_queue_closed
}

@Composable
private fun InputCheck() {
    var titleDraft by rememberSaveable { mutableStateOf("") }
    var addressDraft by rememberSaveable { mutableStateOf("") }
    var hasSubmitted by rememberSaveable { mutableStateOf(false) }
    var isAddressValid by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = {
        if (titleDraft.isNotBlank()) {
            hasSubmitted = true
            isAddressValid = validAddressSyntax(addressDraft)
            keyboard?.hide()
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BodyText(stringResource(R.string.probe_input_explanation))
        OutlinedTextField(
            value = titleDraft,
            onValueChange = { value ->
                if (value.length <= 256) {
                    titleDraft = value
                    hasSubmitted = false
                }
            },
            label = { Text(stringResource(R.string.probe_input_title)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            maxLines = 3,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = addressDraft,
            onValueChange = { value ->
                if (value.length <= 1024) {
                    addressDraft = value
                    hasSubmitted = false
                }
            },
            label = { Text(stringResource(R.string.probe_input_address)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
        ProbeButton(
            stringResource(R.string.probe_input_submit),
            enabled = titleDraft.isNotBlank(),
            primary = true,
            onClick = submit,
        )
        if (hasSubmitted) {
            BodyText(stringResource(R.string.probe_input_echo, titleDraft))
            val addressStatus = if (isAddressValid) R.string.probe_input_address_valid
            else R.string.probe_input_address_invalid
            BodyText(stringResource(addressStatus))
        }
        ProbeButton(stringResource(R.string.probe_input_clear)) {
            titleDraft = ""
            addressDraft = ""
            hasSubmitted = false
            keyboard?.hide()
        }
    }
}

@Composable
private fun DeviceDetails() {
    val configuration = LocalConfiguration.current
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val widthDp = with(density) { windowSize.width.toDp().value.roundToInt() }
    val heightDp = with(density) { windowSize.height.toDp().value.roundToInt() }
    val shapeLabel = if (configuration.isScreenRound) R.string.probe_shape_round else R.string.probe_shape_rectangle
    val shape = stringResource(shapeLabel)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BodyText(stringResource(R.string.probe_device_api, android.os.Build.VERSION.SDK_INT))
        BodyText(stringResource(R.string.probe_device_abi, android.os.Build.SUPPORTED_ABIS.joinToString(", ")))
        BodyText(stringResource(R.string.probe_device_shape, shape))
        BodyText(stringResource(R.string.probe_device_window, widthDp, heightDp))
        BodyText(stringResource(R.string.probe_device_font, configuration.fontScale.toString()))
        BodyText(stringResource(R.string.probe_device_scope))
    }
}

private fun sourcesHostPage(page: ProbePage): SourcesHostPage =
    if (page == ProbePage.SETTINGS_LIBRARY) SourcesHostPage.SETTINGS else SourcesHostPage.LIBRARY

/** Keep the real playback error/recovery renderer after the fresh source's playable row. */
internal fun LazyListScope.sourcePlaybackStatus(state: ProbeUiState, onCancel: () -> Unit, onRetryQueue: () -> Unit) {
    item(key = "sources:playback-status") { OperationStatus(state, onCancel, onRetryQueue) }
}

@Composable
private fun OperationStatus(state: ProbeUiState, onCancel: () -> Unit, onRetryQueue: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val notice = state.notice
        if (notice != null) {
            BodyText(
                stringResource(noticeText(notice)),
                isError = notice == ProbeNotice.TIMEOUT || notice == ProbeNotice.CONNECTION_FAILED,
            )
        }
        val issue = state.fileIssue
        if (issue != null) BodyText(stringResource(fileIssueText(issue)), isError = true)
        (state.queueIssue ?: state.sessionQueueIssue ?:
            QueuePlaybackIssue.RECOVERY_REQUIRED.takeIf { state.startupRecoveryRequired })?.let { queueIssue ->
            BodyText(stringResource(queueIssueText(queueIssue)), isError = true)
            ProbeButton(
                stringResource(R.string.playback_reload_queue),
                enabled = state.playback.isConnected && !state.playbackCommandPending,
                onClick = onRetryQueue,
            )
        }
        state.listeningIssue?.let { BodyText(stringResource(listeningIssueText(it)), isError = true) }
        if (state.isReading) ProbeButton(stringResource(R.string.probe_cancel), onClick = onCancel)
    }
}

@Composable
private fun BodyText(text: String, isPrimary: Boolean = false, isError: Boolean = false) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth(),
        style = if (isPrimary) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else if (isPrimary) PrimaryText else SecondaryText,
    )
}

@Composable
private fun DocumentButton(document: ProbeDocument, enabled: Boolean, onClick: () -> Unit) {
    ProbeButton(
        document.displayName.ifBlank { stringResource(R.string.probe_unnamed_audio) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun ProbeButton(
    label: String,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    WatchActionRow(label, enabled, primary, onClick = onClick)
}

private fun appearancePageTitle(section: AppearanceSection): Int = when (section) {
    AppearanceSection.OVERVIEW -> R.string.appearance_title
    AppearanceSection.THEMES -> R.string.watch_settings_themes_background
    AppearanceSection.BACKGROUND -> R.string.watch_settings_player_appearance
    AppearanceSection.LAYOUT -> R.string.watch_settings_playback_display
}

private fun pageTitle(page: ProbePage): Int = when (page) {
    ProbePage.HOME -> R.string.watch_music_title
    ProbePage.LISTEN_NOW -> R.string.watch_listen_now
    ProbePage.RADIO -> R.string.local_radio_title
    ProbePage.SEARCH -> R.string.library_search
    ProbePage.ONLINE -> R.string.online_title
    ProbePage.METING -> R.string.meting_title
    ProbePage.MEDIA -> R.string.probe_media_title
    ProbePage.TREE -> R.string.probe_tree_title
    ProbePage.INPUT -> R.string.probe_input
    ProbePage.PLAYBACK -> R.string.probe_playback
    ProbePage.PLAYBACK_ACTIONS -> R.string.watch_playback_actions
    ProbePage.PLAYBACK_DETAILS -> R.string.watch_playback_details
    ProbePage.DEVICE -> R.string.probe_device
    ProbePage.SETTINGS -> R.string.playback_settings
    ProbePage.SETTINGS_PLAYER -> R.string.watch_settings_player
    ProbePage.SETTINGS_APPEARANCE -> R.string.watch_settings_appearance
    ProbePage.SETTINGS_LYRICS -> R.string.watch_settings_lyrics
    ProbePage.SETTINGS_LIBRARY -> R.string.watch_settings_library
    ProbePage.SETTINGS_WATCH -> R.string.watch_settings_haptics_display
    ProbePage.SETTINGS_DATA -> R.string.watch_settings_data
    ProbePage.SETTINGS_AUDIO -> R.string.watch_settings_audio
    ProbePage.SETTINGS_PLAYBACK -> R.string.watch_settings_behavior
    ProbePage.SETTINGS_CONTROLS -> R.string.watch_settings_controls
    ProbePage.SETTINGS_BATTERY -> R.string.watch_power_title
    ProbePage.DSP -> R.string.dsp_title
    ProbePage.QUEUE -> R.string.playback_queue
    ProbePage.LIBRARY -> R.string.library_title
    ProbePage.PLAYLISTS -> R.string.playlist_heading
    ProbePage.SEEK -> R.string.playback_seek_open
    ProbePage.VOLUME -> R.string.input_media_volume_title
    ProbePage.OUTPUT -> R.string.output_selection_title
    ProbePage.SLEEP_TIMER -> R.string.sleep_timer_title
    ProbePage.SLEEP_TIMER_NOTIFICATIONS -> R.string.prefs_sleep_summary
    ProbePage.LYRICS -> R.string.lyrics_current_line
    ProbePage.LYRICS_OPTIONS -> R.string.lyrics_settings
    ProbePage.LYRICS_ASSOCIATION -> R.string.lyrics_association_preview
    ProbePage.LYRICS_OFFSET -> R.string.lyrics_offset_title
    ProbePage.LYRICS_SETTINGS -> R.string.watch_settings_lyrics_effects
    ProbePage.LYRICS_FONTS -> R.string.lyrics_fonts_title
    ProbePage.LOCAL_LYRICS_LOOKUP -> R.string.metadata_lookup_lyrics_title
    ProbePage.LOCAL_ARTWORK_LOOKUP -> R.string.metadata_lookup_artwork_title
    ProbePage.APPEARANCE -> R.string.appearance_title
    ProbePage.TRANSFER -> R.string.transfer_title
    ProbePage.HELP -> R.string.help_title
    ProbePage.BACKUP -> R.string.backup_ui_title
}

/** Window metrics keep the physical circle fixed while IME/insets reduce the scrolling viewport. */
@Composable
private fun completeRoundClipInWindow(activity: MainActivity): BackgroundRoundClip? {
    val configuration = LocalConfiguration.current
    val composedWindow = LocalWindowInfo.current.containerSize
    return remember(activity, configuration, composedWindow) {
        try {
            val dimensions = if (Build.VERSION.SDK_INT >= 30) {
                val bounds = activity.windowManager.currentWindowMetrics.bounds
                Point(bounds.width(), bounds.height())
            } else {
                if (activity.isInMultiWindowMode) return@remember null
                @Suppress("DEPRECATION")
                Point().also { activity.windowManager.defaultDisplay.getSize(it) }
            }
            if (dimensions.x <= 0 || dimensions.y <= 0) null else BackgroundRoundClip(
                dimensions.x / 2f, dimensions.y / 2f, minOf(dimensions.x, dimensions.y) / 2f)
        } catch (_: RuntimeException) { null }
    }
}

private fun queueIssueText(issue: QueuePlaybackIssue): Int = when (issue) {
    QueuePlaybackIssue.BUSY -> R.string.playback_queue_busy
    QueuePlaybackIssue.CONFLICT -> R.string.playback_queue_conflict
    QueuePlaybackIssue.VIEW_EXPIRED -> R.string.library_view_expired
    QueuePlaybackIssue.SOURCE_CHANGED -> R.string.library_source_changed
    QueuePlaybackIssue.CONTENT_UNKNOWN -> R.string.library_content_unknown
    QueuePlaybackIssue.NOT_READY -> R.string.playback_queue_not_ready
    QueuePlaybackIssue.CLOSED -> R.string.playback_queue_closed
    QueuePlaybackIssue.STORAGE_FULL -> R.string.playback_storage_full
    QueuePlaybackIssue.STORAGE_UNAVAILABLE -> R.string.playback_storage_unavailable
    QueuePlaybackIssue.RECOVERY_REQUIRED -> R.string.playback_recovery_required
    QueuePlaybackIssue.SOURCE_UNSUPPORTED -> R.string.playback_source_unsupported
    QueuePlaybackIssue.FORMAT_CONTAINER_UNSUPPORTED -> R.string.formats_error_container
    QueuePlaybackIssue.FORMAT_ENCODING_UNSUPPORTED -> R.string.formats_error_encoding
    QueuePlaybackIssue.FORMAT_CAPABILITY_EXCEEDED -> R.string.formats_error_parameters
    QueuePlaybackIssue.FORMAT_ENCRYPTED -> R.string.formats_error_encrypted
    QueuePlaybackIssue.FORMAT_INPUT_LIMIT -> R.string.formats_error_input_limit
    QueuePlaybackIssue.FORMAT_POWER_RESTRICTED -> R.string.formats_error_low_power
    QueuePlaybackIssue.LOCATION_MISSING -> R.string.playback_location_missing
    QueuePlaybackIssue.PERMISSION_DENIED -> R.string.playback_permission_denied
    QueuePlaybackIssue.FILE_MISSING -> R.string.playback_file_missing
    QueuePlaybackIssue.SOURCE_DAMAGED -> R.string.playback_source_damaged
    QueuePlaybackIssue.SOURCE_UNAVAILABLE -> R.string.playback_source_unavailable
    QueuePlaybackIssue.SOURCE_READ_TIMEOUT -> R.string.cue_read_timeout
    QueuePlaybackIssue.OUTPUT_ERROR -> R.string.playback_output_error
    QueuePlaybackIssue.NETWORK_UNAVAILABLE -> R.string.online_network_unavailable
    QueuePlaybackIssue.NETWORK_TIMEOUT -> R.string.online_network_timeout
    QueuePlaybackIssue.NETWORK_CERTIFICATE -> R.string.online_certificate_error
    QueuePlaybackIssue.NETWORK_RATE_LIMITED -> R.string.online_rate_limited
    QueuePlaybackIssue.LOGIN_REQUIRED -> R.string.online_login_required
    QueuePlaybackIssue.SESSION_UNAVAILABLE -> R.string.online_session_unavailable
    QueuePlaybackIssue.LOCAL_ONLY_ONLINE_SKIPPED -> R.string.playback_local_only_skipped_online
    QueuePlaybackIssue.RESOURCE_UNAVAILABLE -> R.string.online_resource_unavailable
    QueuePlaybackIssue.RESOURCE_AUTH_REQUIRED -> R.string.online_resource_auth_required
    QueuePlaybackIssue.RESOURCE_INVALID -> R.string.online_resource_invalid
    QueuePlaybackIssue.RESOURCE_EXPIRED -> R.string.online_resource_expired
    QueuePlaybackIssue.RESOURCE_REDIRECT -> R.string.online_redirect_limit
    QueuePlaybackIssue.RESOURCE_RETRY_EXHAUSTED -> R.string.online_retry_limit
    QueuePlaybackIssue.STREAM_STALLED -> R.string.online_stream_stalled
}

private fun accessText(access: ProbeAccess): Int = when (access) {
    ProbeAccess.TEMPORARY -> R.string.probe_access_temporary
    ProbeAccess.PERSISTED -> R.string.probe_access_persisted
    ProbeAccess.MEDIA_PERMISSION -> R.string.probe_access_media
    ProbeAccess.PERSISTENCE_REJECTED -> R.string.probe_access_rejected
}

private fun playbackText(playback: ProbePlaybackState): Int = when {
    playback.hasError -> R.string.probe_playback_failed
    !playback.isConnected -> R.string.probe_connecting
    !playback.hasMedia -> R.string.watch_choose_music
    playback.playbackState == Player.STATE_BUFFERING -> R.string.probe_buffering
    playback.playbackState == Player.STATE_ENDED -> R.string.probe_ended
    playback.isPlaying -> R.string.probe_playing
    else -> R.string.probe_paused
}

private fun noticeText(notice: ProbeNotice): Int = when (notice) {
    ProbeNotice.READING -> R.string.probe_reading
    ProbeNotice.READY -> R.string.probe_read_ready
    ProbeNotice.CANCELLED -> R.string.probe_cancelled
    ProbeNotice.TIMEOUT -> R.string.probe_timeout
    ProbeNotice.NO_DOCUMENT_PICKER -> R.string.probe_no_document_picker
    ProbeNotice.NO_TREE_PICKER -> R.string.probe_no_tree_picker
    ProbeNotice.PERMISSION_DENIED -> R.string.probe_permission_denied
    ProbeNotice.CONNECTION_FAILED -> R.string.probe_connection_failed
    ProbeNotice.COMMAND_REJECTED -> R.string.probe_command_rejected
    ProbeNotice.BACKGROUND_START_DENIED -> R.string.probe_background_start_denied
}

private fun fileIssueText(issue: ProbeFileIssue): Int = when (issue) {
    ProbeFileIssue.PERMISSION_DENIED -> R.string.probe_permission_denied
    ProbeFileIssue.INVALID_URI -> R.string.probe_invalid_uri
    ProbeFileIssue.UNREADABLE_FILE -> R.string.probe_unreadable_file
    ProbeFileIssue.NOT_AUDIO -> R.string.probe_not_audio
    ProbeFileIssue.SOURCE_UNAVAILABLE -> R.string.probe_source_unavailable
    ProbeFileIssue.SOURCE_BUSY -> R.string.probe_source_busy
}

internal fun elapsedTime(positionMs: Long): String {
    val totalSeconds = positionMs.coerceAtLeast(0L) / 1000L
    return String.format(Locale.ROOT, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}

private fun validAddressSyntax(address: String): Boolean {
    return try {
        val uri = URI(address.trim())
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null
    } catch (_: URISyntaxException) {
        false
    }
}
