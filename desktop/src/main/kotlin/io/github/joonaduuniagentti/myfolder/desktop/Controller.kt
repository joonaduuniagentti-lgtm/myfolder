package io.github.joonaduuniagentti.myfolder.desktop

import io.github.joonaduuniagentti.myfolder.core.CoreInfo
import io.github.joonaduuniagentti.myfolder.core.app.ActivityEntry
import io.github.joonaduuniagentti.myfolder.core.app.ActivityLog
import io.github.joonaduuniagentti.myfolder.core.app.ComputerNode
import io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.app.NodeConfig
import io.github.joonaduuniagentti.myfolder.core.app.NodeListener
import io.github.joonaduuniagentti.myfolder.core.net.PrivateNet
import io.github.joonaduuniagentti.myfolder.core.net.WindowsRoutes
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.DestinationResult
import io.github.joonaduuniagentti.myfolder.core.send.SendStatus
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.ActivityKind
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictChoice
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictInfo
import io.github.joonaduuniagentti.myfolder.core.sync.EngineStatus
import io.github.joonaduuniagentti.myfolder.core.sync.FolderCheck
import io.github.joonaduuniagentti.myfolder.core.sync.MassDeletion
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.Problem
import io.github.joonaduuniagentti.myfolder.core.sync.StorageInfo
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import io.github.joonaduuniagentti.myfolder.core.sync.TrashItem
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import io.github.joonaduuniagentti.myfolder.core.tasks.OldTasks
import io.github.joonaduuniagentti.myfolder.core.tasks.Reminder
import io.github.joonaduuniagentti.myfolder.core.tasks.Reminders
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import java.io.IOException
import java.net.InetAddress
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** What the window shows, read in one go. */
data class Snapshot(
    val linkState: LinkState,
    val linkDetail: String,
    val peerName: String?,
    val status: EngineStatus?,
    val problems: List<Problem>,
    val activity: List<ActivityEntry>,
    val folder: String,
    val manualAddress: String,
    val pairingSecret: String?,
    val error: String?,
    val autostart: Boolean,
    val storage: StorageInfo?,
    val trashPolicy: TrashPolicy?,
    val conflicts: List<ConflictInfo>,
    val massDeletion: MassDeletion?,
    /** Files being sent to the phone one by one, and what is arriving from it. */
    val sends: SendStatus = SendStatus.NONE,
    /** Where files sent from the phone are saved. */
    val inbox: String = "",
)

/** Something worth a notification at the edge of the screen. */
data class Notice(val kind: Kind, val name: String) {
    enum class Kind {
        /** A file from the phone was saved. */
        ARRIVED,

        /** The phone confirmed that it has the file. */
        DELIVERED,

        /** A file was put in the queue from outside the window (the right-click menu). */
        QUEUED,

        /** Something that was asked to be sent cannot be: a folder, or a file that is not there. */
        REFUSED,
    }
}

/** What became of a request to send files. */
class SendOutcome(val queued: List<String>, val refused: List<String>)

/** User settings, kept in a small properties file in the app's data directory. */
class Settings(private val file: Path) {
    var folder: Path = Paths.get(System.getProperty("user.home"), "Jakokansio")
    var manualAddress: String = ""
    var port: Int = CoreInfo.DEFAULT_PORT
    var firstRun: Boolean = true

    /** Which look the window has; see ThemeChoice. */
    @Volatile
    var theme: String = ""

    init {
        if (Files.exists(file)) {
            // The file exists, so this is not a first run, whatever happens below: defaults
            // must never be written over settings that only failed to load this time.
            firstRun = false
            try {
                val properties = Properties()
                properties.load(java.io.InputStreamReader(java.io.ByteArrayInputStream(AtomicFile.readWithRetries(file)), Charsets.UTF_8))
                properties.getProperty("folder")?.takeIf { it.isNotBlank() }?.let { folder = Paths.get(it) }
                manualAddress = properties.getProperty("manualAddress", "")
                theme = properties.getProperty("theme", "")
                port = properties.getProperty("port")?.toIntOrNull() ?: CoreInfo.DEFAULT_PORT
            } catch (_: Exception) {
                // Unreadable settings: the defaults are used for this run.
            }
        }
    }

