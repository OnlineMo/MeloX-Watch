package io.github.onlinemo.meloxwatch.ui.transfer

import android.net.Uri
import io.github.onlinemo.meloxwatch.data.local.BrowserCertificateSnapshot
import io.github.onlinemo.meloxwatch.data.local.LocalArtifactDocumentDestination
import io.github.onlinemo.meloxwatch.data.local.LocalArtifactDocuments
import io.github.onlinemo.meloxwatch.data.local.LocalArtifactException
import io.github.onlinemo.meloxwatch.data.local.LocalArtifactIssue
import io.github.onlinemo.meloxwatch.data.transfer.LocalTransferReceiver
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class CertificateExportFeedback { PREPARING, WAITING_DIRECTORY, EXPORTED, CANCELLED, UNAVAILABLE, FAILED, CLEANUP_REQUIRED }

data class CertificateExportState(
    val pickerToken: String? = null,
    val busy: Boolean = false,
    val feedback: CertificateExportFeedback? = null,
) {
    override fun toString(): String = "<certificate-export-state>"
}

/** The picker owns one frozen public CA; returning from it never restarts a transfer session. */
internal class BrowserCertificateExportController(
    private val documents: LocalArtifactDocuments,
    private val receiver: LocalTransferReceiver,
    private val visible: () -> Boolean,
) {
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(CertificateExportState())
    val state = mutableState.asStateFlow()
    private class Ticket(val token: String, val snapshot: BrowserCertificateSnapshot) {
        var launched = false
        var expired = false
    }
    private var ticket: Ticket? = null
    private var returned: LocalArtifactDocumentDestination? = null
    private var job: Job? = null
    private var unboundLaunch: String? = null
    private var closed = false

    fun prepare(bytes: ByteArray, expectedHash: String) {
        if (closed || !visible() || job != null || ticket != null || unboundLaunch != null) return
        mutableState.value = CertificateExportState(busy = true, feedback = CertificateExportFeedback.PREPARING)
        launchOwned {
            var snapshot: BrowserCertificateSnapshot? = null
            var handedToPicker = false
            try {
                snapshot = documents.prepareBrowserCertificate(bytes)
                if (snapshot.source.sha256 != expectedHash) throw LocalArtifactException(LocalArtifactIssue.INTEGRITY_MISMATCH)
                ensureActive()
                if (!closed && visible()) {
                    val selected = Ticket(UUID.randomUUID().toString(), snapshot)
                    ticket = selected
                    handedToPicker = true
                    mutableState.value = CertificateExportState(selected.token, feedback = CertificateExportFeedback.WAITING_DIRECTORY)
                }
            } catch (cancelled: CancellationException) {
                mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.CANCELLED)
                throw cancelled
            }
              catch (failure: Exception) { report(failure) }
            finally {
                if (!handedToPicker && snapshot != null) discard(snapshot)
                if (!handedToPicker && mutableState.value.feedback == CertificateExportFeedback.PREPARING) {
                    mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.CANCELLED)
                }
                job = null
                if (closed) owner.cancel()
            }
        }
    }

    fun pickerLaunched(token: String): Boolean {
        val selected = ticket ?: return false
        if (closed || !visible() || job != null || selected.token != token || selected.launched || selected.expired) return false
        selected.launched = true
        receiver.close()
        mutableState.value = mutableState.value.copy(pickerToken = null, busy = true)
        return true
    }

    fun retainUnboundLaunch(token: String?) {
        if (token == null || runCatching { UUID.fromString(token).toString() }.getOrNull() != token) return
        if (ticket?.token != token) {
            unboundLaunch = token
            mutableState.value = CertificateExportState(busy = true, feedback = CertificateExportFeedback.WAITING_DIRECTORY)
        }
    }

    fun destinationReturned(token: String?, uri: Uri?, flags: Int) {
        if (unboundLaunch != null && unboundLaunch == token) {
            unboundLaunch = null
            mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.CANCELLED)
            return
        }
        val selected = ticket ?: return
        if (!selected.launched || selected.token != token) return
        selected.launched = false
        if (selected.expired || closed || uri == null) {
            retireTicket(CertificateExportFeedback.CANCELLED)
            return
        }
        returned = LocalArtifactDocumentDestination(uri, flags)
        if (visible()) writeReturned()
    }

    fun pickerUnavailable(token: String) {
        if (ticket?.token == token) {
            ticket?.launched = false
            retireTicket(CertificateExportFeedback.UNAVAILABLE)
        }
    }

    fun visibilityChanged(selectedPage: Boolean) {
        if (closed) return
        if (visible()) { if (returned != null) writeReturned(); return }
        val current = ticket
        if (current?.launched == true && selectedPage) return
        if (current != null) retireTicket(CertificateExportFeedback.CANCELLED)
        else job?.cancel()
    }

    fun retryCleanup() {
        if (closed || !visible() || job != null || ticket != null) return
        mutableState.value = CertificateExportState(busy = true, feedback = CertificateExportFeedback.PREPARING)
        launchOwned {
            try {
                documents.recoverPendingOutput()
                documents.recoverRetiredBrowserCertificate()
                mutableState.value = CertificateExportState()
            } catch (cancelled: CancellationException) {
                mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.CLEANUP_REQUIRED)
                throw cancelled
            }
              catch (failure: Exception) { report(failure) }
            finally { job = null; if (closed) owner.cancel() }
        }
    }

    private fun writeReturned() {
        val current = ticket ?: return
        val destination = returned ?: return
        if (job != null || current.expired || current.launched || closed || !visible()) return
        returned = null
        ticket = null
        mutableState.value = CertificateExportState(busy = true, feedback = CertificateExportFeedback.PREPARING)
        launchOwned {
            try {
                receiver.close().await()
                val receipt = documents.writeArtifact(destination, current.snapshot.source)
                val source = current.snapshot.source
                check(receipt.artifactId == source.artifactId && receipt.sha256 == source.sha256 && receipt.bytes == source.expectedBytes)
                if (!closed && visible()) mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.EXPORTED)
            } catch (cancelled: CancellationException) {
                mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.CANCELLED)
                throw cancelled
            }
              catch (failure: Exception) { report(failure) }
            finally {
                discard(current.snapshot)
                job = null
                if (closed) owner.cancel()
            }
        }
    }

    private fun retireTicket(feedback: CertificateExportFeedback) {
        val current = ticket ?: return
        current.expired = true
        if (current.launched) { mutableState.value = CertificateExportState(busy = true, feedback = feedback); return }
        ticket = null
        returned = null
        mutableState.value = CertificateExportState(busy = true, feedback = feedback)
        launchOwned {
            try { discard(current.snapshot) }
            finally { job = null; mutableState.value = mutableState.value.copy(busy = false); if (closed) owner.cancel() }
        }
    }

    private suspend fun discard(snapshot: BrowserCertificateSnapshot) = withContext(NonCancellable) {
        try { documents.discardBrowserCertificate(snapshot) }
        catch (_: Exception) { mutableState.value = CertificateExportState(feedback = CertificateExportFeedback.CLEANUP_REQUIRED) }
    }

    private fun report(error: Exception) {
        mutableState.value = CertificateExportState(feedback = if (error is LocalArtifactException &&
            error.issue == LocalArtifactIssue.OUTPUT_CLEANUP_REQUIRED) CertificateExportFeedback.CLEANUP_REQUIRED else CertificateExportFeedback.FAILED)
    }

    private fun launchOwned(action: suspend CoroutineScope.() -> Unit) {
        val worker = owner.launch(start = CoroutineStart.LAZY, block = action)
        job = worker
        worker.start()
    }

    fun close() {
        closed = true
        // A destroyed page cannot accept a later result; release only after its current I/O returns.
        ticket?.let { it.launched = false; retireTicket(CertificateExportFeedback.CANCELLED) }
        if (ticket == null && job != null) job?.cancel()
        if (job == null) owner.cancel()
    }
}
