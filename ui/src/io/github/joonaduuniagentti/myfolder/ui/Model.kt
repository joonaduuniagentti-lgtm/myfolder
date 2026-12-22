package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.joonaduuniagentti.myfolder.core.app.ActivityEntry
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.SendStatus
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictChoice
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictInfo
import io.github.joonaduuniagentti.myfolder.core.sync.EngineStatus
import io.github.joonaduuniagentti.myfolder.core.sync.MassDeletion
import io.github.joonaduuniagentti.myfolder.core.sync.Problem
import io.github.joonaduuniagentti.myfolder.core.sync.StorageInfo
import io.github.joonaduuniagentti.myfolder.core.sync.TrashItem
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import kotlin.concurrent.thread

/** What Android has allowed the app to do. The computer asks for nothing. */
data class Permissions(val storage: Boolean, val localNetwork: Boolean, val notifications: Boolean, val battery: Boolean) {
    /** True when the permissions without which nothing works are there. */
    val enough: Boolean get() = storage && localNetwork
    val all: Boolean get() = enough && notifications && battery
}

/** Everything the screens show, read in one go on a background thread. */
data class AppState(
    val onPhone: Boolean,
    val version: String,
    val permissions: Permissions? = null,
    val running: Boolean = true,
    val error: String? = null,
    /** Why the state could not be read just now. */
    val readError: String? = null,
    /** What came of the user's last action. */
    val message: String? = null,
    val linkState: LinkState = LinkState.NOT_PAIRED,
    val linkDetail: String = "",
    val peerName: String? = null,
    val status: EngineStatus? = null,
    val problems: List<Problem> = emptyList(),
    val activity: List<ActivityEntry> = emptyList(),
    val addresses: List<String> = emptyList(),
    val storage: StorageInfo? = null,
    val trashPolicy: TrashPolicy? = null,
    val conflicts: List<ConflictInfo> = emptyList(),
    val massDeletion: MassDeletion? = null,
    /** When the phone last closed the app in the background, if the user has not seen that yet. */
    val closedBySystemAt: Long? = null,
    val sends: SendStatus = SendStatus.NONE,
    /** Where files sent from the other device are saved, as people would say it. */
    val inbox: String = "",
    val inboxIsDefault: Boolean = true,
    val folder: String = "",
    /** The code the phone reads, while the computer shows it. */
    val pairingSecret: String? = null,
    val autostart: Boolean = false,
    val manualAddress: String = "",
) {
    /** The other device, as in "Lähetä ...". */
    val otherTo: String get() = if (onPhone) "tietokoneelle" else "puhelimeen"
    val connected: Boolean get() = linkState == LinkState.CONNECTED
    val paired: Boolean get() = linkState != LinkState.NOT_PAIRED && linkState != LinkState.PAIRING

    /** How many things on the first screen wait for the user. */
    val waiting: Int
        get() = problems.size + (if (conflicts.isEmpty()) 0 else 1) + (if (closedBySystemAt != null) 1 else 0)
}

/**
 * What the buttons do. Each app fills in its own way of doing it. The functions that return
 * something read or change files and are called from a background thread; the others are
 * called from the screen's thread.
 */
open class AppActions {
    // the phone's permissions
    open fun askStorage() {}
    open fun askLocalNetwork() {}
    open fun askNotifications() {}
    open fun askBattery() {}
    open fun openBatterySettings() {}
    open fun acknowledgeClosed() {}

    // pairing
    open fun scanCode() {}
    open fun pairWith(code: String) {}
    open fun beginPairing() {}
    open fun cancelPairing() {}
    open fun unpair() {}

    // the shared folder
    open fun syncNow() {}
    open fun openFolder() {}
    open fun changeFolder() {}
    open fun adoptFolder() {}
    open fun restoreMassDeletion() {}
    open fun confirmMassDeletion() {}
    open fun conflicts(): List<ConflictInfo> = emptyList()
    open fun resolveConflict(copyPath: String, choice: ConflictChoice): Boolean = true

