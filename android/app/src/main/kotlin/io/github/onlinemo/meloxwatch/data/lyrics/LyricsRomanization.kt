package io.github.onlinemo.meloxwatch.data.lyrics

enum class LyricsRomanizationOrigin { NETEASE_ROMALRC }

/** Source-provided pronunciation remains separate from translation; matching never generates text. */
class LyricsRomanization internal constructor(
    val origin: LyricsRomanizationOrigin,
    private val matched: LyricsTranslation,
) {
    val primaryDocumentId: String get() = matched.primaryDocumentId
    val romanizationDocumentId: String get() = matched.translationDocumentId
    val size: Int get() = matched.size
    val diagnostics: LyricsTranslationDiagnostics get() = matched.diagnostics
    val accountedResidentBytes: Long get() = matched.accountedResidentBytes + WRAPPER_ALLOWANCE_BYTES

    fun line(primaryIndex: Int, primaryDocumentId: String, enabled: Boolean = true): LyricsTimedLine? =
        matched.line(primaryIndex, primaryDocumentId, enabled)

    internal companion object { const val WRAPPER_ALLOWANCE_BYTES = 128L }
}
