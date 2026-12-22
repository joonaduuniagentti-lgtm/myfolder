package io.github.joonaduuniagentti.myfolder

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.FileObserver
import android.os.PowerManager
import io.github.joonaduuniagentti.myfolder.core.app.ActivityLog
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.app.NodeConfig
import io.github.joonaduuniagentti.myfolder.core.app.NodeListener
import io.github.joonaduuniagentti.myfolder.core.app.PhoneNode
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.SendStatus
import io.github.joonaduuniagentti.myfolder.core.sync.ActivityKind
import io.github.joonaduuniagentti.myfolder.core.sync.Format
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Executors

/**
 * The one PhoneNode of the app process. The foreground service keeps the process
 * alive; this object owns the node so that the activity, the service and the share
 * target all talk to the same one.
 */
object NodeHolder {
    const val CHANNEL_ID = "sync"
    const val NOTIFICATION_ID = 1

    /** Notifications of tasks whose time has come. */
    const val REMINDERS_CHANNEL_ID = "reminders"

    /** Notifications about files that the computer sent to this phone. */
    const val ARRIVALS_CHANNEL_ID = "arrivals"
    private const val ARRIVAL_NOTIFICATION_ID = 2
    const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Android 17 (API 37) is the first version that asks for local network access at runtime. */
    private const val FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION = 37

    @Volatile
    var node: PhoneNode? = null
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var serviceRunning = false

    /** The list under Tapahtumat. */
    val activity = ActivityLog()
    // Named like the app's other threads, so that a failure in it never closes the app.
    private val background = Executors.newSingleThreadExecutor { task -> Thread(task, "myfolder-bg").apply { isDaemon = true } }
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var taskLock: PowerManager.WakeLock? = null
    private var observer: FileObserver? = null

    fun sharedFolder(): File = File(Environment.getExternalStorageDirectory(), "Jakokansio")

    @Volatile
    private var looseNotes: NotesStore? = null

    /**
     * The notes. While the app itself is not running (the widget can be drawn before it), they
     * are read straight from the shared folder.
     */
    fun notes(): NotesStore = node?.notes ?: looseNotes
        ?: NotesStore(sharedFolder().toPath(), usable = { hasStorageAccess() }).also { looseNotes = it }

