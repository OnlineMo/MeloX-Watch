package io.github.onlinemo.meloxwatch.data.formats

import android.content.Context
import android.util.AtomicFile
import io.github.onlinemo.meloxwatch.data.about.AppVersion
import io.github.onlinemo.meloxwatch.data.network.JsonArray
import io.github.onlinemo.meloxwatch.data.network.JsonBounds
import io.github.onlinemo.meloxwatch.data.network.JsonNull
import io.github.onlinemo.meloxwatch.data.network.JsonNumber
import io.github.onlinemo.meloxwatch.data.network.JsonObject
import io.github.onlinemo.meloxwatch.data.network.JsonText
import io.github.onlinemo.meloxwatch.data.network.JsonValue
import io.github.onlinemo.meloxwatch.data.network.NetworkException
import io.github.onlinemo.meloxwatch.data.network.StrictJson
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class AudioFormatObservationIssue { INVALID_DATA, NEWER_SCHEMA, IO }
internal class AudioFormatObservationException(val issue: AudioFormatObservationIssue) : IOException(issue.name)

/** 独立的私有观察记录，构造不访问文件；损坏或较新版本不会被下一次播放覆盖。 */
internal class AudioFormatObservationStore(context: Context) {
    private val application = context.applicationContext
    private val base: File get() = File(checkNotNull(application.noBackupFilesDir), FILE_NAME)

    suspend fun read(): List<AudioFormatObservation> = withContext(Dispatchers.IO) {
        operations.withLock { ioOperation { readLocked() } }
    }

    suspend fun record(observation: AudioFormatObservation) = withContext(Dispatchers.IO) {
        operations.withLock {
            ioOperation {
                val current = readLocked()
                val index = current.indexOfFirst { it.sameCombination(observation) }
                val next = if (index >= 0) {
                    val previous = current[index]
                    if (previous.stage == AudioFormatObservationStage.PLAYBACK_STATE_OBSERVED ||
                        previous.stage == observation.stage) return@ioOperation
                    current.toMutableList().also { it[index] = observation }
                } else (current + observation).takeLast(MAX_OBSERVATIONS)
                writeLocked(next)
            }
        }
    }

    private suspend fun readLocked(): List<AudioFormatObservation> {
        val file = base
        if (!file.exists() && !File(file.path + ".bak").exists()) return emptyList()
        val context = currentCoroutineContext()
        return decode(readBytes(file) { context.ensureActive() }) { context.ensureActive() }
    }

    private suspend fun writeLocked(observations: List<AudioFormatObservation>) {
        val context = currentCoroutineContext()
        val bytes = StrictJson.encode(JsonObject(mapOf(
            "schema_version" to number(1),
            "observations" to JsonArray(observations.map(::observationJson)),
        )), MAX_BYTES) { context.ensureActive() }
        context.ensureActive()
        // 开始原子写入后完整结清这一份有界记录，再交还取消；不留下未知 writer 或重试任务。
        withContext(NonCancellable) {
            val file = base
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            var finished = false
            try {
                output.write(bytes)
                atomic.finishWrite(output)
                finished = true
                if (!readBytes(file).contentEquals(bytes)) throw AudioFormatObservationException(AudioFormatObservationIssue.IO)
            } catch (failure: Throwable) {
                if (!finished) {
                    try { atomic.failWrite(output) }
                    catch (_: IOException) { }
                }
                throw failure
            }
        }
    }