    // storage and trash
    open fun deleteUnfinished(): Boolean = true
    open fun trashItems(): List<TrashItem> = emptyList()
    open fun trashPolicy(): TrashPolicy? = null
    open fun setTrashPolicy(policy: TrashPolicy): Boolean = true
    open fun emptyTrash(): Boolean = true
    open fun deleteFromTrash(id: String): Boolean = true
    open fun restoreFromTrash(id: String): Boolean = true
    open fun openTrashFolder() {}

    // single files
    open fun pickFiles() {}
    open fun retrySend(id: String) {}
    open fun cancelSend(id: String) {}
    open fun openInbox() {}
    open fun pickInbox() {}
    open fun resetInbox() {}

    // events and settings
    open fun removeEvent(id: Long) {}
    open fun clearEvents() {}
    open fun setAutostart(on: Boolean) {}
    open fun setManualAddress(address: String) {}
    open fun setTheme(choice: ThemeChoice) {}
    open fun openNotesFolder() {}

    /** The notes, or null while the app is still starting. */
    open fun notes(): NotesStore? = null

    /** The tasks, or null while the app is still starting. */
    open fun tasks(): TasksStore? = null

    /** True if the data of the old "Tehtävät" app is on this computer. Reads the disk. */
    open fun hasOldTasks(): Boolean = false

    /** Takes in the data of the old app: what is on this computer, or a file the user chooses. The outcome comes to [onDone]. */
    open fun importOldTasks(choose: Boolean, onDone: (String) -> Unit) {}

    /** Stores the tasks into a file that the user chooses. The outcome comes to [onDone]. */
    open fun exportTasks(onDone: (String) -> Unit) {}

    /** The global shortcuts of the computer; null on the phone. */
    open fun hotkeys(): Hotkeys? = null

    /** Android's own "back" gesture. */
    @Composable
    open fun OnBack(enabled: Boolean, onBack: () -> Unit) {
    }

    /** The picture that the phone's camera reads when pairing. */
    @Composable
    open fun PairingCode(secret: String) {
    }
}

/** The shortcuts that work in every program on the computer. */
interface Hotkeys {
    /** As it is shown, for example "Ctrl + Alt + N"; empty if it is not in use. */
    fun label(quick: Boolean): String

    /** Takes a new shortcut into use, or none. Returns why it could not be, or null. */
    fun change(quick: Boolean, keys: String?): String?

    /** Why a shortcut is not working, or null. */
    fun problem(quick: Boolean): String?
}

enum class Tab(val label: String) { HOME("Tila"), TASKS("Tehtävät"), NOTES("Muistiinpanot"), TRANSFER("Siirrot"), SETTINGS("Asetukset") }

/**
 * Where the user is in the app. Kept outside the screens, so that turning the phone or closing
 * the computer's window does not lose the place, or the note that is being written.
 */
class Navigator(initial: Tab = Tab.HOME) {
    var tab by mutableStateOf(initial)
    var showTrash by mutableStateOf(false)
    var showConflicts by mutableStateOf(false)
    var showDeletedNotes by mutableStateOf(false)
    var search by mutableStateOf("")

    /** The settings of the tasks: tags, shortcuts, importing and what was deleted. */
    var showTaskSettings by mutableStateOf(false)

    /** What the user is doing in the tasks; null until the tasks have been there. */
    var tasks by mutableStateOf<TasksUi?>(null)
        private set

    /** Something to do in the tasks as soon as they are on the screen. */
    internal var taskWanted by mutableStateOf<Wanted?>(null)

    internal fun tasksOf(store: TasksStore): TasksUi {
        tasks?.let { if (it.store === store) return it else it.detach() }
        return TasksUi(store).also { tasks = it }
    }

    /** Goes to the field where a new task is written. */
    fun newTask() {
        show(Tab.TASKS)
        taskWanted = Wanted(null)
    }

    /** Shows a task in its list, for example after its reminder was pressed. */
    fun showTask(id: String) {
        show(Tab.TASKS)
        taskWanted = Wanted(id)
    }

    /** The note that is open in the editor. */
    var note by mutableStateOf<OpenNote?>(null)
        private set

    /** A new note was asked for before the notes were ready; it opens as soon as they are. */
    internal var wanted by mutableStateOf<Wanted?>(null)
        private set

