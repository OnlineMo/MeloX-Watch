package io.github.onlinemo.meloxwatch.ui

/** 页面恢复只恢复导航；播放恢复仍由唯一会话按暂停契约处理。 */
internal fun restoredProbePage(name: String?): ProbePage =
    ProbePage.entries.firstOrNull { it.name == name } ?: ProbePage.PLAYBACK

internal fun ProbePage.showsPlaybackMetadata(): Boolean = when (this) {
    ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.PLAYBACK_DETAILS -> true
    else -> false
}

internal fun ProbePage.isPreferencesEditorPage(): Boolean = this in setOf(ProbePage.SETTINGS_AUDIO,
    ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS, ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_LIBRARY)

internal fun ProbePage.isSettingsRoute(): Boolean = this in setOf(ProbePage.SETTINGS,
    ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_APPEARANCE, ProbePage.SETTINGS_LYRICS,
    ProbePage.SETTINGS_LIBRARY, ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_DATA,
    ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS)

/** Fixed return records preserve entry relationships without a player, runtime binding or growing stack. */
internal data class ProbeNavigationBookmarks(
    val menuReturn: ProbePage = ProbePage.PLAYBACK,
    val controlReturn: ProbePage = ProbePage.PLAYBACK,
    val lyricsReturn: ProbePage = ProbePage.LYRICS,
    val settingsReturn: ProbePage = ProbePage.SETTINGS,
    val detailsReturn: ProbePage = ProbePage.PLAYBACK,
    val libraryReturn: ProbePage = ProbePage.HOME,
    val playlistsReturn: ProbePage = ProbePage.HOME,
    val toolsReturn: ProbePage = ProbePage.HOME,
    val queueReturn: ProbePage = ProbePage.PLAYBACK,
    val onlineReturn: ProbePage = ProbePage.HOME,
) {
    fun openMenu(from: ProbePage): ProbeNavigationBookmarks =
        if (from == ProbePage.HOME) this else copy(menuReturn = from)

    fun entering(from: ProbePage, to: ProbePage): ProbeNavigationBookmarks {
        if (from == to) return this
        return when {
            to == ProbePage.QUEUE -> copy(queueReturn = if (from == ProbePage.SETTINGS_PLAYBACK) from else ProbePage.PLAYBACK)
            to in CONTROL_PAGES && from in CONTROL_PARENTS -> copy(controlReturn = from)
            to == ProbePage.LYRICS_OPTIONS && from in LYRICS_PARENTS -> copy(lyricsReturn = from)
            to in SETTINGS_PAGES && from in SETTINGS_PARENTS -> copy(settingsReturn = from)
            to == ProbePage.PLAYBACK_DETAILS && from in DETAILS_PARENTS -> copy(detailsReturn = from)
            to == ProbePage.ONLINE -> copy(onlineReturn = from.takeIf { it in ONLINE_PARENTS } ?: ProbePage.HOME)
            to == ProbePage.LIBRARY -> copy(libraryReturn = from.takeIf { it in LIBRARY_PARENTS } ?: ProbePage.HOME)
            to == ProbePage.PLAYLISTS -> copy(playlistsReturn = from.takeIf { it in PLAYLISTS_PARENTS } ?: ProbePage.HOME)
            to in TOOL_PAGES -> copy(toolsReturn = from.takeIf { it in TOOL_PARENTS } ?: ProbePage.HOME)
            else -> this
        }
    }

    fun parentOf(page: ProbePage): ProbePage = when (page) {
        ProbePage.HOME -> menuReturn
        ProbePage.QUEUE -> queueReturn
        ProbePage.LYRICS, ProbePage.PLAYBACK_ACTIONS -> ProbePage.PLAYBACK
        ProbePage.LYRICS_OPTIONS -> lyricsReturn
        ProbePage.PLAYBACK_DETAILS -> detailsReturn
        ProbePage.ONLINE -> onlineReturn
        ProbePage.LIBRARY -> libraryReturn
        ProbePage.PLAYLISTS -> playlistsReturn
        in SETTINGS_GROUPS -> ProbePage.SETTINGS
        ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS -> ProbePage.SETTINGS_PLAYER
        in TOOL_PAGES -> toolsReturn
        in CONTROL_PAGES -> controlReturn
        in SETTINGS_PAGES -> settingsReturn
        else -> ProbePage.HOME
    }

    companion object {
        private val CONTROL_PAGES = setOf(ProbePage.SEEK, ProbePage.VOLUME, ProbePage.SLEEP_TIMER,
            ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP)
        private val CONTROL_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS,
            ProbePage.PLAYBACK_DETAILS, ProbePage.LYRICS_OPTIONS, ProbePage.SETTINGS,
            ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK)
        private val LYRICS_PARENTS = setOf(ProbePage.LYRICS, ProbePage.PLAYBACK,
            ProbePage.PLAYBACK_ACTIONS, ProbePage.SETTINGS, ProbePage.SETTINGS_LYRICS)
        private val SETTINGS_PAGES = setOf(ProbePage.DSP, ProbePage.APPEARANCE, ProbePage.METING)
        private val SETTINGS_PARENTS = setOf(ProbePage.SETTINGS, ProbePage.TRANSFER,
            ProbePage.BACKUP, ProbePage.ONLINE, ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_APPEARANCE,
            ProbePage.SETTINGS_LIBRARY)
        private val DETAILS_PARENTS = setOf(ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.HOME)
        private val SETTINGS_GROUPS = setOf(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_APPEARANCE,
            ProbePage.SETTINGS_LYRICS, ProbePage.SETTINGS_LIBRARY, ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_DATA)
        private val LIBRARY_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS,
            ProbePage.SETTINGS_LIBRARY, ProbePage.BACKUP)
        private val ONLINE_PARENTS = setOf(ProbePage.HOME, ProbePage.LIBRARY)
        private val PLAYLISTS_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK_ACTIONS, ProbePage.LIBRARY, ProbePage.SETTINGS_LIBRARY)
        private val TOOL_PAGES = setOf(ProbePage.TRANSFER, ProbePage.BACKUP, ProbePage.HELP,
            ProbePage.DEVICE, ProbePage.INPUT, ProbePage.MEDIA, ProbePage.TREE)
        private val TOOL_PARENTS = SETTINGS_GROUPS + setOf(ProbePage.HOME, ProbePage.LIBRARY)

        fun restore(menu: String?, control: String?, lyrics: String?, settings: String?, details: String? = null,
            library: String? = null, playlists: String? = null, tools: String? = null, queue: String? = null,
            online: String? = null): ProbeNavigationBookmarks =
            ProbeNavigationBookmarks(
                menuReturn = decode(menu)?.takeUnless { it == ProbePage.HOME } ?: ProbePage.PLAYBACK,
                controlReturn = decode(control)?.takeIf { it in CONTROL_PARENTS } ?: ProbePage.PLAYBACK,
                lyricsReturn = decode(lyrics)?.takeIf { it in LYRICS_PARENTS } ?: ProbePage.LYRICS,
                settingsReturn = decode(settings)?.takeIf { it in SETTINGS_PARENTS } ?: ProbePage.SETTINGS,
                detailsReturn = decode(details)?.takeIf { it in DETAILS_PARENTS } ?: ProbePage.PLAYBACK,
                libraryReturn = decode(library)?.takeIf { it in LIBRARY_PARENTS } ?: ProbePage.HOME,
                playlistsReturn = decode(playlists)?.takeIf { it in PLAYLISTS_PARENTS } ?: ProbePage.HOME,
                toolsReturn = decode(tools)?.takeIf { it in TOOL_PARENTS } ?: ProbePage.HOME,
                queueReturn = decode(queue)?.takeIf { it in setOf(ProbePage.PLAYBACK, ProbePage.SETTINGS_PLAYBACK) } ?: ProbePage.PLAYBACK,
                onlineReturn = decode(online)?.takeIf { it in ONLINE_PARENTS } ?: ProbePage.HOME,
            )

        private fun decode(name: String?): ProbePage? = ProbePage.entries.firstOrNull { it.name == name }
    }
}
