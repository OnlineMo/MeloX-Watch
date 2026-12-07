package io.github.onlinemo.meloxwatch.ui

/** 页面恢复只恢复导航；播放恢复仍由唯一会话按暂停契约处理。 */
internal fun restoredProbePage(name: String?): ProbePage =
    ProbePage.entries.firstOrNull { it.name == name } ?: ProbePage.PLAYBACK

internal fun ProbePage.showsPlaybackMetadata(): Boolean = when (this) {
    ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.PLAYBACK_DETAILS -> true
    else -> false
}

internal fun ProbePage.isPreferencesEditorPage(): Boolean = this in setOf(ProbePage.SETTINGS_AUDIO,
    ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS, ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_LIBRARY,
    ProbePage.SETTINGS_DATA)

internal fun ProbePage.isSettingsRoute(): Boolean = this in setOf(ProbePage.SETTINGS,
    ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_APPEARANCE, ProbePage.SETTINGS_LYRICS,
    ProbePage.SETTINGS_LIBRARY, ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_DATA,
    ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS, ProbePage.SETTINGS_BATTERY)

/** Fixed return records preserve entry relationships without a player, runtime binding or growing stack. */
internal data class ProbeNavigationBookmarks(
    val menuReturn: ProbePage = ProbePage.PLAYBACK,
    val controlReturn: ProbePage = ProbePage.PLAYBACK,
    val lyricsReturn: ProbePage = ProbePage.LYRICS,
    /** 仅保留旧快照字段的解码兼容；编辑页不再更新共享返回记录。 */
    val settingsReturn: ProbePage = ProbePage.SETTINGS,
    val detailsReturn: ProbePage = ProbePage.PLAYBACK,
    val libraryReturn: ProbePage = ProbePage.HOME,
    val playlistsReturn: ProbePage = ProbePage.HOME,
    val toolsReturn: ProbePage = ProbePage.HOME,
    val queueReturn: ProbePage = ProbePage.PLAYBACK,
    val onlineReturn: ProbePage = ProbePage.HOME,
    val appearanceReturn: ProbePage = ProbePage.SETTINGS,
    val dspReturn: ProbePage = ProbePage.SETTINGS,
    val metingReturn: ProbePage = ProbePage.SETTINGS,
    val lyricsDisplayReturn: ProbePage = ProbePage.LYRICS_OPTIONS,
    val audioSettingsReturn: ProbePage = ProbePage.SETTINGS_PLAYER,
    val playbackSettingsReturn: ProbePage = ProbePage.SETTINGS_PLAYER,
    val controlsSettingsReturn: ProbePage = ProbePage.SETTINGS_PLAYER,
    val fontsReturn: ProbePage = ProbePage.LYRICS_OPTIONS,
) {
    fun openMenu(from: ProbePage): ProbeNavigationBookmarks =
        if (from == ProbePage.HOME) this else copy(menuReturn = from)

    fun entering(from: ProbePage, to: ProbePage): ProbeNavigationBookmarks {
        if (from == to) return this
        return when {
            to == ProbePage.QUEUE -> copy(queueReturn = if (from == ProbePage.SETTINGS_PLAYBACK) from else ProbePage.PLAYBACK)
            to in CONTROL_PAGES && from in CONTROL_PARENTS -> copy(controlReturn = from)
            to == ProbePage.LYRICS_OPTIONS && from in LYRICS_PARENTS -> copy(lyricsReturn = from)
            to == ProbePage.SETTINGS_AUDIO && from in PLAYER_SETTINGS_PARENTS -> copy(audioSettingsReturn = from)
            to == ProbePage.SETTINGS_PLAYBACK && from in PLAYER_SETTINGS_PARENTS -> copy(playbackSettingsReturn = from)
            to == ProbePage.SETTINGS_CONTROLS && from in PLAYER_SETTINGS_PARENTS -> copy(controlsSettingsReturn = from)
            to == ProbePage.APPEARANCE && from in APPEARANCE_PARENTS -> copy(appearanceReturn = from)
            to == ProbePage.DSP && from in SETTINGS_PARENTS -> copy(dspReturn = from)
            to == ProbePage.METING && from in SETTINGS_PARENTS -> copy(metingReturn = from)
            to == ProbePage.LYRICS_SETTINGS && from in LYRICS_DISPLAY_PARENTS -> copy(lyricsDisplayReturn = from)
            to == ProbePage.LYRICS_FONTS && from in LYRICS_FONTS_PARENTS -> copy(fontsReturn = from)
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
        ProbePage.LYRICS_SETTINGS -> lyricsDisplayReturn
        ProbePage.LYRICS_FONTS -> fontsReturn
        ProbePage.SETTINGS_AUDIO -> audioSettingsReturn
        ProbePage.SETTINGS_PLAYBACK -> playbackSettingsReturn
        ProbePage.SETTINGS_CONTROLS -> controlsSettingsReturn
        ProbePage.APPEARANCE -> appearanceReturn
        ProbePage.DSP -> dspReturn
        ProbePage.METING -> metingReturn
        ProbePage.PLAYBACK_DETAILS -> detailsReturn
        ProbePage.LISTEN_NOW, ProbePage.SEARCH, ProbePage.RADIO -> ProbePage.HOME
        ProbePage.ONLINE -> onlineReturn
        ProbePage.LIBRARY -> libraryReturn
        ProbePage.PLAYLISTS -> playlistsReturn
        in SETTINGS_GROUPS -> ProbePage.SETTINGS
        in TOOL_PAGES -> toolsReturn
        in CONTROL_PAGES -> controlReturn
        else -> ProbePage.HOME
    }

    companion object {
        private val CONTROL_PAGES = setOf(ProbePage.SEEK, ProbePage.VOLUME, ProbePage.OUTPUT, ProbePage.SLEEP_TIMER,
            ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP)
        private val CONTROL_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS,
            ProbePage.PLAYBACK_DETAILS, ProbePage.LYRICS_OPTIONS, ProbePage.SETTINGS,
            ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK)
        private val LYRICS_PARENTS = setOf(ProbePage.LYRICS, ProbePage.PLAYBACK,
            ProbePage.PLAYBACK_ACTIONS, ProbePage.SETTINGS, ProbePage.SETTINGS_LYRICS)
        private val SETTINGS_PARENTS = setOf(ProbePage.SETTINGS, ProbePage.TRANSFER,
            ProbePage.BACKUP, ProbePage.ONLINE, ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_APPEARANCE,
            ProbePage.SETTINGS_LIBRARY)
        private val APPEARANCE_PARENTS = SETTINGS_PARENTS + ProbePage.SETTINGS_CONTROLS
        private val PLAYER_SETTINGS_PARENTS = setOf(ProbePage.SETTINGS, ProbePage.SETTINGS_PLAYER)
        private val LEGACY_LYRICS_DISPLAY_PARENTS = setOf(ProbePage.LYRICS_OPTIONS, ProbePage.SETTINGS_LYRICS)
        private val LYRICS_DISPLAY_PARENTS = LEGACY_LYRICS_DISPLAY_PARENTS + ProbePage.SETTINGS
        private val LYRICS_FONTS_PARENTS = setOf(ProbePage.LYRICS_OPTIONS, ProbePage.LYRICS_SETTINGS)
        private val DETAILS_PARENTS = setOf(ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.HOME)
        private val SETTINGS_GROUPS = setOf(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_APPEARANCE,
            ProbePage.SETTINGS_LYRICS, ProbePage.SETTINGS_LIBRARY, ProbePage.SETTINGS_WATCH, ProbePage.SETTINGS_DATA, ProbePage.SETTINGS_BATTERY)
        private val LIBRARY_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS,
            ProbePage.SETTINGS_LIBRARY, ProbePage.BACKUP, ProbePage.SEARCH, ProbePage.LISTEN_NOW)
        private val ONLINE_PARENTS = setOf(ProbePage.HOME, ProbePage.LIBRARY, ProbePage.LISTEN_NOW, ProbePage.SEARCH)
        private val PLAYLISTS_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK_ACTIONS, ProbePage.LIBRARY, ProbePage.SETTINGS_LIBRARY)
        private val TOOL_PAGES = setOf(ProbePage.TRANSFER, ProbePage.BACKUP, ProbePage.HELP,
            ProbePage.DEVICE, ProbePage.INPUT, ProbePage.MEDIA, ProbePage.TREE)
        private val TOOL_PARENTS = SETTINGS_GROUPS + setOf(ProbePage.HOME, ProbePage.LIBRARY, ProbePage.SETTINGS)

        fun restore(menu: String?, control: String?, lyrics: String?, settings: String?, details: String? = null,
            library: String? = null, playlists: String? = null, tools: String? = null, queue: String? = null,
            online: String? = null, appearance: String? = null, dsp: String? = null,
            meting: String? = null, lyricsDisplay: String? = null, audioSettings: String? = null,
            playbackSettings: String? = null, controlsSettings: String? = null,
            fonts: String? = null): ProbeNavigationBookmarks =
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
                // 缺少独立键的旧状态沿用合法父页；已有坏键只退回该页默认值。
                appearanceReturn = decode(appearance ?: settings)?.takeIf { it in APPEARANCE_PARENTS } ?: ProbePage.SETTINGS,
                dspReturn = decode(dsp ?: settings)?.takeIf { it in SETTINGS_PARENTS } ?: ProbePage.SETTINGS,
                metingReturn = decode(meting ?: settings)?.takeIf { it in SETTINGS_PARENTS } ?: ProbePage.SETTINGS,
                // 旧共享 SETTINGS 默认值不能成为新增直达入口的迁移证据。
                lyricsDisplayReturn = if (lyricsDisplay == null) {
                    decode(settings)?.takeIf { it in LEGACY_LYRICS_DISPLAY_PARENTS } ?: ProbePage.LYRICS_OPTIONS
                } else {
                    decode(lyricsDisplay)?.takeIf { it in LYRICS_DISPLAY_PARENTS } ?: ProbePage.LYRICS_OPTIONS
                },
                audioSettingsReturn = decode(audioSettings)?.takeIf { it in PLAYER_SETTINGS_PARENTS } ?: ProbePage.SETTINGS_PLAYER,
                playbackSettingsReturn = decode(playbackSettings)?.takeIf { it in PLAYER_SETTINGS_PARENTS } ?: ProbePage.SETTINGS_PLAYER,
                controlsSettingsReturn = decode(controlsSettings)?.takeIf { it in PLAYER_SETTINGS_PARENTS } ?: ProbePage.SETTINGS_PLAYER,
                fontsReturn = decode(fonts)?.takeIf { it in LYRICS_FONTS_PARENTS } ?: ProbePage.LYRICS_OPTIONS,
            )

        private fun decode(name: String?): ProbePage? = ProbePage.entries.firstOrNull { it.name == name }
    }
}
