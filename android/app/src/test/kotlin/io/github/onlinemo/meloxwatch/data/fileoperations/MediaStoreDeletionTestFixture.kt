package io.github.onlinemo.meloxwatch.data.fileoperations

import android.app.Activity
import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.app.RemoteAction
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.onlinemo.meloxwatch.data.library.LocalAudioMetadata
import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.local.LocalGrantObservation
import io.github.onlinemo.meloxwatch.data.local.LocalNodeKind
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.LocalSourceSpec
import io.github.onlinemo.meloxwatch.data.local.ObservedCandidate
import io.github.onlinemo.meloxwatch.data.local.ObservedCapability
import io.github.onlinemo.meloxwatch.data.scan.ScanCounters
import io.github.onlinemo.meloxwatch.data.scan.MetadataOutcome
import io.github.onlinemo.meloxwatch.data.scan.ScanCoverage
import io.github.onlinemo.meloxwatch.data.scan.ScanMode
import io.github.onlinemo.meloxwatch.playback.PlaybackEngineReleaseGuard
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import org.junit.Before
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** SDK30 framework/真实 Room+journal+Files/PFD；系统授权 UI 和 Linux FD 仍是宿主边界。 */
@Config(sdk = [30])
abstract class MediaStoreDeletionTestFixture : FileOperationRoomTestFixture() {
    protected lateinit var media: FixtureDeletionMediaProvider
    protected lateinit var mediaAdapter: MediaStoreOriginalDeletionAdapter
    protected val mediaCollection: Uri get() = MediaStore.Audio.Media.getContentUri("external")

    @Before fun installMediaProvider() {
        val info = ProviderInfo().apply {
            authority = MediaStore.AUTHORITY
            packageName = context.packageName
            name = FixtureDeletionMediaProvider::class.java.name
            applicationInfo = context.applicationInfo
            exported = true
        }
        media = Robolectric.buildContentProvider(FixtureDeletionMediaProvider::class.java).create(info).get()
        media.root = File(temporaryFolder.root, "media-files").also { check(it.mkdir()) }
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, media)
        mediaAdapter = MediaStoreOriginalDeletionAdapter(context)
    }

    protected fun objectId(id: Long) = "media:external:$id:${media.generation}"

    protected suspend fun scanMedia(vararg ids: Long, sourceId: String = "media-delete-fixture") {
        source = library.registerSource(LocalSourceSpec(sourceId, LocalSourceKind.MEDIA_STORE,
            mediaCollection.toString(), mediaVolume = "external", authority = MediaStore.AUTHORITY,
            rootObjectId = "media-volume:external"), LocalGrantObservation(read = ObservedCapability.AVAILABLE,
            enumerate = ObservedCapability.AVAILABLE, offlineRead = ObservedCapability.AVAILABLE))
        val token = library.beginScan(source.spec.sourceId, source.authEpoch, library.rules().revision, ScanMode.FULL)
        library.commitSeen(token, listOf(ObservedCandidate(source.spec.sourceId, "media-volume:external",
            mediaCollection.toString(), null, "Fixture music", "vnd.android.document/directory", LocalNodeKind.DIRECTORY)))
        library.commitSeen(token, ids.map { id -> ObservedCandidate(source.spec.sourceId, objectId(id),
            ContentUris.withAppendedId(mediaCollection, id).toString(), "media-volume:external", media.file(id).name,
            "audio/mpeg", LocalNodeKind.AUDIO, media.file(id).length(), addedEpochSeconds = media.generation,
            generationAdded = media.generation) })
        library.commitMetadata(token, ids.map { metadataOutcome(it) })
        while (true) { val directory = library.nextDirectory(token) ?: break
            library.completeDirectory(token, directory.objectId, true) }
        val coverage = ScanCoverage(true, true, true, true, false)
        library.setCoverage(token, coverage)
        var after: String? = null
        while (true) { val page = library.stageAbsence(token, after)
            if (page.complete) break
            after = page.nextAliasId }
        library.finishScan(token, ScanCounters(), coverage)
        source = checkNotNull(library.source(source.spec.sourceId))
    }

    private fun metadataOutcome(id: Long) = MetadataOutcome(objectId(id),
        LocalAudioMetadata(title = "Fixture title", artists = listOf("Fixture artist"), durationMs = 90_000L, mimeType = "audio/mpeg"))

    protected fun mediaRepository(gate: FileSystemDeletionGate, journalPort: FileOperationJournal = journal): FileOperationsRepository {
        val physical = RoutingFileOperationAdapter(adapter, AppCopyDeletionAdapter(context), mediaAdapter)
        val references = RoomFileOperationQueueReferences(library, bridge, queues, AndroidLocalSources(context, io)::validateRead, journalPort, io)
        return FileOperationsRepository(bridge, journalPort, io, guard, physical,
            ServiceClosingFileOperationGate(host, PlaybackEngineReleaseGuard()), references,
            { readinessIssue?.let { throw FileOperationException(it) } }, { }, gate)
    }
}

