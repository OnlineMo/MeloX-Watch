package io.github.onlinemo.meloxwatch.data.library.relink

import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.local.LocalMetadataReader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The same bounded provider/metadata path validates an explicit selection before index publication. */
internal class LocalRelinkTargetVerifier(
    private val sources: AndroidLocalSources,
    private val metadata: LocalMetadataReader,
) {
    suspend fun verify(expected: LocalRelinkInput): LocalRelinkInput {
        val source = expected.observation.source
        if (source.kind !in setOf(LocalSourceKind.DOCUMENT, LocalSourceKind.TREE) || expected.observation.root.directory) {
            throw SourceReadException(SourceReadIssue.NOT_AUDIO)
        }
        val observed = sources.observe(source)
        if (observed.identity != expected.observation.identity || observed.source != source ||
            observed.access != expected.observation.access) throw SourceReadException(SourceReadIssue.SOURCE_CHANGED)
        sources.verifyObservedCandidate(source, expected.observation.root)
        sources.verifyObservedCandidate(source, observed.root)
        val before = metadata.contentToken(observed.root)
        if (expected.verifiedContentToken != null && before != expected.verifiedContentToken) {
            throw SourceReadException(SourceReadIssue.SOURCE_CHANGED)
        }
        val actual = metadata.read(observed.root)
        if (actual != expected.metadata) throw SourceReadException(SourceReadIssue.SOURCE_CHANGED)
        sources.verifyObservedCandidate(source, observed.root)
        if (before != null && metadata.contentToken(observed.root) != before) {
            throw SourceReadException(SourceReadIssue.SOURCE_CHANGED)
        }
        val after = sources.observe(source)
        if (after != observed) throw SourceReadException(SourceReadIssue.SOURCE_CHANGED)
        currentCoroutineContext().ensureActive()
        return LocalRelinkInput(observed, actual, before)
    }
}
