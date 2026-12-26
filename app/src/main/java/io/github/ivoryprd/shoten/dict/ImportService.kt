package io.github.ivoryprd.shoten.dict

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.dict.importer.ImportCancelledException
import io.github.ivoryprd.shoten.dict.importer.ImportProgress
import io.github.ivoryprd.shoten.dict.importer.YomitanImporter
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import io.github.ivoryprd.shoten.ui.DictionariesActivity
import io.github.ivoryprd.shoten.util.string
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Progress of dictionary downloads and imports, observed by the UI on the main thread. */
class ImportState {
    /** What a job is doing. */
    enum class Step { STARTING, DOWNLOADING, INSTALLING, INDEXING, CANCELLING }

    /**
     * Jobs go by what they are about: the id of the dictionary they change, the URL they download
     * a new one from, [ImportService.FILE] or [ImportService.INDEX].
     */
    data class Status(
        val running: Boolean = false,
        /** The job that is running. */
        val job: String? = null,
        val step: Step = Step.STARTING,
        /** How much of the step is done; negative if that isn't known. */
        val fraction: Float = -1f,
        /** The jobs that wait for it to finish. */
        val waiting: List<String> = emptyList(),
        /** Why jobs failed, until they are started again; the latest is the last. */
        val failures: Map<String, String> = emptyMap(),
    ) {
        fun isRunning(job: String): Boolean = running && this.job == job

        fun isPending(job: String): Boolean = isRunning(job) || job in waiting
    }

    @Volatile
    var status = Status()
        private set
    val isBusy: Boolean get() = status.let { it.running || it.waiting.isNotEmpty() }
    private val listeners = ArrayList<(Status) -> Unit>()
    private val handler = Handler(Looper.getMainLooper())

    /** Whether the listeners are about to be told the status: changes in quick succession come as one. */
    private var posted = false

    fun update(change: (Status) -> Status) {
        synchronized(this) {
            status = change(status)
            if (posted) return
            posted = true
        }
        handler.post {
            synchronized(this) { posted = false }
            val snapshot = status
            listeners.toList().forEach { it(snapshot) }
        }
    }

    fun addListener(listener: (Status) -> Unit) {
        listeners.add(listener)
        listener(status)
    }

    fun removeListener(listener: (Status) -> Unit) {
        listeners.remove(listener)
    }
}

/**
 * Downloads and imports dictionaries in the background as a foreground service, so that large
 * imports (Jitendex takes a few minutes on a phone) finish even if the user leaves the app.
 */
