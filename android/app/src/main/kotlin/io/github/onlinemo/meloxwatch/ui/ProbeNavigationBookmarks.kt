package io.github.onlinemo.meloxwatch.ui

/** 页面恢复只恢复导航；播放恢复仍由唯一会话按暂停契约处理。 */
internal fun restoredProbePage(name: String?): ProbePage =
    ProbePage.entries.firstOrNull { it.name == name } ?: ProbePage.PLAYBACK

internal fun ProbePage.showsPlaybackMetadata(): Boolean = when (this) {
    ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.PLAYBACK_DETAILS -> true
    else -> false
}

/** 固定五个返回记录保存入口关系；不保存播放器、运行时绑定或可增长的页面栈。 */
internal data class ProbeNavigationBookmarks(
    val menuReturn: ProbePage = ProbePage.PLAYBACK,
    val controlReturn: ProbePage = ProbePage.PLAYBACK,
    val lyricsReturn: ProbePage = ProbePage.LYRICS,
    val settingsReturn: ProbePage = ProbePage.SETTINGS,
    val detailsReturn: ProbePage = ProbePage.PLAYBACK,
) {
    fun openMenu(from: ProbePage): ProbeNavigationBookmarks =
        if (from == ProbePage.HOME) this else copy(menuReturn = from)

    fun entering(from: ProbePage, to: ProbePage): ProbeNavigationBookmarks {
        if (from == to) return this
        return when {
            to in CONTROL_PAGES && from in CONTROL_PARENTS -> copy(controlReturn = from)
            to == ProbePage.LYRICS_OPTIONS && from in LYRICS_PARENTS -> copy(lyricsReturn = from)
            to in SETTINGS_PAGES && from in SETTINGS_PARENTS -> copy(settingsReturn = from)
            to == ProbePage.PLAYBACK_DETAILS && from in DETAILS_PARENTS -> copy(detailsReturn = from)
            else -> this
        }
    }

    fun parentOf(page: ProbePage): ProbePage = when (page) {
        ProbePage.HOME -> menuReturn
        ProbePage.QUEUE, ProbePage.LYRICS, ProbePage.PLAYBACK_ACTIONS -> ProbePage.PLAYBACK
        ProbePage.LYRICS_OPTIONS -> lyricsReturn
        ProbePage.PLAYBACK_DETAILS -> detailsReturn
        in CONTROL_PAGES -> controlReturn
        in SETTINGS_PAGES -> settingsReturn
        else -> ProbePage.HOME
    }

    companion object {
        private val CONTROL_PAGES = setOf(ProbePage.SEEK, ProbePage.VOLUME, ProbePage.SLEEP_TIMER,
            ProbePage.LOCAL_LYRICS_LOOKUP, ProbePage.LOCAL_ARTWORK_LOOKUP)
        private val CONTROL_PARENTS = setOf(ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS,
            ProbePage.PLAYBACK_DETAILS, ProbePage.LYRICS_OPTIONS, ProbePage.SETTINGS)
        private val LYRICS_PARENTS = setOf(ProbePage.LYRICS, ProbePage.PLAYBACK,
            ProbePage.PLAYBACK_ACTIONS, ProbePage.SETTINGS)
        private val SETTINGS_PAGES = setOf(ProbePage.DSP, ProbePage.APPEARANCE, ProbePage.METING)
        private val SETTINGS_PARENTS = setOf(ProbePage.SETTINGS, ProbePage.TRANSFER,
            ProbePage.BACKUP, ProbePage.ONLINE)
        private val DETAILS_PARENTS = setOf(ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS)

        fun restore(menu: String?, control: String?, lyrics: String?, settings: String?, details: String? = null): ProbeNavigationBookmarks =
            ProbeNavigationBookmarks(
                menuReturn = decode(menu)?.takeUnless { it == ProbePage.HOME } ?: ProbePage.PLAYBACK,
                controlReturn = decode(control)?.takeIf { it in CONTROL_PARENTS } ?: ProbePage.PLAYBACK,
                lyricsReturn = decode(lyrics)?.takeIf { it in LYRICS_PARENTS } ?: ProbePage.LYRICS,
                settingsReturn = decode(settings)?.takeIf { it in SETTINGS_PARENTS } ?: ProbePage.SETTINGS,
                detailsReturn = decode(details)?.takeIf { it in DETAILS_PARENTS } ?: ProbePage.PLAYBACK,
            )

        private fun decode(name: String?): ProbePage? = ProbePage.entries.firstOrNull { it.name == name }
    }
}