    private fun readBytes(file: File, checkCancelled: () -> Unit = {}): ByteArray = AtomicFile(file).openRead().use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            checkCancelled()
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - output.size() + 1))
            if (count < 0) break
            if (count == 0 || output.size() + count > MAX_BYTES) invalid()
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }

    private fun decode(bytes: ByteArray, checkCancelled: () -> Unit): List<AudioFormatObservation> {
        val root = StrictJson.decode(bytes,
            JsonBounds(MAX_BYTES, depth = 5, nodes = 1024, stringChars = 64, members = MAX_OBSERVATIONS),
            checkCancelled) as? JsonObject ?: invalid()
        val schema = integer(root["schema_version"])
        if (schema > 1) throw AudioFormatObservationException(AudioFormatObservationIssue.NEWER_SCHEMA)
        if (schema != 1L) invalid()
        objectNode(root, setOf("schema_version", "observations"))
        val records = (root["observations"] as? JsonArray)?.values ?: invalid()
        if (records.size > MAX_OBSERVATIONS) invalid()
        val observations = records.map(::observation)
        observations.forEachIndexed { index, observed ->
            if (observations.take(index).any { it.sameCombination(observed) }) invalid()
        }
        return observations
    }

    private fun observation(value: JsonValue): AudioFormatObservation {
        val record = objectNode(value, setOf("parameters", "environment", "stage", "contract_version", "device_acceptance_version"))
        val parameters = objectNode(record["parameters"], setOf("container", "encoding", "profile", "sample_rate",
            "bits_per_sample", "channels", "pcm_sample_rate", "pcm_bits_per_sample"))
        val environment = objectNode(record["environment"], setOf("build", "api", "abi", "backend", "route", "apk_sha256"))
        val build = objectNode(environment["build"], setOf("name", "code"))
        val contract = int(record["contract_version"])
        if (contract > 1) throw AudioFormatObservationException(AudioFormatObservationIssue.NEWER_SCHEMA)
        return AudioFormatObservation(
            AudioFormatParameters(enumValue(parameters["container"]), enumValue(parameters["encoding"]), enumValue(parameters["profile"]),
                nullableInt(parameters["sample_rate"]), nullableInt(parameters["bits_per_sample"]), nullableInt(parameters["channels"]),
                nullableInt(parameters["pcm_sample_rate"]), nullableInt(parameters["pcm_bits_per_sample"])),
            AudioFormatEnvironment(AppVersion(text(build["name"]), integer(build["code"])), int(environment["api"]),
                enumValue(environment["abi"]), enumValue<PlaybackBackendKind>(environment["backend"]), enumValue(environment["route"]),
                nullableText(environment["apk_sha256"])),
            enumValue(record["stage"]), contract, int(record["device_acceptance_version"]),
        )
    }

    private fun observationJson(observation: AudioFormatObservation): JsonObject {
        val parameters = observation.parameters
        val environment = observation.environment
        return JsonObject(mapOf(
            "parameters" to JsonObject(mapOf(
                "container" to JsonText(parameters.container.name), "encoding" to JsonText(parameters.encoding.name),
                "profile" to JsonText(parameters.profile.name), "sample_rate" to nullableNumber(parameters.sampleRate),
                "bits_per_sample" to nullableNumber(parameters.bitsPerSample), "channels" to nullableNumber(parameters.channels),
                "pcm_sample_rate" to nullableNumber(parameters.pcmSampleRate), "pcm_bits_per_sample" to nullableNumber(parameters.pcmBitsPerSample),
            )),
            "environment" to JsonObject(mapOf(
                "build" to JsonObject(mapOf("name" to JsonText(environment.build.name), "code" to number(environment.build.code))),
                "api" to number(environment.api), "abi" to JsonText(environment.abi.name),
                "backend" to JsonText(environment.backend.name), "route" to JsonText(environment.route.name),
                "apk_sha256" to (environment.apkSha256?.let(::JsonText) ?: JsonNull),
            )),
            "stage" to JsonText(observation.stage.name), "contract_version" to number(observation.contractVersion),
            "device_acceptance_version" to number(observation.deviceAcceptanceVersion),
        ))
    }

    private suspend fun <T> ioOperation(operation: suspend () -> T): T = try { operation() }
    catch (failure: CancellationException) { throw failure }
    catch (failure: AudioFormatObservationException) { throw failure }
    catch (_: NetworkException) { invalid() }
    catch (_: IllegalArgumentException) { invalid() }
    catch (_: IllegalStateException) { throw AudioFormatObservationException(AudioFormatObservationIssue.IO) }
    catch (_: SecurityException) { throw AudioFormatObservationException(AudioFormatObservationIssue.IO) }
    catch (_: IOException) { throw AudioFormatObservationException(AudioFormatObservationIssue.IO) }

    private fun objectNode(value: JsonValue?, fields: Set<String>): JsonObject =
        (value as? JsonObject)?.takeIf { it.fields.keys == fields } ?: invalid()

    private fun text(value: JsonValue?): String = (value as? JsonText)?.value ?: invalid()
    private inline fun <reified T : Enum<T>> enumValue(value: JsonValue?): T =
        enumValues<T>().firstOrNull { it.name == text(value) } ?: invalid()

    private fun integer(value: JsonValue?): Long {
        val raw = (value as? JsonNumber)?.value ?: invalid()
        val number = raw.toLongOrNull() ?: invalid()
        if (raw != number.toString()) invalid()
        return number
    }

    private fun int(value: JsonValue?): Int = integer(value).let {
        if (it !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) invalid()
        it.toInt()
    }

    private fun nullableInt(value: JsonValue?): Int? = if (value === JsonNull) null else int(value)
    private fun nullableText(value: JsonValue?): String? = if (value === JsonNull) null else text(value)
    private fun nullableNumber(value: Int?): JsonValue = value?.let(::number) ?: JsonNull
    private fun number(value: Int): JsonNumber = number(value.toLong())
    private fun number(value: Long): JsonNumber = JsonNumber(value.toString())
    private fun invalid(): Nothing = throw AudioFormatObservationException(AudioFormatObservationIssue.INVALID_DATA)

    companion object {
        const val MAX_OBSERVATIONS = 32
        const val MAX_BYTES = 32 * 1024
        const val FILE_NAME = "audio-format-observations-v1.json"
        // 多个可见读者复用同一进程锁；不以私有目录路径建立额外身份或缓存。
        private val operations = Mutex()
    }
}