    /** What the list just deleted, for as long as it can be taken back with one press. */
    internal var justDeleted by mutableStateOf<Pair<String, String>?>(null)

    internal class Wanted(val id: String?)

    fun show(next: Tab) {
        if (next != Tab.NOTES) closeNote()
        if (next != Tab.TASKS) tasks?.finishWriting()
        showTaskSettings = false
        showTrash = false
        showConflicts = false
        showDeletedNotes = false
        tab = next
    }

    /** Opens an empty note, ready to be written. */
    fun newNote() {
        val open = note
        search = "" // the new note belongs in the list, whatever was searched for last
        show(Tab.NOTES)
        // Already an empty new note: nothing to do but write.
        if (open != null && open.isFresh) return
        closeNote()
        wanted = Wanted(null)
    }

    fun openNote(id: String) {
        if (note?.id == id) {
            show(Tab.NOTES)
            return
        }
        show(Tab.NOTES)
        closeNote()
        wanted = Wanted(id)
    }

    internal fun opened(opened: OpenNote?) {
        wanted = null
        note = opened
    }

    /**
     * Stores what was written and closes the note. The thread that is returned does the storing.
     * If the text cannot be stored (the folder is away, or the disk is full), it is not let go:
     * the note stays in [unstored] and storing it is tried again until it succeeds.
     */
    fun closeNote(): Thread? {
        wanted = null
        val open = note ?: return null
        note = null
        return open.finish(close = true) { keepTrying(open) }
    }

    /** Closed notes whose last changes are not on the disk yet. The screens tell about them. */
    internal var unstored by mutableStateOf<List<OpenNote>>(emptyList())
        private set
    private val unstoredLock = Any()
    private var retrying = false

    private fun keepTrying(open: OpenNote) = synchronized(unstoredLock) {
        if (open !in unstored) unstored = unstored + open
        if (retrying) return@synchronized
        retrying = true
        thread(name = "myfolder-note-retry", isDaemon = true) {
            while (true) {
                Thread.sleep(RETRY_MS)
                val waiting = synchronized(unstoredLock) {
                    if (unstored.isEmpty()) retrying = false
                    unstored
                }
                if (waiting.isEmpty()) break
                for (one in waiting) store(one)
            }
        }
    }

    private fun store(open: OpenNote) {
        var stored = true
        open.finish(close = true) { stored = false }.join()
        if (stored) synchronized(unstoredLock) { unstored = unstored - open }
    }

    /** Opens a note that could not be stored again, so that its text can be read or copied. */
    internal fun openUnstored(open: OpenNote) {
        show(Tab.NOTES)
        closeNote()
        synchronized(unstoredLock) { unstored = unstored - open }
        note = open
    }

    /** Moves the open note to the deleted notes. */
    internal fun deleteOpenNote(store: NotesStore) {
        val open = note ?: return
        val title = open.name
        val stored = closeNote()
        thread(name = "myfolder-note") {
            // Only after the last changes have been stored: storing them brings a deleted note back.
            stored?.join()
            open.id?.let { delete(store, it, title) }
        }
    }

    /** Moves a note to the deleted notes. Blocks, so on a background thread. */
    internal fun delete(store: NotesStore, id: String, title: String) {
        try {
            store.delete(id)
            justDeleted = id to title.take(60)
        } catch (_: Exception) {
            // The folder is not there; the note stays in the list.
        }
    }

    /**
     * The app goes out of sight: everything written is stored now, and a note locked with a
     * password is closed, so that it is not open when somebody else picks up the phone.
     */
    fun leave() {
        tasks?.finishWriting()
        val open = note ?: return
        if (open.isLocked) closeNote() else open.finish(close = false)
    }

    /** The app is about to end: waits until everything has been stored. */
    fun storeAndWait() {
        tasks?.let {
            it.finishWriting()
            it.store.flush()
        }
        note?.finish(close = false)?.join(3_000)
        for (open in unstored) open.finish(close = true).join(1_000)
    }

    private companion object {
        const val RETRY_MS = 3_000L
    }
}