class ImportService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val activeStarts = AtomicInteger()

    /** The running job if the user doesn't want it any more, and whether the system stops the service. */
    @Volatile
    private var cancelled: String? = null

    @Volatile
    private var stopping = false
    private var lastStartId = 0
    private var lastNotificationUpdate = 0L
    private lateinit var notificationManager: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.import_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            // Sent with startService(), so no startForeground() is required here.
            cancel(intent.getStringExtra(EXTRA_JOB) ?: app.imports.status.job)
            stopIfIdle()
            return START_NOT_STICKY
        }
        startInForeground(getString(R.string.import_preparing), -1f)
        val request = intent?.let(::jobOf)
        // (Several files can wait to be imported; anything else is done once.)
        if (request == null || request.first != FILE && app.imports.status.isPending(request.first)) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        val (job, work) = request
        app.imports.update { it.copy(waiting = it.waiting + job, failures = it.failures - job) }
        activeStarts.incrementAndGet()
        executor.execute {
            try {
                // (Unless it was cancelled while it waited.)
                if (job in app.imports.status.waiting) {
                    begin(job)
                    work()
                    // What was installed can be searched by meaning too, if that is wanted.
                    if (job != INDEX) indexMeanings()
                }
            } finally {
                app.imports.update { it.copy(running = false) }
                activeStarts.decrementAndGet()
                Handler(Looper.getMainLooper()).post { stopIfIdle() }
            }
        }
        return START_NOT_STICKY
    }

    private fun begin(job: String) {
        cancelled = null
        app.imports.update {
            it.copy(running = true, job = job, step = ImportState.Step.STARTING, fraction = -1f, waiting = it.waiting - job)
        }
    }

    private fun cancel(job: String?) {
        if (job == null) return
        if (app.imports.status.isRunning(job)) {
            cancelled = job
            app.imports.update { it.copy(step = ImportState.Step.CANCELLING, fraction = -1f) }
        } else {
            app.imports.update { it.copy(waiting = it.waiting - job) }
        }
    }

    /** What [intent] asks for: the name of the job (see [ImportState.Status]) and what it does. */
    private fun jobOf(intent: Intent): Pair<String, () -> Unit>? {
        val replaceId = intent.getStringExtra(EXTRA_REPLACE_ID)
        return when (intent.action) {
            ACTION_DOWNLOAD -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: return null
                val label = intent.getStringExtra(EXTRA_LABEL) ?: getString(R.string.import_dictionary)
                Pair(replaceId ?: url) { runDownload(url, label, replaceId) }
            }
            ACTION_IMPORT -> intent.data?.let { uri -> Pair(FILE) { runImportUri(uri) } }
            ACTION_UPDATE -> replaceId?.let { Pair(it) { runUpdate(it) } }
            ACTION_INDEX -> Pair(INDEX) { indexMeanings() }
            else -> null
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ limits data sync services to 6 hours; give up rather than be killed.
        stopping = true
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        executor.shutdownNow()
        // (There are none unless the system stopped it.)
        app.imports.update { it.copy(waiting = emptyList()) }
        super.onDestroy()
    }

    private val app get() = ShotenApp.get(this)

    /**
     * Runs on the main thread, like onStartCommand. stopSelfResult() doesn't stop the service if
     * a newer start request is already pending.
     */
    private fun stopIfIdle() {
        if (activeStarts.get() == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStartId)
        }
    }

    private val progress = object : ImportProgress {
        override fun onProgress(fraction: Float, message: String) {
            if (isCancelled) return
            app.imports.update { it.copy(fraction = fraction) }
            val now = System.currentTimeMillis()
            if (now - lastNotificationUpdate > 500) {
                lastNotificationUpdate = now
                notificationManager.notify(NOTIFICATION_ID, buildNotification(message, fraction))
            }
        }

        override val isCancelled: Boolean get() = stopping || cancelled.let { it != null && app.imports.status.isRunning(it) }
    }

    /** Tells what the running job does next. */
    private fun step(step: ImportState.Step, message: String, fraction: Float = -1f) {
        if (progress.isCancelled) return
        app.imports.update { it.copy(step = step) }
        progress.onProgress(fraction, message)
    }

    private fun runDownload(url: String, label: String, replaceId: String?) = runJob(replaceId ?: url, "download-") { file ->
        val message = getString(R.string.import_downloading, label)
        step(ImportState.Step.DOWNLOADING, message)
        val address = if (url == Krdict.LATEST_URL) Krdict.newestUrl { DictionaryInstaller.fetchText(it) } else url
        DictionaryInstaller.download(address, file, progress, message)
        installFile(file, label, replaceId)
    }

    private fun runImportUri(uri: Uri) = runJob(FILE, "import-") { file ->
        progress.onProgress(-1f, getString(R.string.import_copying))
        contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Cannot open the file" }
            file.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
        }
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        installFile(file, getString(R.string.import_dictionary), null)
    }

    private fun runUpdate(id: String) = runJob(id, "update-") { file ->
        val entry = app.dictionaries.installed.firstOrNull { it.id == id } ?: return@runJob
        progress.onProgress(-1f, getString(R.string.import_checking_updates, entry.title))
        val indexUrl = entry.indexUrl ?: throw IllegalStateException(getString(R.string.import_not_updatable))
        val index = YomitanImporter.parseIndex(DictionaryInstaller.fetchText(indexUrl))
        val revision = index.string("revision")
        if (revision == null || revision == entry.revision) return@runJob
        val downloadUrl = index.string("downloadUrl") ?: entry.downloadUrl
            ?: throw IllegalStateException(getString(R.string.import_not_updatable))
        val message = getString(R.string.import_downloading, entry.title)
        step(ImportState.Step.DOWNLOADING, message)
        DictionaryInstaller.download(downloadUrl, file, progress, message)
        installFile(file, entry.title, id)
    }

    private fun installFile(file: File, label: String, replaceId: String?) {
        step(ImportState.Step.INSTALLING, getString(R.string.import_importing, label), 0f)
        val installing = object : ImportProgress by progress {
            override fun onProgress(fraction: Float, message: String) = progress.onProgress(fraction, getString(R.string.import_importing, message))
        }
        val installed = DictionaryInstaller(app.dictionaries).install(file, installing, replaceId)
        notificationManager.notify(DONE_NOTIFICATION_ID, buildDoneNotification(getString(R.string.import_done, installed.title)))
    }

    /** Indexes the dictionaries that aren't yet, if reverse lookup is on. */
    private fun indexMeanings() {
        val frequencies = WordFrequencies { assets.open(it) }
        val label = getString(R.string.reverse_preparing)
        val isCancelled = { progress.isCancelled || !app.prefs.reverseLookup }
        while (app.prefs.reverseLookup) {
            // (Others may have been switched on meanwhile. Those that failed aren't among them again.)
            val dictionaries = app.dictionaries.withoutMeanings().ifEmpty { return }
            if (!app.imports.status.isRunning(INDEX)) begin(INDEX)
            step(ImportState.Step.INDEXING, label, 0f)
            val total = dictionaries.sumOf { it.terms }.toFloat()
            var done = 0
            for (d in dictionaries) {
                try {
                    app.dictionaries.indexMeanings(d, frequencies, isCancelled) { progress.onProgress((done + it * d.terms) / total, label) }
                } catch (e: ImportCancelledException) {
                    if (stopping) return
                    // Cancelling it says that it isn't wanted after all. If it was only switched off
                    // for a moment, it goes on.
                    if (progress.isCancelled) app.prefs.reverseLookup = false
                    break
                } catch (e: Throwable) {
                    Log.e(TAG, "Cannot index ${d.title}", e)
                    fail(INDEX, getString(R.string.reverse_failed, d.title, describe(e)))
                }
                done += d.terms
            }
        }
    }

    private fun fail(job: String, message: String) = app.imports.update { it.copy(failures = it.failures - job + (job to message)) }

    private fun describe(e: Throwable): String = if (e is OutOfMemoryError) "out of memory" else e.message ?: e.javaClass.simpleName

    /** Runs the [job], which may use a temporary file, and tells if it fails. */
    private inline fun runJob(job: String, prefix: String, block: (File) -> Unit) {
        val file = File(cacheDir, prefix + System.nanoTime())
        try {
            block(file)
        } catch (e: ImportCancelledException) {
            // (Whoever cancelled it knows.)
        } catch (e: Exception) {
            Log.e(TAG, "Import failed", e)
            if (progress.isCancelled) return
            val offline = e is UnknownHostException || e is ConnectException || e is SocketTimeoutException
            val message = if (offline) getString(R.string.import_offline) else getString(R.string.import_failed, describe(e))
            fail(job, message)
            notificationManager.notify(DONE_NOTIFICATION_ID, buildDoneNotification(message))
        } catch (e: OutOfMemoryError) {
            fail(job, getString(R.string.import_failed, describe(e)))
        } finally {
            file.delete()
        }
    }

    private fun startInForeground(text: String, fraction: Float) {
        val notification = buildNotification(text, fraction)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, DictionariesActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildNotification(text: String, fraction: Float): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, ImportService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.import_notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent())
            .setProgress(1000, (fraction.coerceIn(0f, 1f) * 1000).toInt(), fraction < 0)
            .addAction(Notification.Action.Builder(null, getString(android.R.string.cancel), cancel).build())
            .build()
    }

    private fun buildDoneNotification(text: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.import_notification_title))
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(contentIntent())
            .build()

    companion object {
        private const val TAG = "ImportService"
        private const val CHANNEL_ID = "imports"
        private const val NOTIFICATION_ID = 1
        private const val DONE_NOTIFICATION_ID = 2
        private const val ACTION_DOWNLOAD = "io.github.ivoryprd.shoten.action.DOWNLOAD"
        private const val ACTION_IMPORT = "io.github.ivoryprd.shoten.action.IMPORT"
        private const val ACTION_UPDATE = "io.github.ivoryprd.shoten.action.UPDATE"
        private const val ACTION_INDEX = "io.github.ivoryprd.shoten.action.INDEX"
        private const val ACTION_CANCEL = "io.github.ivoryprd.shoten.action.CANCEL"
        private const val EXTRA_URL = "url"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_REPLACE_ID = "replace_id"
        private const val EXTRA_JOB = "job"

        /** The jobs (see [ImportState.Status]) of importing a file and of preparing reverse lookup. */
        const val FILE = "file"
        const val INDEX = "index"

        fun download(context: Context, url: String, label: String, replaceId: String? = null) {
            start(context, Intent(context, ImportService::class.java).setAction(ACTION_DOWNLOAD)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_LABEL, label).putExtra(EXTRA_REPLACE_ID, replaceId))
        }

        fun import(context: Context, uri: Uri) {
            start(context, Intent(context, ImportService::class.java).setAction(ACTION_IMPORT)
                .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }

        fun update(context: Context, dictionaryId: String) {
            start(context, Intent(context, ImportService::class.java).setAction(ACTION_UPDATE).putExtra(EXTRA_REPLACE_ID, dictionaryId))
        }

        /** Prepares the dictionaries for reverse lookup if it is on and any of them isn't yet. Returns whether that is under way. */
        fun prepareReverseLookup(context: Context): Boolean {
            val app = ShotenApp.get(context)
            if (!app.prefs.reverseLookup || app.dictionaries.withoutMeanings().isEmpty()) return false
            // (Other jobs do that too when they are done.)
            if (app.imports.isBusy) return true
            return try {
                start(context, Intent(context, ImportService::class.java).setAction(ACTION_INDEX))
                true
            } catch (e: IllegalStateException) {
                // Not allowed from where it was asked for (the assistant, say): the app does it when it is opened.
                Log.w(TAG, "Cannot prepare reverse lookup now", e)
                false
            }
        }

        /** Stops [job], or takes it out of the queue. */
        fun cancel(context: Context, job: String) {
            context.startService(Intent(context, ImportService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB, job))
        }

        private fun start(context: Context, intent: Intent) {
            context.startForegroundService(intent)
        }
    }
}
