package io.github.onlinemo.meloxwatch.data.formats

import android.content.Context
import android.content.ContextWrapper
import io.github.onlinemo.meloxwatch.data.about.AppVersion
import io.github.onlinemo.meloxwatch.data.network.JsonArray
import io.github.onlinemo.meloxwatch.data.network.JsonBounds
import io.github.onlinemo.meloxwatch.data.network.JsonNull
import io.github.onlinemo.meloxwatch.data.network.JsonObject
import io.github.onlinemo.meloxwatch.data.network.StrictJson
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 真实 AtomicFile 重开只验证匿名观察持久化；不提供解码、输出或设备 AC 证据。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30], manifest = Config.NONE)
class AudioFormatObservationStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test(timeout = 15_000L)
    fun buildsAndEnvironmentsStaySeparateWhileStagesOnlyIncreaseAndOldCombinationsAreBounded() = runBlocking {
        val context = isolatedContext()
        val store = AudioFormatObservationStore(context)
        val original = observation()
        store.record(original)
        val played = original.copy(stage = AudioFormatObservationStage.PLAYBACK_STATE_OBSERVED)
        store.record(played)
        store.record(original)
        assertEquals(listOf(played), AudioFormatObservationStore(context).read())
        val environments = listOf(
            original.environment.copy(build = AppVersion("0.1.0", 8)),
            original.environment.copy(build = AppVersion("0.2.0", 7)),
            original.environment.copy(api = 30),
            original.environment.copy(abi = AudioAbi.X86_64),
            original.environment.copy(backend = PlaybackBackendKind.SYSTEM_MEDIA_PLAYER),
            original.environment.copy(route = AudioOutputRoute.PERSONAL),
            original.environment.copy(apkSha256 = "a".repeat(64)),
            original.environment.copy(apkSha256 = "b".repeat(64)),
        )
        environments.forEach { store.record(original.copy(environment = it)) }
        val reopened = AudioFormatObservationStore(context).read()
        assertEquals(9, reopened.size)
        assertEquals(played, reopened.first())
        assertTrue(reopened.drop(1).all { it.stage == AudioFormatObservationStage.EXTRACTED && it.deviceAcceptanceVersion == 0 })

        repeat(40) { index -> store.record(original.copy(parameters = original.parameters.copy(sampleRate = 8_000 + index))) }
        val bounded = AudioFormatObservationStore(context).read()
        assertEquals(AudioFormatObservationStore.MAX_OBSERVATIONS, bounded.size)
        assertEquals(8_008, bounded.first().parameters.sampleRate)
        assertEquals(8_039, bounded.last().parameters.sampleRate)
        assertTrue(recordFile(context).length() <= AudioFormatObservationStore.MAX_BYTES)
    }

    @Test(timeout = 15_000L)
    fun damagedOrNewerRecordsCannotBeOverwrittenByAPlaybackObservation() = runBlocking {
        val context = isolatedContext()
        val store = AudioFormatObservationStore(context)
        store.record(observation())
        val file = recordFile(context)
        val valid = file.readText()
        val cases = listOf(
            "{\"schema_version\":2,\"observations\":[],\"new_field\":true}" to AudioFormatObservationIssue.NEWER_SCHEMA,
            valid.replace("\"schema_version\":1", "\"schema_version\":1,\"schema_version\":1") to AudioFormatObservationIssue.INVALID_DATA,
            valid.replace("\"api\":26", "\"api\":26.0") to AudioFormatObservationIssue.INVALID_DATA,
            valid.replace("\"device_acceptance_version\":0", "\"device_acceptance_version\":1") to AudioFormatObservationIssue.INVALID_DATA,
        )
        for ((record, issue) in cases) {
            val bytes = record.toByteArray(Charsets.UTF_8)
            file.writeBytes(bytes)
            fails(issue) { AudioFormatObservationStore(context).read() }
            fails(issue) { store.record(observation().copy(stage = AudioFormatObservationStage.PLAYBACK_STATE_OBSERVED)) }
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test(timeout = 15_000L)
    fun unknownParametersRemainNullAndTheRecordCannotAcquireDeviceAcceptance() = runBlocking {
        val context = isolatedContext()
        val unknown = observation().copy(parameters = AudioFormatParameters(AudioContainer.UNKNOWN, AudioEncoding.UNKNOWN))
        AudioFormatObservationStore(context).record(unknown)
        val reopened = AudioFormatObservationStore(context).read().single()
        assertEquals(unknown, reopened)
        assertNull(reopened.parameters.sampleRate)
        assertNull(reopened.parameters.bitsPerSample)
        assertNull(reopened.parameters.channels)
        assertNull(reopened.parameters.pcmSampleRate)
        assertNull(reopened.parameters.pcmBitsPerSample)
        assertNull(reopened.environment.apkSha256)
        assertEquals(0, reopened.deviceAcceptanceVersion)
        assertEquals(AudioAbi.UNKNOWN, AudioAbi.fromAndroidAbi("unknown-abi"))
        assertThrows(IllegalArgumentException::class.java) { unknown.copy(deviceAcceptanceVersion = 1) }
        assertThrows(IllegalArgumentException::class.java) { unknown.copy(contractVersion = 2) }
        assertThrows(IllegalArgumentException::class.java) { unknown.parameters.copy(channels = 0) }
        assertThrows(IllegalArgumentException::class.java) { unknown.environment.copy(apkSha256 = "A".repeat(64)) }

        val root = StrictJson.decode(recordFile(context).readBytes(), JsonBounds(AudioFormatObservationStore.MAX_BYTES)) as JsonObject
        assertEquals(setOf("schema_version", "observations"), root.fields.keys)
        val record = (root["observations"] as JsonArray).values.single() as JsonObject
        assertEquals(setOf("parameters", "environment", "stage", "contract_version", "device_acceptance_version"), record.fields.keys)
        val parameters = record["parameters"] as JsonObject
        assertEquals(setOf("container", "encoding", "profile", "sample_rate", "bits_per_sample", "channels", "pcm_sample_rate", "pcm_bits_per_sample"),
            parameters.fields.keys)
        assertTrue(parameters["sample_rate"] === JsonNull)
        val environment = record["environment"] as JsonObject
        assertEquals(setOf("build", "api", "abi", "backend", "route", "apk_sha256"), environment.fields.keys)
        assertEquals(setOf("name", "code"), (environment["build"] as JsonObject).fields.keys)
    }

    private fun observation(): AudioFormatObservation = AudioFormatObservation(
        AudioFormatParameters(AudioContainer.WAVE, AudioEncoding.PCM, AudioProfile.UNCOMPRESSED, 48_000, 16, 2),
        AudioFormatEnvironment(AppVersion("0.1.0", 7), 26, AudioAbi.ARM64_V8A, PlaybackBackendKind.MEDIA3, AudioOutputRoute.UNKNOWN),
        AudioFormatObservationStage.EXTRACTED,
    )

    private fun isolatedContext(): Context {
        val directory = temporary.newFolder()
        return object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
    }

    private fun recordFile(context: Context): File = File(context.noBackupFilesDir, AudioFormatObservationStore.FILE_NAME)

    private suspend fun fails(issue: AudioFormatObservationIssue, action: suspend () -> Any?) {
        try {
            action()
            throw AssertionError("Invalid format observations were accepted")
        } catch (failure: AudioFormatObservationException) {
            assertEquals(issue, failure.issue)
        }
    }
}