    /** Where files sent from the computer are saved until the user chooses another folder. */
    fun defaultInbox(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /** A folder as the phone's own file app shows it: "Sisäinen tallennustila > Download". */
    fun folderLabel(folder: File): String {
        val root = Environment.getExternalStorageDirectory().path
        val inside = folder.path.removePrefix(root).trim('/')
        if (!folder.path.startsWith(root)) return folder.path
        return (listOf("Sisäinen tallennustila") + inside.split('/').filter { it.isNotEmpty() }).joinToString(" > ")
    }

    fun hasStorageAccess(): Boolean = Environment.isExternalStorageManager()

    fun hasLocalNetworkAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT < FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION ||
            context.checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun needsLocalNetworkPermission(): Boolean = Build.VERSION.SDK_INT >= FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION

    /** True when the two permissions without which nothing works have been granted. */
    fun canRun(context: Context): Boolean = hasStorageAccess() && hasLocalNetworkAccess(context)

    /** Starts the node on a background thread if it can run and is not running yet. */
    fun startAsync(context: Context) {
        val app = context.applicationContext
        background.execute { start(app) }
    }

    /**
     * The running node, started first if needed. Not for the screen's thread: starting reads
     * files. Null if the node cannot run (a permission is missing) or failed to start.
     */
    fun ensureStarted(context: Context): PhoneNode? {
        node?.let { return it }
        start(context.applicationContext)
        return node
    }

    @Synchronized
    private fun start(app: Context) {
        if (node != null || !canRun(app)) return
        try {
            keepBackgroundFailuresFromClosingTheApp()
            val folder = sharedFolder() // created by the engine on first use, never recreated after that
            val created = PhoneNode(
                NodeConfig(
                    sharedFolder = folder.toPath(),
                    stateDir = stateDir(app),
                    deviceName = Build.MODEL ?: "Android",
                    deviceLabel = "puhelin",
                    peerIsWindows = true,
                    inbox = defaultInbox().toPath(),
                ),
                listener(app),
            )
            try {
                created.start()
            } catch (e: Exception) {
                created.close() // for example the port is taken: do not leave a half-started node with open files
                throw e
            }
            node = created
            error = null
            watchFolder(folder, created)
            NotesWidget.refresh(app)
            TasksWidget.refresh(app)
            TaskAlarms.refresh(app)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        refresh(app)
    }

    private var handlerInstalled = false

    /**
     * On Android an exception that escapes any thread closes the whole app. MyFolder's own
     * background threads handle their failures, and this is the safety net behind them:
     * such a thread ends quietly instead of taking the app, and the service, with it.
     */
    private fun keepBackgroundFailuresFromClosingTheApp() {
        if (handlerInstalled) return
        handlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            if (thread.name.startsWith("myfolder-")) {
                error = "Sisäinen virhe: ${failure.javaClass.simpleName}"
            } else {
                previous?.uncaughtException(thread, failure)
            }
        }
    }

    /**
     * Watches the top level of the shared folder so that new files start a scan at once.
     * Changes deeper in the tree are found by the engine's periodic scan.
     */
    /** Where the app keeps its key, its pairing and its record of the shared folder. */
    fun stateDir(context: Context): java.nio.file.Path = File(context.applicationContext.filesDir, "state").toPath()

    @Synchronized
    private fun watchFolder(folder: File, created: PhoneNode) {
        observer?.stopWatching()
        observer = null
        if (!folder.isDirectory) return // started later, once the folder exists (see refresh)
        val mask = FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or
            FileObserver.MOVED_FROM or FileObserver.DELETE
        observer = object : FileObserver(folder, mask) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && path != Names.META_DIR) created.engine.requestScan()
            }
        }.also { it.startWatching() }
    }

    /** The user confirmed that the folder now in place is the shared folder. */
    private val adopting = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Takes the folder now in place into use. A failure is shown as the app's error text, never a crash. */
    fun adoptFolder() {
        val current = node ?: return
        if (!adopting.compareAndSet(false, true)) return // a second tap while the first is at work
        try {
            current.engine.adoptFolder()
            watchFolder(sharedFolder(), current) // the old watch may point at the folder that was moved away
            error = null
        } catch (e: Exception) {
            error = "Kansion käyttöönotto epäonnistui (${e.message ?: e.javaClass.simpleName}). Onko tallennustila täynnä?"
        } finally {
            adopting.set(false)
        }
    }

    fun activityLines(): List<String> = activity.lines()

    private fun addActivity(text: String) = activity.add(text)

    // ---- files the computer sent to this phone ----

    private var unseenArrivals = 0
    private val arrivalLock = Any()

    /** Tells of a received file with a notification of its own: the user is usually at the computer when it arrives. */
    private fun notifyArrival(app: Context, name: String) {
        synchronized(arrivalLock) {
            unseenArrivals++
            val text = if (unseenArrivals == 1) "Vastaanotettu tietokoneelta: $name"
            else "Vastaanotettu tietokoneelta $unseenArrivals tiedostoa, viimeisin: $name"
            try {
                ensureChannel(app)
                val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val notification = Notification.Builder(app, ARRIVALS_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_folder)
                    .setContentTitle("MyFolder")
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                app.getSystemService(NotificationManager::class.java).notify(ARRIVAL_NOTIFICATION_ID, notification)
            } catch (_: Exception) {
                // without the permission to notify, the file is still listed under Tapahtumat
            }
        }
    }

    /** The user has the app open and sees the list of events: the notification has done its job. */
    fun arrivalsSeen(context: Context) {
        synchronized(arrivalLock) {
            if (unseenArrivals == 0) return
            unseenArrivals = 0
            try {
                context.applicationContext.getSystemService(NotificationManager::class.java).cancel(ARRIVAL_NOTIFICATION_ID)
            } catch (_: Exception) {
            }
        }
    }

    fun sendStatus(): SendStatus = try {
        node?.courier?.status() ?: SendStatus.NONE
    } catch (_: Exception) {
        SendStatus.NONE
    }

    // ---- did the phone close the app in the background? ----

    private const val PREFS = "myfolder"
    private const val KEY_CLOSE_SEEN = "closedBySystemSeenAt"

    /** Ways a process ends that mean the system, not the user and not an update, closed the app. */
    private val systemCloseReasons = setOf(
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_OTHER,
        14, // REASON_FREEZER, from Android 14 on
    )

    @Volatile
    private var closeChecked = false

    @Volatile
    private var closedAt: Long? = null

    /**
     * When the system last closed the app while it was meant to keep running, or null if it
     * did not, or if the user has already been told. Looked up once per app start.
     */
    fun closedBySystemAt(context: Context): Long? {
        if (closeChecked) return closedAt
        closedAt = try {
            val app = context.applicationContext
            val seen = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_CLOSE_SEEN, 0)
            val last = app.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull()
            // An update of the app also ends the process; that is not the phone saving battery.
            val updatedAt = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            // When the phone was last started. Whatever ended before that ended because the
            // phone was switched off or restarted, and the service has been started again since.
            val bootedAt = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
            when {
                last == null || last.timestamp <= seen -> null
                last.reason !in systemCloseReasons -> null
                kotlin.math.abs(last.timestamp - updatedAt) < 2 * 60_000L -> null
                last.timestamp < bootedAt + 30_000L -> null
                // Only a process that was doing background work counts: one that merely sat in
                // memory with nothing running is removed by the system as a matter of course.
                last.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> null
                else -> last.timestamp
            }
        } catch (_: Exception) {
            null
        }
        closeChecked = true
        return closedAt
    }

    /** The user has read the note; it is not shown again for this closing. */
    fun acknowledgeClosedBySystem(context: Context) {
        val at = closedAt ?: return
        closedAt = null
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_CLOSE_SEEN, at).apply()
        } catch (_: Exception) {
        }
    }

    private fun listener(app: Context) = object : NodeListener {
        override fun onActivity(kind: ActivityKind, path: String) {
            // Notes and tasks are stored all the time while they are used: not events for the list.
            if (Names.isNote(path)) NotesWidget.refresh(app) else if (!Names.isOwn(path)) addActivity(Texts.activity(kind, path))
        }

        override fun onNotesChanged() = NotesWidget.refresh(app)

        override fun onTasksChanged() {
            // The change may have come over the network while the phone sleeps. It is kept awake for
            // the moment that setting the next reminder takes.
            try {
                val lock = taskLock ?: app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyFolder:tasks").also {
                    it.setReferenceCounted(false)
                    taskLock = it
                }
                lock.acquire(5_000L)
            } catch (_: Exception) {
            }
            background.execute { TasksWidget.refresh(app) }
            TaskAlarms.refresh(app)
        }

        override fun onSendsChanged() {
            background.execute { refresh(app) }
        }

        override fun onFileArrived(name: String, file: Path) {
            // Tell the media library, so that a received photo shows up in the gallery.
            MediaScannerConnection.scanFile(app, arrayOf(file.toString()), null, null)
            addActivity(Texts.fileArrived(name, file.parent?.fileName?.toString() ?: ""))
            notifyArrival(app, name)
        }

        override fun onFileDelivered(name: String) = addActivity(Texts.fileDelivered(name))

        override fun onFileWritten(file: Path) {
            if (file.parent?.fileName?.toString() == Names.NOTES_DIR) return
            // Tell the media library, so that received photos show up in the gallery.
            MediaScannerConnection.scanFile(app, arrayOf(file.toString()), null, null)
        }

        override fun onStateChanged() {
            background.execute { refresh(app) }
        }

        override fun onLinkState(state: LinkState, detail: String) {
            background.execute { refresh(app) }
        }
    }

    private var lastNotified: Pair<String, Int?>? = null

    /** Lets the processor sleep again; called when the service ends for any reason. */
    fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
    }

    /** Updates the ongoing notification and holds the processor awake only while files are moving. */
    private fun refresh(app: Context) {
        val current = node
        // The folder is watched only while it is known to be the shared folder; when it comes
        // back after being away, the watch is started again on the folder that is there now.
        val folderOk = current != null && current.engine.folderProblem() == null && sharedFolder().isDirectory
        if (!folderOk && observer != null) {
            synchronized(this) {
                observer?.stopWatching()
                observer = null
            }
        }
        if (current != null && folderOk && observer == null) watchFolder(sharedFolder(), current)
        val status = try {
            current?.engine?.status() // read once for everything below
        } catch (_: Exception) {
            null
        }
        val sends = sendStatus()
        // Awake only while files are really moving. Something that is merely waiting for a
        // retry (a full disk, a locked file) must not keep the phone awake.
        val syncing = status?.transferring == true || sends.busy
        try {
            if (syncing) {
                val lock = wakeLock ?: app.getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyFolder:sync").also {
                        it.setReferenceCounted(false)
                        wakeLock = it
                    }
                lock.acquire(3 * 60 * 1000L) // renewed as the transfer goes on; runs out by itself if it stalls
            } else {
                wakeLock?.let { if (it.isHeld) it.release() }
            }
        } catch (_: Exception) {
        }
        if (serviceRunning) {
            try {
                val shown = statusLine(status, sends) to (sends.transfer ?: status?.transfer)?.percent
                // The same text is not sent again: Android limits how often an app may update its
                // notification, and a flood of identical updates can crowd out the one that matters.
                if (shown != lastNotified) {
                    lastNotified = shown
                    app.getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, buildNotification(app, shown.first, shown.second))
                }
            } catch (_: Exception) {
            }
        }
    }

    /** Added to the status notification when the trash holds a lot, so that it is not forgotten. */
    private fun trashNote(): String {
        val bytes = try {
            node?.engine?.trashStats()?.bytes ?: 0L
        } catch (_: Exception) {
            0L
        }
        return if (bytes >= 500L shl 20) " · Roskakorissa ${Format.size(bytes)}" else ""
    }

    fun statusLine(known: io.github.joonaduuniagentti.myfolder.core.sync.EngineStatus? = null, sends: SendStatus = sendStatus()): String =
        statusText(known, sends) + trashNote()

    private fun statusText(known: io.github.joonaduuniagentti.myfolder.core.sync.EngineStatus?, sends: SendStatus): String {
        val current = node ?: return error?.let { "Virhe: $it" } ?: "Käynnistyy"
        if (current.engine.folderProblem() != null) return "Jakokansio puuttuu – avaa MyFolder"
        return when (current.linkState) {
            LinkState.NOT_PAIRED -> "Ei paritettu"
            LinkState.PAIRING -> "Paritus käynnissä"
            LinkState.WAITING -> "Odottaa tietokonetta"
            LinkState.REFUSED -> "Yhteys hylätty"
            LinkState.CONNECTED -> Texts.statusShort(known ?: current.engine.status(), sends)
        }
    }

    fun ensureChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, "Synkronointi", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Näyttää, että MyFolder on käynnissä"
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
        val arrivals = NotificationChannel(ARRIVALS_CHANNEL_ID, "Vastaanotetut tiedostot", NotificationManager.IMPORTANCE_DEFAULT)
        arrivals.description = "Kertoo, kun tietokoneelta lähetetty tiedosto on tallennettu puhelimeen"
        manager.createNotificationChannel(arrivals)
        val reminders = NotificationChannel(REMINDERS_CHANNEL_ID, "Tehtävien muistutukset", NotificationManager.IMPORTANCE_HIGH)
        reminders.description = "Muistuttaa tehtävästä, jolle on annettu kellonaika"
        manager.createNotificationChannel(reminders)
    }

    /** [percent] adds a progress bar for the file being transferred. */
    fun buildNotification(context: Context, text: String, percent: Int? = null): Notification {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_folder)
            .setContentTitle("MyFolder")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { if (percent != null) setProgress(100, percent, false) }
            .build()
    }
}