/** 真实 ContentProvider 传输；系统点击与系统删除动作由测试明确驱动，不固定成功结果。 */
class FixtureDeletionMediaProvider : ContentProvider() {
    lateinit var root: File
    var generation = 1L
    var permissionDenied = false
    var needsAuthorization = false
    var authorized = false
    var leaveFileOnDelete = false
    var appDeletes = 0
    var systemDeletes = 0
    val requested = ArrayList<List<Uri>>()

    fun file(id: Long) = File(root, "fixture-$id.audio")
    fun put(id: Long, bytes: ByteArray = ByteArray(257) { ((it + id) % 127).toByte() }) { Files.write(file(id).toPath(), bytes) }
    fun systemDelete(id: Long) { systemDeletes++; Files.delete(file(id).toPath()) }
    override fun onCreate() = true
    override fun getType(uri: Uri) = "audio/mpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        if (permissionDenied) throw SecurityException("FIXTURE_PERMISSION_DENIED")
        val id = ContentUris.parseId(uri)
        val columns = projection ?: error("Explicit projection required")
        val cursor = MatrixCursor(columns)
        if (file(id).exists()) {
            val values = mapOf<String, Any>(MediaStore.MediaColumns._ID to id, MediaStore.MediaColumns.DISPLAY_NAME to file(id).name,
                MediaStore.MediaColumns.MIME_TYPE to "audio/mpeg", MediaStore.MediaColumns.SIZE to file(id).length(),
                MediaStore.MediaColumns.DATE_ADDED to generation, MediaStore.MediaColumns.GENERATION_ADDED to generation)
            cursor.addRow(columns.map { values[it] }.toTypedArray())
        }
        return cursor
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (permissionDenied) throw SecurityException("FIXTURE_PERMISSION_DENIED")
        check(mode == "r")
        val file = file(ContentUris.parseId(uri))
        if (!file.exists()) throw FileNotFoundException("FIXTURE_MISSING")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { FileOperationFixtureOsShadow.register(it, false) }
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // Android11 MediaStore.java transport: fixed source/hash is recorded in the local manifest.
        check(method == "create_delete_request" && arg == null)
        @Suppress("DEPRECATION")
        val clip = checkNotNull(extras?.getParcelable<ClipData>("clip_data"))
        val uris = List(clip.itemCount) { checkNotNull(clip.getItemAt(it).uri) }
        check(uris.size == 1 && uris.single().authority == MediaStore.AUTHORITY)
        requested += uris
        return Bundle().apply { putParcelable("result", confirmationIntent(ContentUris.parseId(uris.single()))) }
    }
    private fun confirmationIntent(id: Long): PendingIntent = PendingIntent.getActivity(checkNotNull(context), id.toInt(),
        Intent(checkNotNull(context), FixtureMediaConfirmationActivity::class.java).setData(ContentUris.withAppendedId(
            MediaStore.Audio.Media.getContentUri("external"), id)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        check(selection == null && selectionArgs == null)
        appDeletes++
        val id = ContentUris.parseId(uri)
        if (permissionDenied) throw SecurityException("FIXTURE_PERMISSION_DENIED")
        if (needsAuthorization && !authorized) throw RecoverableSecurityException(SecurityException("FIXTURE_AUTHORIZATION_REQUIRED"),
            "Confirm fixture deletion", RemoteAction(Icon.createWithResource(checkNotNull(context), android.R.drawable.ic_delete),
                "Delete", "Delete fixture audio", confirmationIntent(id)))
        if (!file(id).exists()) return 0
        if (!leaveFileOnDelete) Files.delete(file(id).toPath())
        return 1
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}

class FixtureMediaConfirmationActivity : Activity()

class FixtureDeletionRegistryActivity : ComponentActivity() {
    var owner: FileSystemDeletionOwner? = null
        set(value) {
            field = value
            ticket = value?.registryTicket(ticket)
        }
    var ticket: String? = null
    var callerPresentation: FileSystemDeletionOwner.Presentation? = null
    var resultHandler: ((String?, Int) -> Unit)? = null
    val launcher = activityResultRegistry.register("melox-system-original-deletion-v1", this,
        ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val binding = ticket
        ticket = null
        val handler = resultHandler
        if (handler != null) handler(binding, result.resultCode) else owner?.returned(binding, result.resultCode)
    }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); ticket = savedInstanceState?.getString("receipt") }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("receipt", ticket); super.onSaveInstanceState(outState) }
    override fun onDestroy() {
        if (isChangingConfigurations) callerPresentation?.closeForRecreation() else callerPresentation?.close()
        super.onDestroy()
    }
}