    fun save() {
        val properties = Properties()
        properties.setProperty("folder", folder.toString())
        properties.setProperty("manualAddress", manualAddress)
        properties.setProperty("theme", theme)
        properties.setProperty("port", port.toString())
        val bytes = java.io.ByteArrayOutputStream()
        bytes.writer().use { properties.store(it, "MyFolder settings") }
        AtomicFile.write(file, bytes.toByteArray())
        firstRun = false
    }
}

/** Runs the computer side of MyFolder and answers the window's questions about it. */
class Controller(val stateDir: Path = defaultStateDir()) {
    val settings = Settings(stateDir.resolve("settings.properties"))

    @Volatile
    private var node: ComputerNode? = null

    @Volatile
    private var watcher: FolderWatcher? = null

    @Volatile
    private var shownSecret: String? = null

    @Volatile
    private var error: String? = null

    @Volatile
    private var autostart = false
    /** The list under Tapahtumat. */
    private val activity = ActivityLog()

    fun removeActivity(id: Long) = activity.remove(id)

    fun clearActivity() = activity.clear()
    private var instanceLock: FileLock? = null

    /** False if another MyFolder is already running for this user. */
    fun acquireInstanceLock(): Boolean = try {
        Files.createDirectories(stateDir)
        val channel = FileChannel.open(stateDir.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        instanceLock = channel.tryLock()
        instanceLock != null
    } catch (_: IOException) {
        true // if the lock cannot even be tried, do not block the app
    } catch (_: java.nio.channels.OverlappingFileLockException) {
        false
    }

    @Synchronized
    fun start() {
        if (node != null) return
        try {
            if (settings.firstRun) {
                settings.save()
                Autostart.enable() // on by default; the window has a switch
            }
            autostart = Autostart.isEnabled()
            // The engine creates the folder on first use. It is never recreated after that:
            // a missing folder must not look like a folder from which everything was deleted.
            val created = ComputerNode(
                NodeConfig(
                    sharedFolder = settings.folder,
                    stateDir = stateDir,
                    deviceName = computerName(),
                    deviceLabel = "tietokone",
                    port = settings.port,
                    inbox = defaultInbox(settings.folder),
                ),
                candidates = ::candidates,
                listener = object : NodeListener {
                    override fun onActivity(kind: ActivityKind, path: String) = log(kind, path)

                    override fun onFileArrived(name: String, file: Path) {
                        log(Texts.fileArrived(name, file.parent?.fileName?.toString() ?: ""))
                        notice(Notice.Kind.ARRIVED, name)
                    }

                    override fun onFileDelivered(name: String) {
                        log(Texts.fileDelivered(name))
                        notice(Notice.Kind.DELIVERED, name)
                    }
                },
            )
            try {
                created.start()
            } catch (e: Exception) {
                created.close() // do not leave a half-started node with open files behind
                throw e
            }
            node = created
            error = null
            startWatcher()
            watchForSendRequests()
            // The entries in the right-click menu point at the installed app; they are written
            // again at every start, so that they are right after an update or a reinstall too.
            thread(name = "myfolder-menu", isDaemon = true) { SendHook.install() }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    // ---- sending single files to the phone ----

    private val notices = ArrayList<Notice>()

    private fun notice(kind: Notice.Kind, name: String) {
        synchronized(notices) {
            if (notices.size < 500) notices += Notice(kind, name)
        }
    }

    val isConnected: Boolean get() = node?.linkState == LinkState.CONNECTED

    /** What has happened since the last call that the user should hear of. */
    fun takeNotices(): List<Notice> = synchronized(notices) {
        notices.toList().also { notices.clear() }
    }

    /** Puts files in the queue for the phone. Folders and files that are not there are refused. */
    fun sendFiles(paths: List<Path>): SendOutcome {
        val courier = node?.courier
        val queued = ArrayList<String>()
        val refused = ArrayList<String>()
        for (path in paths) {
            val name = path.fileName?.toString() ?: path.toString()
            val id = try {
                courier?.queueFile(path)
            } catch (_: Exception) {
                null
            }
            if (id != null) queued += name else refused += name
        }
        return SendOutcome(queued, refused)
    }

    fun cancelSend(id: String) {
        node?.courier?.cancel(id)
    }

    fun retrySend(id: String) {
        node?.courier?.retry(id)
    }

    val inbox: Path get() = node?.courier?.destination() ?: defaultInbox(settings.folder)

    /** Changes where files from the phone are saved. Returns a message for the user if the folder cannot be used. */
    fun setInbox(folder: Path): String? = when (node?.courier?.setDestination(folder)) {
        DestinationResult.OK -> null
        DestinationResult.INSIDE_SHARED_FOLDER ->
            "Vastaanottokansio ei voi olla jakokansio eikä sen sisällä: tiedostot synkronoituisivat heti takaisin puhelimeen. " +
                "Valitse toinen kansio."
        DestinationResult.NOT_WRITABLE -> "Tähän kansioon ei voi tallentaa. Valitse toinen kansio."
        null -> "MyFolder ei ole käynnissä."
    }

    private val sendRequests: Path get() = stateDir.resolve(SEND_REQUESTS)

    @Volatile
    private var requestWatch: Thread? = null

    /**
     * Picks up what the right-click menu asks to be sent. The small program behind the menu
     * entries (desktop/helper) leaves a file that lists the chosen files; requests left
     * while MyFolder was not running are picked up at the next start.
     */
    @Synchronized
    private fun watchForSendRequests() {
        if (requestWatch?.isAlive == true) return
        requestWatch = thread(name = "myfolder-requests", isDaemon = true) {
            while (true) {
                try {
                    Thread.sleep(300)
                    takeSendRequests()
                } catch (_: InterruptedException) {
                    return@thread
                } catch (_: Exception) {
                }
            }
        }
    }

    internal fun takeSendRequests() {
        if (node == null || !Files.isDirectory(sendRequests)) return
        val requests = FileOps.list(sendRequests).filter { it.fileName.toString().endsWith(".txt") }
        for (request in requests) {
            val lines = try {
                String(Files.readAllBytes(request), Charsets.UTF_8).lines().map { it.trim() }.filter { it.isNotEmpty() }
            } catch (_: IOException) {
                continue // still being written, or locked for a moment: read on the next round
            }
            try {
                Files.deleteIfExists(request)
            } catch (_: IOException) {
                continue // a request that cannot be removed would be sent again and again
            }
            val paths = lines.mapNotNull {
                try {
                    Paths.get(it)
                } catch (_: Exception) {
                    null
                }
            }
            val outcome = sendFiles(paths)
            for (name in outcome.queued) notice(Notice.Kind.QUEUED, name)
            for (name in outcome.refused) notice(Notice.Kind.REFUSED, name)
        }
    }

    /** (Re)starts watching the shared folder for changes. Without a folder there is nothing to watch yet. */
    @Synchronized
    private fun startWatcher() {
        watcher?.close()
        watcher = null
        val current = node ?: return
        if (!Files.isDirectory(settings.folder) || current.engine.folderProblem() != null) return
        watcher = try {
            FolderWatcher(settings.folder) { current.engine.requestScan() }.also { it.start() }
        } catch (_: Exception) {
            null // the periodic scan still runs
        }
    }

    @Synchronized
    private fun stopWatcher() {
        watcher?.close()
        watcher = null
    }

    @Synchronized
    fun stop() {
        watcher?.close()
        watcher = null
        requestWatch?.interrupt()
        requestWatch = null
        node?.close()
        node = null
        shownSecret = null
    }

    /**
     * Moves the shared folder. The devices stay paired; the new folder is merged like a first sync.
     * Returns a message for the user if the folder cannot be used as a shared folder.
     */
    @Synchronized
    fun changeFolder(folder: Path): String? {
        folderObjection(folder)?.let { return it }
        if (isCurrentFolder(folder)) return null // nothing changes; the index stays as it is
        stop()
        // The index describes the old folder, so it must not be applied to the new one. The
        // record of the folder goes first: without it no folder is accepted, so a failure
        // half-way can never pair the old index with the new folder.
        val folderId = stateDir.resolve("folder-id")
        val oldId = try {
            if (Files.exists(folderId)) Files.readAllBytes(folderId) else null
        } catch (_: IOException) {
            null
        }
        try {
            Files.deleteIfExists(folderId)
            Files.deleteIfExists(stateDir.resolve("index.journal"))
        } catch (e: IOException) {
            // The change is called off. The old folder's record is put back, so that the old
            // folder is still recognised as the shared folder.
            try {
                if (oldId != null && !Files.exists(folderId)) AtomicFile.write(folderId, oldId)
            } catch (_: IOException) {
            }
            start()
            return "Kansion vaihto ei onnistunut, koska MyFolderin omia tiedostoja ei voitu päivittää (${e.message}). " +
                "Yritä hetken kuluttua uudelleen."
        }
        // What else was remembered about the old folder: a deletion waiting for a decision, files
        // being fetched back, when its trash was filled, when it was last in sync.
        for (name in listOf("refetch", "held-deletion", "trash-times", "last-synced")) {
            try {
                Files.deleteIfExists(stateDir.resolve(name))
            } catch (_: IOException) {
            }
        }
        settings.folder = folder
        settings.save()
        start()
        return null
    }

    fun isCurrentFolder(folder: Path): Boolean =
        folder.toAbsolutePath().normalize().toString().equals(settings.folder.toAbsolutePath().normalize().toString(), ignoreCase = true)

    /** True if [folder] already holds something (other than MyFolder's own hidden folder). */
    fun hasContent(folder: Path): Boolean = try {
        FileOps.list(folder).any { it.fileName.toString() != Names.META_DIR }
    } catch (_: IOException) {
        false
    }

    private fun current(): Path = settings.folder.toAbsolutePath().normalize()

    /** True if the configured folder is in place and is the folder the index describes. */
    fun folderIsVerified(): Boolean =
        node?.engine?.folderProblem() == null && FolderCheck.matches(settings.folder, stateDir) &&
            Files.isDirectory(settings.folder)

    /** Why [folder] must not be the shared folder, or null if it is fine. */
    fun folderObjection(folder: Path): String? {
        val chosen = folder.toAbsolutePath().normalize()
        val home = Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize()
        val state = stateDir.toAbsolutePath().normalize()
        val system = listOf("SystemRoot", "ProgramFiles", "ProgramFiles(x86)", "ProgramData", "APPDATA", "LOCALAPPDATA")
            .mapNotNull { System.getenv(it) }.map { Paths.get(it).toAbsolutePath().normalize() }
        return when {
            chosen.parent == null -> "Koko asemaa ei voi käyttää jakokansiona. Valitse tai luo asemalle kansio."
            !isCurrentFolder(chosen) && current().let { chosen.startsWith(it) || it.startsWith(chosen) } ->
                "Uusi jakokansio ei voi olla nykyisen jakokansion sisällä eikä sen yläkansio: tiedostot kahdentuisivat. " +
                    "Valitse erillinen kansio."
            chosen == home || home.startsWith(chosen) ->
                "Kotikansiota ei voi käyttää jakokansiona. Valitse sen sisältä oma kansio, esimerkiksi Jakokansio."
            state.startsWith(chosen) || chosen.startsWith(state) ->
                "Tämä kansio sisältää MyFolderin omat tiedot. Valitse toinen kansio."
            system.any { chosen.startsWith(it) || it.startsWith(chosen) } ->
                "Windowsin tai ohjelmien kansiota ei voi käyttää jakokansiona. Valitse toinen kansio."
            inbox.toAbsolutePath().normalize().startsWith(chosen) ->
                "Tässä kansiossa tai sen sisällä on kansio, johon puhelimesta lähetetyt tiedostot tallennetaan. " +
                    "Valitse toinen kansio, tai vaihda ensin vastaanottokansio."
            else -> null
        }
    }

    /** The user confirmed that the folder now at the configured place is the shared folder. */
    /** Returns a message for the user if the folder could not be taken into use. */
    fun adoptFolder(): String? = try {
        node?.engine?.adoptFolder()
        startWatcher() // the old watch may point at the folder that was moved away
        null
    } catch (e: Exception) {
        "Kansion käyttöönotto epäonnistui: ${e.message ?: e.javaClass.simpleName}. Onko levy täynnä?"
    }

    fun trashItems(): List<TrashItem> = node?.engine?.trashItems() ?: emptyList()

    /** False if the file could not be deleted, for example because it is open in another program. */
    fun deleteFromTrash(id: String): Boolean = (node?.engine?.deleteFromTrash(listOf(id)) ?: 0) > 0

    /** False if something was left in the trash. */
    fun emptyTrash(): Boolean = node?.engine?.emptyTrash() == true

    fun restoreFromTrash(id: String) {
        node?.engine?.restoreFromTrash(id)
    }

    val trashFolder: Path get() = settings.folder.resolve(Names.META_DIR).resolve("trash")

    fun trashPolicy(): TrashPolicy? = node?.engine?.trashPolicy()

    fun setTrashPolicy(policy: TrashPolicy) {
        node?.engine?.setTrashPolicy(policy)
    }

    /** False if a file is being received right now, so nothing was deleted. */
    fun deleteUnfinished(): Boolean = node?.engine?.deleteUnfinished() == true

    /** Two versions of one file. Notes are left out: they show their versions in their own list. */
    fun conflicts(): List<ConflictInfo> = node?.engine?.conflicts()?.filterNot { Names.isOwn(it.copyPath) } ?: emptyList()

    fun resolveConflict(copyPath: String, choice: ConflictChoice) {
        node?.engine?.resolveConflict(copyPath, choice)
    }

    fun confirmMassDeletion() {
        node?.engine?.confirmMassDeletion()
    }

    fun restoreMassDeletion() {
        node?.engine?.restoreMassDeletion()
    }

    // ---- closing when asked to from outside (the installer of a newer version) ----

    private val quitRequest: Path get() = stateDir.resolve(QUIT_REQUEST)
    private val showRequest: Path get() = stateDir.resolve(SHOW_REQUEST)

    /**
     * Asks the MyFolder that is already running to show its window, as a second start from the
     * Start menu does. Returns false if the running app did not take the request within a few
     * seconds (a version from before 0.4.1 does not look for it).
     */
    fun askRunningAppToShowItself(): Boolean {
        try {
            AtomicFile.write(showRequest, "show".toByteArray())
        } catch (_: IOException) {
            return false
        }
        val deadline = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < deadline) {
            if (!Files.exists(showRequest)) return true
            Thread.sleep(100)
        }
        try {
            Files.deleteIfExists(showRequest)
        } catch (_: IOException) {
        }
        return false
    }

    /**
     * Watches for a request to close. The installer of a newer version leaves one, so that
     * the app ends in an orderly way and its files can be replaced. [onQuit] runs once.
     * Also watches for a request to show the window ([onShow]), left by a second start of the app.
     */
    fun watchForQuitRequest(onShow: () -> Unit = {}, onQuit: () -> Unit) {
        for (leftover in listOf(quitRequest, showRequest)) {
            try {
                Files.deleteIfExists(leftover) // a leftover from an earlier run is not a request to this one
            } catch (_: IOException) {
            }
        }
        thread(name = "myfolder-quit-watch", isDaemon = true) {
            while (true) {
                try {
                    Thread.sleep(250)
                    if (Files.exists(showRequest)) {
                        try {
                            Files.deleteIfExists(showRequest)
                        } catch (_: IOException) {
                        }
                        onShow()
                    }
                    if (Files.exists(quitRequest)) {
                        try {
                            Files.deleteIfExists(quitRequest)
                        } catch (_: IOException) {
                        }
                        onQuit()
                        return@thread
                    }
                } catch (_: InterruptedException) {
                    return@thread
                } catch (_: Exception) {
                }
            }
        }
    }

    fun setManualAddress(address: String) {
        settings.manualAddress = address.trim()
        settings.save()
        node?.retryNow()
    }

    fun setAutostart(enabled: Boolean) {
        if (enabled) Autostart.enable() else Autostart.disable()
        autostart = Autostart.isEnabled()
    }

    fun beginPairing() {
        shownSecret = node?.beginPairing()
    }

    fun cancelPairing() {
        node?.cancelPairing()
        shownSecret = null
    }

    fun unpair() {
        node?.unpair()
        shownSecret = null
    }

    fun syncNow() {
        node?.engine?.requestScan()
        node?.retryNow()
    }

    fun snapshot(): Snapshot {
        val current = node
        if (current != null && !current.isPairingOpen) shownSecret = null
        // The folder is watched only while it is known to be the shared folder. A watch keeps the
        // folder open, and Windows then refuses to rename or remove it: a folder that took the
        // shared folder's place could not be moved out of the way.
        val folderOk = current != null && current.engine.folderProblem() == null
        if (!folderOk && watcher != null) stopWatcher()
        if (folderOk && watcher == null && Files.isDirectory(settings.folder)) startWatcher()
        return Snapshot(
            linkState = current?.linkState ?: LinkState.NOT_PAIRED,
            linkDetail = current?.linkDetail ?: "",
            peerName = current?.peers?.name,
            status = current?.engine?.status(),
            problems = current?.engine?.problems() ?: emptyList(),
            activity = activity.entries(),
            folder = settings.folder.toString(),
            manualAddress = settings.manualAddress,
            pairingSecret = shownSecret,
            error = error,
            autostart = autostart,
            storage = current?.engine?.storage(),
            trashPolicy = current?.engine?.trashPolicy(),
            conflicts = conflicts(),
            massDeletion = current?.engine?.massDeletion(),
            sends = current?.courier?.status() ?: SendStatus.NONE,
            inbox = inbox.toString(),
        )
    }

    /** Where the phone might be: the address the user typed, then every default gateway. */
    private fun candidates(): List<String> {
        val result = ArrayList<String>()
        settings.manualAddress.takeIf { PrivateNet.parseIpv4(it) != null }?.let { result += it }
        result += Gateways.query().map { it.gateway }
        return result
    }

    private fun log(kind: ActivityKind, path: String) {
        // Notes and tasks are stored all the time while they are used: not events for the list.
        if (!Names.isOwn(path)) log(Texts.activity(kind, path))
    }

    /** The notes, or null while MyFolder is not running. */
    val notes: NotesStore? get() = node?.notes

    /** The tasks, or null while MyFolder is not running. */
    val tasks: TasksStore? get() = node?.tasks

    private val reminders = Reminders(stateDir.resolve("tasks").resolve("muistutettu"))

    /** The tasks whose time has come since the last time this was asked. */
    fun takeReminders(): List<Reminder> = tasks?.let { reminders.take(it.board) } ?: emptyList()

    /** The data of the old "Tehtävät" app of this user, if there is any. */
    private fun oldTasksFile(): Path? {
        val roaming = System.getenv("APPDATA")?.takeIf { it.isNotBlank() } ?: return null
        return Paths.get(roaming, "Tehtävät", "data.json").takeIf { Files.isRegularFile(it) }
    }

    fun hasOldTasks(): Boolean = oldTasksFile() != null

    /** Takes in the old app's tasks from [chosen], or from its own data file. Returns what to tell the user. */
    fun importOldTasks(chosen: Path?): String {
        val file = chosen ?: oldTasksFile() ?: return "Vanhan sovelluksen tietoja ei löytynyt tältä tietokoneelta."
        val current = node ?: return "MyFolder ei ole vielä käynnissä."
        return try {
            OldTasks.take(Files.readAllBytes(file), current.tasks, current.notes)
        } catch (e: IOException) {
            "Tiedostoa ei voitu lukea: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Remembers the look of the window. */
    fun setTheme(key: String) {
        settings.theme = key
        try {
            settings.save()
        } catch (_: IOException) {
        }
    }

    private fun log(text: String) = activity.add(text)

    private fun computerName(): String =
        System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }
            ?: try {
                InetAddress.getLocalHost().hostName
            } catch (_: IOException) {
                "Tietokone"
            }

    companion object {
        /** A file with this name in the data folder asks the running app to close. */
        const val QUIT_REQUEST = "quit-request"

        /** A file with this name in the data folder asks the running app to show its window. */
        const val SHOW_REQUEST = "show-request"

        /** The folder in the data folder where the right-click menu leaves its requests. */
        const val SEND_REQUESTS = "send-requests"

        /**
         * Where files from the phone go until the user chooses another folder: the user's
         * downloads. If the downloads folder is the shared folder or inside it, a folder of its
         * own is used instead, because a file saved into the shared folder would be synced
         * straight back to the phone.
         */
        fun defaultInbox(sharedFolder: Path): Path {
            val home = Paths.get(System.getProperty("user.home"))
            val downloads = home.resolve("Downloads").toAbsolutePath().normalize()
            return if (downloads.startsWith(sharedFolder.toAbsolutePath().normalize())) home.resolve("MyFolder-vastaanotetut") else downloads
        }

        fun defaultStateDir(): Path {
            val localAppData = System.getenv("LOCALAPPDATA")
            return if (!localAppData.isNullOrBlank()) Paths.get(localAppData, "MyFolder-data") // not the install folder, which an update may replace
            else Paths.get(System.getProperty("user.home"), ".myfolder-app")
        }
    }
}

/** Default gateways of this computer, read from the Windows routing table. */
object Gateways {
    fun query() = try {
        val process = ProcessBuilder("route", "print", "-4").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader(Charset.defaultCharset()).use { it.readText() }
        if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
        WindowsRoutes.parseDefaultRoutes(output)
    } catch (_: IOException) {
        emptyList()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        emptyList()
    }
}

/**
 * The entries "Lähetä puhelimeen" in the right-click menu of Windows and "Puhelimeen (MyFolder)"
 * in its "Lähetä kohteeseen" menu. Both start a small program packaged with the app
 * (desktop/helper/MyFolderSend.cs), which also writes the entries: it is a Windows program
 * and can do that directly.
 */
object SendHook {
    /** The packaged helper, or null when not running from the installed app. */
    fun helper(): Path? {
        val resources = System.getProperty("compose.application.resources.dir") ?: return null
        return Paths.get(resources, "MyFolderSend.exe").takeIf { Files.isRegularFile(it) }
    }

    fun install() {
        val helper = helper() ?: return
        val app = Autostart.executable() ?: return
        run(helper.toString(), "--install", app)
    }

    /** Checks that the helper is in the package and starts on this Windows. Used by the self-test. */
    fun selfCheck(): String? {
        if (Autostart.executable() == null) return null // not the packaged app; nothing to check
        val helper = helper() ?: return "the send helper is missing from the package"
        val code = run(helper.toString(), "--check")
        return if (code == 0) null else "the send helper ended with code $code"
    }

    private fun run(vararg command: String): Int = try {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        process.inputStream.use { it.readBytes() }
        if (process.waitFor(20, TimeUnit.SECONDS)) process.exitValue() else -1
    } catch (_: IOException) {
        -1
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        -1
    }
}

/** Starts MyFolder when the user signs in to Windows, through the per-user Run key. */
object Autostart {
    private const val KEY = """HKCU\Software\Microsoft\Windows\CurrentVersion\Run"""
    private const val VALUE = "MyFolder"

    /** Path of the installed MyFolder.exe, or null when not running from the installed app. */
    internal fun executable(): String? =
        ProcessHandle.current().info().command().orElse(null)?.takeIf { it.endsWith("MyFolder.exe", ignoreCase = true) }

    /**
     * The value is written through a .reg file. Passing it to reg.exe as an argument breaks
     * when the path has a space (a user name like "Etunimi Sukunimi"), because the quotes
     * inside the value do not survive the command line.
     */
    fun enable() {
        val exe = executable() ?: return
        val file = Files.createTempFile("myfolder-autostart", ".reg")
        try {
            Files.write(file, regFile(exe))
            run("reg", "import", file.toString())
        } catch (_: IOException) {
        } finally {
            try {
                Files.deleteIfExists(file)
            } catch (_: IOException) {
            }
        }
    }

    /** A registry file that starts [exe] with `--background`; UTF-16 so that any user name works. */
    internal fun regFile(exe: String): ByteArray {
        val escaped = exe.replace("\\", "\\\\").replace("\"", "\\\"")
        val text = "Windows Registry Editor Version 5.00\r\n\r\n" +
            "[HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Run]\r\n" +
            "\"$VALUE\"=\"\\\"$escaped\\\" --background\"\r\n"
        return byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
    }

    /** What Windows will run at sign-in, or null if autostart is off. */
    fun currentCommand(): String? = try {
        val process = ProcessBuilder("reg", "query", KEY, "/v", VALUE).redirectErrorStream(true).start()
        val output = String(process.inputStream.readBytes())
        if (process.waitFor() == 0) output.lineSequence().firstOrNull { it.contains("REG_SZ") }?.substringAfter("REG_SZ")?.trim() else null
    } catch (_: Exception) {
        null
    }

    /** Turns autostart on and off again and reports whether the stored command is right. Used by the self-test. */
    fun selfCheck(): String? {
        val exe = executable() ?: return null // not the installed app; nothing to check
        val before = currentCommand()
        // A value that points somewhere else belongs to an installed copy; it is left alone.
        if (before != null && before != "\"$exe\" --background") return null
        enable()
        val stored = currentCommand()
        if (before == null) disable()
        return if (stored == "\"$exe\" --background") null else "autostart command is [$stored]"
    }

    fun disable() {
        run("reg", "delete", KEY, "/v", VALUE, "/f")
    }

    fun isEnabled(): Boolean = run("reg", "query", KEY, "/v", VALUE) == 0

    private fun run(vararg command: String): Int = try {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        process.inputStream.use { it.readBytes() }
        if (process.waitFor(10, TimeUnit.SECONDS)) process.exitValue() else -1
    } catch (_: IOException) {
        -1
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        -1
    }
}

/**
 * Tells the engine when something changes in the shared folder, so that a change is
 * picked up at once instead of at the next periodic scan. Windows can watch a whole
 * folder tree with one registration; if that is not available the periodic scan remains.
 */
class FolderWatcher(private val folder: Path, private val onChange: () -> Unit) : AutoCloseable {
    @Volatile
    private var service: java.nio.file.WatchService? = null

    fun start() {
        try {
            val created = folder.fileSystem.newWatchService()
            val kinds = arrayOf<WatchEvent.Kind<*>>(
                StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE,
            )
            folder.register(created, kinds, fileTreeModifier() ?: run {
                created.close()
                return
            })
            service = created
            thread(name = "myfolder-watcher", isDaemon = true) { loop(created) }
        } catch (_: Exception) {
            // No watching on this system: the engine's periodic scan still finds changes.
        }
    }

    private fun loop(service: java.nio.file.WatchService) {
        try {
            while (true) {
                val key = service.take()
                val ownFilesOnly = key.pollEvents().all { event ->
                    val changed = event.context() as? Path
                    changed != null && changed.startsWith(Names.META_DIR)
                }
                if (!ownFilesOnly) onChange()
                if (!key.reset()) break
            }
        } catch (_: InterruptedException) {
        } catch (_: java.nio.file.ClosedWatchServiceException) {
        }
    }

    /** The Windows-only "watch the whole tree" option, looked up by name so the code runs elsewhere too. */
    private fun fileTreeModifier(): WatchEvent.Modifier? = try {
        @Suppress("UNCHECKED_CAST")
        val enumClass = Class.forName("com.sun.nio.file.ExtendedWatchEventModifier") as Class<out Enum<*>>
        enumClass.enumConstants.first { it.name == "FILE_TREE" } as WatchEvent.Modifier
    } catch (_: Throwable) {
        null
    }

    override fun close() {
        try {
            service?.close()
        } catch (_: IOException) {
        }
    }
}
