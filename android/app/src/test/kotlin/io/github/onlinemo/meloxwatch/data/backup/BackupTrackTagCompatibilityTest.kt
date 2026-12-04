package io.github.onlinemo.meloxwatch.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupTrackTagCompatibilityTest {
    @Test fun oldTrackRecordsWithOrWithoutCueKeepExactBytesAndNeverInventTagOrDisplayFields() {
        val oldHeader = BackupHeader(exportId = stableUuid("legacy-tag-backup"), sourceDatabaseVersion = 11,
            scopes = setOf(BackupScope.LIBRARY), createdEpochMs = BackupTestFixtures.EPOCH_MS)
        val headerBytes = BackupJsonCodec.header(oldHeader)
        assertArrayEquals(headerBytes, BackupJsonCodec.header(BackupJsonCodec.readHeader(headerBytes)))
        assertEquals(11, BackupJsonCodec.readHeader(headerBytes).sourceDatabaseVersion)
        val old = BackupTestFixtures.track("legacy-tag-track", 1L)
        for (record in listOf(old, BackupRecord(old.kind, old.key, old.values + ("cueReference" to BackupCell.Null)))) {
            val raw = BackupJsonCodec.record(record)
            val decoded = BackupJsonCodec.readRecord(raw)
            assertArrayEquals(raw, BackupJsonCodec.record(decoded))
            assertEquals(record.values.keys, decoded.values.keys)
            for (field in TRACK_TAG_EXTENSION_FIELDS) assertNull(decoded.trackExtensionText(field))
        }
    }

    @Test fun newTrackExtensionsAreCompleteBoundedAndTypedWhileUnknownAndPartialFieldsAreRejected() {
        val old = BackupTestFixtures.track("extended-tag-track", 2L)
        val extensions = mapOf("year" to BackupCell.Text("2026-12-05"), "genre" to BackupCell.Text("声乐"),
            "displayTitleOverride" to BackupCell.Text("Display title"))
        val record = BackupRecord(old.kind, old.key, old.values + extensions)
        val raw = BackupJsonCodec.record(record)
        assertArrayEquals(raw, BackupJsonCodec.record(BackupJsonCodec.readRecord(raw)))
        for ((field, value) in extensions) assertEquals(value, BackupJsonCodec.readRecord(raw).values[field])
        val invalid = listOf(record.values - "genre", record.values + ("year" to BackupCell.Integer(2026)),
            record.values + ("genre" to BackupCell.Text("x".repeat(4097))),
            record.values + ("displayTitleOverride" to BackupCell.Text(" ")),
            record.values + ("displayTitleOverride" to BackupCell.Text("Bad\nName")),
            record.values + ("unknownTag" to BackupCell.Null))
        for (values in invalid) assertEquals(BackupIssue.INVALID_INPUT, assertThrows(BackupException::class.java) {
            BackupJsonCodec.record(BackupRecord(record.kind, record.key, values))
        }.issue)
    }
}
