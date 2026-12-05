package io.github.onlinemo.meloxwatch.ui.library

import android.os.Looper
import android.system.ErrnoException
import android.system.OsConstants
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.backup.BackupException
import io.github.onlinemo.meloxwatch.data.backup.BackupIssue
import io.github.onlinemo.meloxwatch.data.backup.BackupStartupState
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryOverview
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.LibrarySort
import io.github.onlinemo.meloxwatch.data.library.LibraryViewOwner
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.library.LocalLibraryRepository
import io.github.onlinemo.meloxwatch.testhost.HostLinuxDirectoryShadow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.annotation.experimental.LazyApplication
import org.robolectric.annotation.experimental.LazyApplication.LazyLoad
import org.robolectric.util.ReflectionHelpers

/** 故障门作用于实际启动系统调用；成功初始化与视图继续使用真实 Room。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@LazyApplication(LazyLoad.ON)
class LibraryStartupRetryTest {
    private lateinit var application: MeloXApplication
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val models = mutableListOf<LibraryViewModel>()
    private val stores = mutableListOf<ViewModelStore>()
    private val physicalReleases = mutableListOf<CountDownLatch>()
    private val initializationReleases = mutableListOf<CompletableDeferred<Unit>>()

    @After fun closeActualOwners() = runBlocking {
        physicalReleases.forEach(CountDownLatch::countDown)
        initializationReleases.forEach { it.complete(Unit) }
        try {
            models.forEach { it.onHidden() }
            stores.forEach(ViewModelStore::clear)
            fromIo {
                models.forEach { model ->
                    field<Job?>(model, "observers")?.join()
                    field<Job?>(model, "retiringObservers")?.join()
                    field<Job?>(model, "leaseJob")?.join()
                }
                if (::application.isInitialized) {
                    application.backups.closeForOwner()
                    application.fileOperations.closeForOwner()
                }
            }
        } finally {
            if (::application.isInitialized) application.onTerminate()
            ioScope.cancel()
        }
    }

    @Test(timeout = 30_000L)
    fun aRealFirstFailureCanRetryIntoRoomAndANormalRefreshKeepsItsObservers() = runBlocking {
        val first = failFirstStartup()
        val counted = CountedLibrary(application.library)
        val model = model(counted)
        model.onVisible()
        awaitState(model) { !it.loading && it.issue == LibraryIssue.STORAGE_UNAVAILABLE }
        assertEquals(0, counted.initializations.get())
        assertEquals(0, counted.opens.get())
        assertNull(model.uiState.value.page)
        assertTrue(model.uiState.value.canReload)

        // 一次性系统调用故障已退出；同一 coordinator 在明确重试后打开真实存储。
        model.reload()
        awaitState(model) { !it.loading && it.page != null && it.issue == null }
        awaitCondition { counted.overviews.get() == 1 }
        assertTrue(application.backups.startup.value is BackupStartupState.Ready)
        assertSame(first, firstStartup())
        assertEquals(BackupStartupState.Unavailable(BackupIssue.IO), first.await())
        assertEquals(1, counted.initializations.get())
        assertEquals(1, counted.opens.get())

        model.reload()
        awaitState(model) { !it.loading && it.page != null && counted.opens.get() == 2 }
        assertEquals(1, counted.initializations.get())
        assertEquals(1, counted.overviews.get())
        assertSame(first, firstStartup())

        val retained = checkNotNull(model.uiState.value.page).view
        val exclusiveEntered = CompletableDeferred<Unit>()
        val exclusiveRelease = CompletableDeferred<Unit>().also { initializationReleases += it }
        val exclusive = ioScope.async {
            val admissionStarted = System.nanoTime()
            while (true) {
                try {
                    application.backupMutationBarrier.exclusively {
                        exclusiveEntered.complete(Unit)
                        exclusiveRelease.await()
                    }
                    break
                } catch (failure: BackupException) {
                    // Page publication can precede a short metadata writer's exit. Only rejected
                    // fixture admission may retry; an entered owner's failure remains its result.
                    if (failure.issue != BackupIssue.BUSY || exclusiveEntered.isCompleted ||
                        System.nanoTime() - admissionStarted >= TimeUnit.SECONDS.toNanos(10L)) throw failure
                    yield()
                }
            }
        }
        try {
            awaitCondition { exclusiveEntered.isCompleted || exclusive.isCompleted }
            if (!exclusiveEntered.isCompleted) fromIo { exclusive.await() }
            check(exclusiveEntered.isCompleted)
            val closing = field<Job>(model, "leaseJob")
            model.onHidden()
            awaitCondition { closing.isCompleted }
            assertEquals(LibraryIssue.STORAGE_UNAVAILABLE, model.uiState.value.issue)
            assertNotNull(fromIo { application.library.dao.view(retained.viewId) })
            // Another explicit visibility cannot pass the still-unretired metadata while backup owns storage.
            model.onVisible()
            awaitState(model) { !it.loading && it.issue == LibraryIssue.STORAGE_UNAVAILABLE }
            assertEquals(2, counted.opens.get())
            assertNotNull(fromIo { application.library.dao.view(retained.viewId) })
        } finally {
            exclusiveRelease.complete(Unit)
            fromIo { exclusive.await() }
        }
        model.reload()
        awaitState(model) { !it.loading && it.page != null && it.issue == null && counted.opens.get() == 3 }
        assertFalse(retained.viewId == model.uiState.value.page?.view?.viewId)
        assertNull(fromIo { application.library.dao.view(retained.viewId) })
    }

    @Test(timeout = 30_000L)
    fun reloadCannotBypassTheStillRunningFirstPhysicalInitialization() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = physicalGate()
        startApplication {
            entered.complete(Unit)
            awaitPhysicalRelease(release)
            throw ErrnoException("open", OsConstants.EIO)
        }
        awaitCondition { entered.isCompleted }
        val first = firstStartup()
        val counted = CountedLibrary(application.library)
        val model = model(counted)
        model.onVisible()
        drainMainBriefly()
        assertTrue(model.uiState.value.loading)
        assertFalse(model.uiState.value.canReload)
        model.reload()
        model.reload()
        drainMainBriefly()
        assertFalse(first.isCompleted)
        assertSame(first, firstStartup())
        assertTrue(application.backups.startup.value is BackupStartupState.Loading)
        assertEquals(0, counted.initializations.get())
        assertEquals(0, counted.opens.get())

        release.countDown()
        awaitState(model) { !it.loading && it.issue == LibraryIssue.STORAGE_UNAVAILABLE }
        model.reload()
        awaitState(model) { !it.loading && it.page != null && it.issue == null }
        assertEquals(1, counted.initializations.get())
        assertEquals(1, counted.opens.get())
        assertSame(first, firstStartup())
    }

    @Test(timeout = 30_000L)
    fun aStoppedRetryDoesNotFreeOrReenterAnIgnoringPhysicalWorker() = runBlocking {
        failFirstStartup()
        val counted = CountedLibrary(application.library)
        val model = model(counted)
        model.onVisible()
        awaitState(model) { !it.loading && it.issue != null }
        val entered = CompletableDeferred<Unit>()
        val release = physicalGate()
        val worker = ioScope.async {
            application.localProviderIo.read { _ ->
                entered.complete(Unit)
                awaitPhysicalRelease(release)
            }
        }
        awaitCondition { entered.isCompleted }
        model.reload()
        drainMainBriefly()
        assertTrue(model.uiState.value.loading)
        assertEquals(BackupStartupState.Unavailable(BackupIssue.IO), application.backups.startup.value)
        assertEquals(0, counted.initializations.get())
        assertEquals(0, counted.opens.get())
        val waiting = field<Job>(model, "observers")
        model.onHidden()
        awaitCondition { waiting.isCompleted }
        assertFalse(worker.isCompleted)
        assertTrue(waiting.isCancelled)
        assertEquals(BackupStartupState.Unavailable(BackupIssue.IO), application.backups.startup.value)

        release.countDown()
        awaitCondition { worker.isCompleted }
        worker.await()
        model.onVisible()
        awaitState(model) { !it.loading && it.issue == LibraryIssue.STORAGE_UNAVAILABLE }
        assertEquals(0, counted.opens.get())
        model.reload()
        awaitState(model) { !it.loading && it.page != null && it.issue == null }
        assertEquals(1, counted.initializations.get())
        assertEquals(1, counted.overviews.get())
    }

    @Test(timeout = 30_000L)
    fun passiveRetryTimeoutReportsBusyWithoutChangingTheFirstFailureOrPhysicalOwner(): Unit = runBlocking {
        failFirstStartup()
        val counted = CountedLibrary(application.library)
        val model = model(counted)
        model.onVisible()
        awaitState(model) { !it.loading && it.issue != null }
        val entered = CompletableDeferred<Unit>()
        val release = physicalGate()
        val worker = ioScope.async {
            application.localProviderIo.read { _ ->
                entered.complete(Unit)
                awaitPhysicalRelease(release)
            }
        }
        awaitCondition { entered.isCompleted }
        model.reload()
        drainMainBriefly()
        // 只推进宿主 Main 的等待期限，实际物理 worker 仍持有故障门。
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(8L, TimeUnit.SECONDS)
        awaitState(model) { !it.loading && it.issue == LibraryIssue.BUSY }
        assertFalse(worker.isCompleted)
        assertEquals(BackupStartupState.Unavailable(BackupIssue.IO), application.backups.startup.value)
        assertEquals(0, counted.initializations.get())
        assertEquals(0, counted.opens.get())
        release.countDown()
        awaitCondition { worker.isCompleted }
        worker.await()
        model.reload()
        awaitState(model) { !it.loading && it.page != null && it.issue == null }
    }

    @Test(timeout = 30_000L)
    fun cancellationOfTheActualFirstOwnerRemainsCancellationDuringExplicitRetry() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = physicalGate()
        startApplication { entered.complete(Unit); awaitPhysicalRelease(release) }
        awaitCondition { entered.isCompleted }
        val first = firstStartup()
        val original = CancellationException("Synthetic original startup cancellation")
        first.cancel(original)
        val retry = ioScope.async { application.retryBackupStorageReady() }
        drainMainBriefly()
        assertFalse(first.isCompleted)
        assertFalse(retry.isCompleted)
        release.countDown()
        awaitCondition { first.isCompleted && retry.isCompleted }
        val firstError = runCatching { first.await() }.exceptionOrNull()
        val retryError = runCatching { retry.await() }.exceptionOrNull()
        assertTrue(firstError is CancellationException)
        assertTrue(retryError is CancellationException)
        assertEquals(original.message, firstError?.message)
        assertEquals(original.message, retryError?.message)
        assertFalse(application.backups.startup.value is BackupStartupState.Ready)
        assertSame(first, firstStartup())
    }

    @Test(timeout = 30_000L)
    fun aTypedStartupSpaceFailureRemainsVisibleBeforeTheSameExplicitRetry() = runBlocking {
        failFirstStartup(BackupIssue.STORAGE_FULL)
        val counted = CountedLibrary(application.library)
        val model = model(counted)
        model.onVisible()
        awaitState(model) { !it.loading && it.issue == LibraryIssue.STORAGE_FULL }
        assertEquals(0, counted.opens.get())
        model.reload()
        awaitState(model) { !it.loading && it.page != null && it.issue == null }
        assertEquals(1, counted.initializations.get())
    }

    @Test(timeout = 30_000L)
    fun repeatedVisibilityAndATimedOutJoinerRetainTheSameUnretiredInitialization() = runBlocking {
        startApplication {}
        assertTrue(fromIo { firstStartup().await() } is BackupStartupState.Ready)
        val delivery = InitializationDelivery().also { initializationReleases += it.release }
        val counted = CountedLibrary(application.library, delivery)
        val model = model(counted)
        model.onVisible()
        awaitCondition { delivery.entered.isCompleted }
        val original = field<Job>(model, "observers")
        model.onHidden()
        assertFalse(original.isCompleted)

        model.onVisible()
        drainMainBriefly()
        val firstJoiner = field<Job>(model, "observers")
        model.onHidden()
        awaitCondition { firstJoiner.isCompleted }
        model.onVisible()
        drainMainBriefly()
        assertSame(original, field<Job>(model, "retiringObservers"))
        assertEquals(1, counted.initializations.get())
        assertEquals(0, counted.opens.get())
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(8L, TimeUnit.SECONDS)
        awaitState(model) { !it.loading && it.issue == LibraryIssue.BUSY }
        assertFalse(original.isCompleted)
        assertSame(original, field<Job>(model, "retiringObservers"))

        model.reload()
        drainMainBriefly()
        assertEquals(1, counted.initializations.get())
        assertEquals(0, counted.opens.get())
        delivery.release.complete(Unit)
        awaitState(model) { !it.loading && it.page != null && it.issue == null }
        assertTrue(original.isCompleted)
        assertEquals(2, counted.initializations.get())
        assertEquals(1, counted.opens.get())
        assertEquals(1, counted.overviews.get())
        assertNull(field<Job?>(model, "retiringObservers"))
    }

    private fun startApplication(beforeOpen: () -> Unit) {
        HostLinuxDirectoryShadow.beforeNextOpen(beforeOpen)
        application = RuntimeEnvironment.getApplication() as MeloXApplication
    }

    private suspend fun failFirstStartup(issue: BackupIssue = BackupIssue.IO): Deferred<BackupStartupState> {
        startApplication {
            // 系统调用故障使用真实 errno，领域异常不作为 POSIX 输入。
            val errno = when (issue) {
                BackupIssue.IO -> OsConstants.EIO
                BackupIssue.STORAGE_FULL -> OsConstants.ENOSPC
                else -> error("Unsupported startup fault")
            }
            throw ErrnoException("open", errno)
        }
        val first = firstStartup()
        assertEquals(BackupStartupState.Unavailable(issue), fromIo { first.await() })
        try {
            application.requireBackupStorageReady()
            throw AssertionError("The failed startup must not open an ordinary library view")
        } catch (failure: BackupException) { assertEquals(issue, failure.issue) }
        return first
    }

    private fun firstStartup(): Deferred<BackupStartupState> =
        field<Lazy<Deferred<BackupStartupState>>>(application, "backupStartupOwner").value

    private fun model(library: LocalLibraryRepository): LibraryViewModel {
        val store = ViewModelStore().also { stores += it }
        val factory = object : ViewModelProvider.Factory {
            // 泛型 Factory 只创建下方已核对类型的 LibraryViewModel，转换仅限这个测试工厂。
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == LibraryViewModel::class.java)
                return LibraryViewModel(application, SavedStateHandle(), library) as T
            }
        }
        return ViewModelProvider(store, factory)[LibraryViewModel::class.java].also {
            it.showLocalHome()
            models += it
        }
    }

    private fun physicalGate(): CountDownLatch = CountDownLatch(1).also { physicalReleases += it }
    private fun awaitPhysicalRelease(release: CountDownLatch) {
        check(release.await(20L, TimeUnit.SECONDS)) { "Synthetic physical release was not received" }
    }

    private suspend fun drainMainBriefly() {
        repeat(50) { Shadows.shadowOf(Looper.getMainLooper()).idle(); delay(1L) }
    }

    private suspend fun awaitState(model: LibraryViewModel, predicate: (LibraryUiState) -> Boolean): LibraryUiState {
        awaitCondition { predicate(model.uiState.value) }
        return model.uiState.value
    }

    private suspend fun awaitCondition(predicate: () -> Boolean) = withTimeout(10_000L) {
        while (!predicate()) { Shadows.shadowOf(Looper.getMainLooper()).idle(); delay(1L) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun <T> fromIo(action: suspend () -> T): T {
        val work = ioScope.async { action() }
        withTimeout(20_000L) {
            while (!work.isCompleted) { Shadows.shadowOf(Looper.getMainLooper()).idle(); delay(1L) }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        return work.await()
    }

    private fun <T> field(owner: Any, name: String): T = ReflectionHelpers.getField(owner, name)

    private class InitializationDelivery {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    private class CountedLibrary(private val actual: LocalLibraryRepository,
        private val delivery: InitializationDelivery? = null) : LocalLibraryRepository by actual {
        val initializations = AtomicInteger()
        val opens = AtomicInteger()
        val overviews = AtomicInteger()
        override suspend fun initialize(): LibraryOverview {
            val call = initializations.incrementAndGet()
            val overview = actual.initialize()
            if (call == 1 && delivery != null) withContext(NonCancellable) {
                delivery.entered.complete(Unit)
                delivery.release.await()
            }
            return overview
        }
        override fun observeOverview(): Flow<LibraryOverview> = actual.observeOverview().onStart { overviews.incrementAndGet() }
        override suspend fun openView(query: LibraryQuery, sort: LibrarySort, owner: LibraryViewOwner): LibraryViewToken =
            actual.openView(query, sort, owner).also { opens.incrementAndGet() }
    }
}
