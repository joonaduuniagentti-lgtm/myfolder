package io.github.joonaduuniagentti.myfolder.core.notes

import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One note as the list shows it. */
data class NoteInfo(
    /** The name of the note's file. */
    val id: String,
    /** The title the user gave, or empty. */
    val ownTitle: String,
    /** What the list shows as the title: the user's own, or else the first line of the text. */
    val title: String,
    /** The beginning of the rest of the text; empty for a locked note. */
    val preview: String,
    val modified: Long,
    val pinned: Boolean,
    val locked: Boolean,
    val tasksDone: Int,
    val tasks: Int,
    /** When the note was moved to the deleted notes, or null. */
    val deletedAt: Long?,
    /** If the note was changed on both devices at once and this is the set-aside version: the id of the other one. */
    val versionOf: String?,
) {
    companion object {
        const val UNTITLED = "Nimetön muistiinpano"
        const val LOCKED = "Lukittu muistiinpano"
    }
}

/** Why a note could not be stored. [io.github.joonaduuniagentti.myfolder.core.sync.Texts.noteProblem] says it to the user. */
class NoteException(val reason: Reason) : IOException(reason.name) {
    enum class Reason { FOLDER_MISSING, TOO_LONG, LOCKED_ELSEWHERE, ERASED_ELSEWHERE }
}

/** Something that happened to an open note and that its writer should know about. */
enum class NoteEvent {
    /** Changed on both devices without a connection: the other device's version is open now, this one's is in the list. */
    OTHER_VERSION,

    /** Locked on the other device; what was being written here became a note of its own, without a password. */
    LOCKED_ELSEWHERE,

    /** The password was changed on the other device; what was being written here became a note of its own, with the old password. */
    PASSWORD_CHANGED_ELSEWHERE,

    /** Deleted for good on the other device; what was being written here became a note of its own. */
    ERASED_ELSEWHERE,
}

/** What the editor shows of a note: the title line and the text as Markdown. */
data class NoteContent(val title: String, val body: String) {
    val isBlank: Boolean get() = title.isBlank() && Markdown.read(body).text.all { it.isWhitespace() }
}

/** A note's file: named fields between two "---" lines, and the text after them. */
internal class NoteFile(val fields: LinkedHashMap<String, String>, val body: String) {
    operator fun get(name: String): String? = fields[name]

    fun with(vararg changes: Pair<String, String?>, body: String = this.body): NoteFile {
        val next = LinkedHashMap(fields)
        for ((name, value) in changes) if (value == null) next.remove(name) else next[name] = value
        return NoteFile(next, body)
    }

    fun write(): String = buildString {
        append("---\n")
        for ((name, value) in fields) append(name).append(": ").append(value.replace('\n', ' ').replace('\r', ' ')).append('\n')
        append("---\n").append(body)
    }

    companion object {
        const val TITLE = "otsikko"
        const val CREATED = "luotu"
        const val MODIFIED = "muokattu"
        const val PINNED = "kiinnitetty"
        const val DELETED = "poistettu"

        /** Set when a note was deleted for good: only the empty file is left, to tell the other device. */
        const val CLEARED = "tyhjennetty"
        const val LOCK = "salaus"

        fun read(text: String): NoteFile {
            val source = text.removePrefix("\uFEFF").replace("\r\n", "\n")
            if (source.startsWith("---\n")) {
                val end = source.indexOf("\n---\n", 3)
                if (end >= 0 || source.startsWith("---\n---\n")) {
                    val head = if (end >= 3) source.substring(4, maxOf(end, 4)) else ""
                    val fields = LinkedHashMap<String, String>()
                    var ours = true
                    for (line in head.split('\n')) {
                        if (line.isEmpty()) continue
                        val colon = line.indexOf(": ").let { if (it < 0 && line.endsWith(":")) line.length - 1 else it }
                        if (colon <= 0) ours = false else fields[line.substring(0, colon)] = line.substring(colon + 1).trim()
                    }
                    if (ours) return NoteFile(fields, source.substring(if (end >= 0) end + 5 else 8))
                }
            }
            return NoteFile(LinkedHashMap(), source) // a text file from elsewhere: all of it is the text
        }

        fun time(value: String?): Long? = try {
            value?.let { Instant.parse(it).toEpochMilli() }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * The notes: one text file each in a hidden folder ([Names.NOTES_DIR]) of the shared folder,
 * so the sync takes care of them like of any other file. Everything here may be called from
 * any thread, but reads files, so not from the thread that draws the screen.
 */
class NotesStore(
    private val root: Path,
    /** False while the shared folder is missing or is not the right one. */
    private val usable: () -> Boolean = { true },
    /** Called after a note's file has changed here, so that the change is synced soon. */
    private val changed: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val iterations: Int = NoteCrypto.ITERATIONS,
    /**
     * Runs its argument while the sync puts no files in place. Without this, a note stored at
     * the very moment when the sync replaces it with the other device's version would be lost.
     */
    private val undisturbed: (() -> Unit) -> Unit = { it() },
) {
    val folder: Path = root.resolve(Names.NOTES_DIR)
    private val lock = Any()
    private val random = SecureRandom()

    private class Cached(val size: Long, val mtime: Long, val info: NoteInfo, val search: String, val cleared: Boolean)

    private val cache = HashMap<String, Cached>()
    private var tidiedAt = 0L
    private var hidden = false

    fun isUsable(): Boolean = try {
        usable() && Files.isDirectory(root)
    } catch (_: Exception) {
        false
    }

    private fun readAll(): List<Cached> = synchronized(lock) {
        if (!isUsable() || !Files.isDirectory(folder)) {
            cache.clear()
            return emptyList()
        }
        hide()
        tidy()
        val names = FileOps.list(folder).map { it.fileName.toString() }.filter { isNoteName(it) }
        cache.keys.retainAll(names.toSet())
        for (name in names) {
            val stat = FileOps.stat(folder.resolve(name))
            if (stat == null || !stat.isFile || stat.size > MAX_BYTES) {
                cache.remove(name)
                continue
            }
            val known = cache[name]
            if (known != null && known.size == stat.size && known.mtime == stat.mtime) continue
            try {
                cache[name] = describe(name, readFile(name) ?: continue, stat.size, stat.mtime)
            } catch (_: IOException) {
                // locked for a moment (Windows): the old entry, if any, stands until the next look
            }
        }
        cache.values.toList()
    }

    /** The notes, pinned ones first and then the latest change first. [search] limits them to those that contain its words. */
    fun list(search: String = ""): List<NoteInfo> {
        val words = search.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        return readAll().filter { note -> !note.cleared && note.info.deletedAt == null && words.all { it in note.search } }
            .map { it.info }.sortedWith(compareByDescending<NoteInfo> { it.pinned }.thenByDescending { it.modified }.thenBy { it.id })
    }

    /** The deleted notes, the latest first. They can be restored for [KEEP_DELETED_DAYS] days. */
    fun deleted(): List<NoteInfo> =
        readAll().filter { !it.cleared && it.info.deletedAt != null }.map { it.info }.sortedByDescending { it.deletedAt }

    private fun describe(name: String, file: NoteFile, size: Long, mtime: Long): Cached {
        val own = file[NoteFile.TITLE]?.trim() ?: ""
        val isLocked = file[NoteFile.LOCK] != null
        val text = if (isLocked) "" else Markdown.plain(file.body)
        val lines = text.split('\n')
        var done = 0
        var tasks = 0
        for (line in lines) {
            when (ListMarker.of(line)?.kind) {
                ListKind.TODO -> tasks++
                ListKind.DONE -> {
                    tasks++
                    done++
                }
                else -> Unit
            }
        }
        val shown = lines.filter { it.isNotBlank() }
        val firstLine = shown.firstOrNull()?.let { line -> line.substring(ListMarker.of(line)?.length ?: 0).trim() } ?: ""
        val title = own.ifEmpty { if (isLocked) NoteInfo.LOCKED else firstLine.take(120).ifEmpty { NoteInfo.UNTITLED } }
        // The beginning tells what is still to be done: finished tasks are left out, and a task's box too.
        val rest = (if (own.isEmpty()) shown.drop(1) else shown).mapNotNull { line ->
            val marker = ListMarker.of(line)
            when (marker?.kind) {
                ListKind.DONE -> null
                ListKind.TODO -> line.substring(marker.length)
                else -> line
            }
        }
        val info = NoteInfo(
            id = name,
            ownTitle = own,
            title = title,
            preview = rest.take(4).joinToString("\n") { it.trim() }.take(240),
            modified = NoteFile.time(file[NoteFile.MODIFIED]) ?: mtime,
            pinned = file[NoteFile.PINNED] != null,
            locked = isLocked,
            tasksDone = done,
            tasks = tasks,
            deletedAt = NoteFile.time(file[NoteFile.DELETED]),
            versionOf = Names.parseConflict(name)?.original,
        )
        return Cached(size, mtime, info, "$own\n$text".lowercase(), file[NoteFile.CLEARED] != null)
    }

    /** Starts a note. Nothing is stored before something has been written into it. */
    fun newNote(): NoteSession = NoteSession(this, null, NoteFile(LinkedHashMap(), ""))

    /** Opens a note, or returns null if it is not there any more. A locked note must be unlocked before it can be read. */
    @Throws(IOException::class)
    fun open(id: String): NoteSession? = synchronized(lock) {
        if (!isUsable() || !isNoteName(id)) return null
        val file = readFile(id) ?: return null
        if (file[NoteFile.CLEARED] != null) null else NoteSession(this, id, file)
    }

    /** Stores a ready note, for example text shared from another app. Returns its id. */
    @Throws(IOException::class)
    fun create(title: String, text: String): String {
        val session = newNote()
        session.sync(NoteContent(title, Markdown.write(RichText.plain(text))))
        return session.id ?: throw IOException("nothing to store")
    }

    /**
     * Stores a note brought from another program, which knows it as [key]. False if it has been
     * brought already, also if it has since been changed or moved to the deleted notes.
     */
    @Throws(IOException::class)
    fun bring(key: String, title: String, text: RichText): Boolean {
        val id = "tuotu-${key.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }.take(80)}$SUFFIX"
        checkUsable()
        synchronized(lock) { if (Files.exists(folder.resolve(id))) return false }
        NoteSession(this, id, NoteFile(LinkedHashMap(), "")).sync(NoteContent(title, Markdown.write(text)))
        return true
    }

    fun setPinned(id: String, pinned: Boolean) = edit(id) { it.with(NoteFile.PINNED to if (pinned) YES else null) }

    /** Moves the note to the deleted notes, on both devices. */
    fun delete(id: String) = edit(id) { it.with(NoteFile.DELETED to now()) }

    fun restore(id: String) = edit(id) { it.with(NoteFile.DELETED to null) }

    /** Deletes the note for good, on both devices. Its text is gone at once; the empty file is removed later. */
    fun erase(id: String) = edit(id) { cleared(now()) }

    private fun cleared(at: String) = NoteFile(linkedMapOf(NoteFile.CLEARED to at), "")

    /** Makes the set-aside version of a note that was changed on both devices a note of its own. */
    @Throws(IOException::class)
    fun keepVersion(id: String): String = synchronized(lock) {
        val next = newId()
        checkUsable()
        undisturbed { Files.move(folder.resolve(id), folder.resolve(next)) }
        cache.remove(id)
        changed()
        next
    }

    @Throws(IOException::class)
    private fun edit(id: String, change: (NoteFile) -> NoteFile) {
        synchronized(lock) {
            if (!isNoteName(id)) return
            retried {
                checkUsable()
                val file = readFile(id) ?: return
                writeFile(id, change(file), over = file.write())
            }
        }
        changed()
    }

    /** True if the version [text] of the note [id] has been set aside because the other device's was newer. */
    internal fun wasSetAside(id: String, text: String): Boolean = try {
        FileOps.list(folder).any { file ->
            val name = file.fileName.toString()
            isNoteName(name) && Names.parseConflict(name)?.original == id && readFile(name)?.write() == text
        }
    } catch (_: IOException) {
        false
    }

    // ------------------------------------------------------------------ files

    internal fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    internal fun now(): String = Instant.ofEpochMilli(clock()).toString()

    internal fun noteChanged() = changed()

    internal fun newKey(password: String): NoteKey = NoteCrypto.newKey(password, iterations)

    @Throws(IOException::class)
    internal fun checkUsable() {
        if (!isUsable()) throw NoteException(NoteException.Reason.FOLDER_MISSING)
    }

    internal fun readFile(id: String): NoteFile? = FileOps.whenInSight {
        val path = folder.resolve(id)
        val stat = FileOps.stat(path)
        if (stat == null || !stat.isFile || stat.size > MAX_BYTES) null
        else NoteFile.read(String(Files.readAllBytes(path), Charsets.UTF_8))
    }

    internal fun newId(): String {
        while (true) {
            val stamp = idTime.format(Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()))
            val id = "$stamp-${"%04x".format(random.nextInt(0x10000))}$SUFFIX"
            if (!Files.exists(folder.resolve(id))) return id
        }
    }

    /** The other device's version arrived between reading the note and writing it: everything has to be looked at again. */
    internal class ChangedMeanwhile : IOException("the note changed meanwhile")

    internal inline fun <T> retried(work: () -> T): T {
        var left = 20
        while (true) {
            try {
                return work()
            } catch (e: ChangedMeanwhile) {
                if (--left == 0) throw e
            }
        }
    }

    /** Writes the note over the version [over], which is what the caller has read. Call within [retried]. */
    @Throws(IOException::class)
    internal fun writeFile(id: String, file: NoteFile, over: String) {
        checkUsable()
        // A longer file would not be read back: better to refuse it than to have it vanish from the list.
        val bytes = file.write().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw NoteException(NoteException.Reason.TOO_LONG)
        if (!Files.isDirectory(folder)) Files.createDirectories(folder)
        hide()
        // Written under a name that is never synced first, so a half-written note is never seen.
        val temp = folder.resolve("$id.part")
        try {
            java.io.FileOutputStream(temp.toFile()).use { out ->
                out.write(bytes)
                try {
                    out.fd.sync()
                } catch (_: IOException) {
                }
            }
            var attempt = 0
            while (true) {
                try {
                    undisturbed {
                        val now = readFile(id)
                        if (now != null && now.write() != over) throw ChangedMeanwhile()
                        FileOps.moveInto(temp, folder.resolve(id))
                    }
                    break
                } catch (e: ChangedMeanwhile) {
                    throw e
                } catch (e: IOException) {
                    // On Windows the file may be in use for a moment, by a virus scanner or by the sync.
                    if (++attempt >= 5) throw e
                    Thread.sleep(80L * attempt)
                }
            }
        } finally {
            try {
                Files.deleteIfExists(temp)
            } catch (_: IOException) {
            }
        }
        cache.remove(id)
    }

    /** On the phone the dot at the start of the name hides the folder; Windows needs to be told. */
    private fun hide() {
        if (hidden) return
        hidden = true
        if (!System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)) return
        try {
            Files.setAttribute(folder, "dos:hidden", true)
        } catch (_: Exception) {
        }
    }

    /** Clears notes deleted long ago, and removes the empty files left of them once the other device has surely heard. */
    private fun tidy() {
        val now = clock()
        if (now - tidiedAt in 0 until 60 * 60_000L) return
        tidiedAt = now
        removeLeftovers()
        var any = false
        var removed = 0
        for ((name, note) in cache.toList()) {
            try {
                if (!note.cleared && note.info.deletedAt == null) continue
                // The list may have been read weeks ago, and the note restored on the other device
                // since then: only what the file says now counts.
                val file = readFile(name) ?: continue
                val deleted = NoteFile.time(file[NoteFile.DELETED])
                if (file[NoteFile.CLEARED] == null && deleted != null && now - deleted > KEEP_DELETED_DAYS * DAY_MS) {
                    // The same bytes on whichever device does it, so the two never disagree.
                    writeFile(name, cleared(Instant.ofEpochMilli(deleted + KEEP_DELETED_DAYS * DAY_MS).toString()), over = file.write())
                    any = true
                } else if (file[NoteFile.CLEARED] != null) {
                    val at = NoteFile.time(file[NoteFile.CLEARED]) ?: continue
                    // A few at a time, so that the sync does not take it for a folder emptied by mistake.
                    if (now - at > KEEP_CLEARED_DAYS * DAY_MS && removed < REMOVED_AT_ONCE) {
                        Files.deleteIfExists(folder.resolve(name))
                        removed++
                        any = true
                    }
                }
            } catch (_: IOException) {
            }
        }
        if (cache.isEmpty()) tidiedAt = 0L // nothing has been read yet: look again on the next round
        if (any) changed()
    }

    /** Half-written files that a crash left behind. They can hold the text of a note that has a password by now. */
    private fun removeLeftovers() {
        try {
            val old = System.currentTimeMillis() - 10 * 60_000L
            for (file in FileOps.list(folder)) {
                if (!file.fileName.toString().endsWith("$SUFFIX.part")) continue
                if (Files.isRegularFile(file) && Files.getLastModifiedTime(file).toMillis() < old) Files.deleteIfExists(file)
            }
        } catch (_: IOException) {
        }
    }

    companion object {
        const val KEEP_DELETED_DAYS = 30L
        private const val KEEP_CLEARED_DAYS = 60L
        private const val REMOVED_AT_ONCE = 8
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val MAX_BYTES = 5L shl 20
        private const val SUFFIX = ".md"
        internal const val YES = "kyllä"
        private val idTime = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        /** True for the text of the file that is left of a note deleted for good. */
        internal fun isErased(text: String): Boolean = NoteFile.read(text).let { it[NoteFile.CLEARED] != null && it.body.isBlank() }

        internal fun isNoteName(name: String): Boolean =
            name.endsWith(SUFFIX) && !name.startsWith(".") && '/' !in name && '\\' !in name && !Names.isIgnoredName(name)
    }
}

/**
 * One open note. The editor calls [sync] a moment after each change and every now and then
 * otherwise; that one call stores what was written here, picks up what the other device
 * wrote, and joins the two if both happened.
 */
class NoteSession internal constructor(private val store: NotesStore, id: String?, file: NoteFile) {
    /** The note's file name, or null while nothing has been stored yet. */
    @Volatile
    var id: String? = id
        private set

    // Guarded by the store's lock.
    private var file: NoteFile = file
    private var raw: String = file.write()
    private var key: NoteKey? = null
    private var base: NoteContent = if (file[NoteFile.LOCK] == null) contentOf(file, file.body) else contentOf(file, "")
    private var wrote = false

    /** The longest text this note has had while it was open, in case all of it is removed by mistake. */
    private var fullest: NoteContent = base
    private val isOld = id != null

    /** What the writer should be told, until [eventSeen]. */
    @Volatile
    var event: NoteEvent? = null
        private set

    fun eventSeen() {
        event = null
    }

    /** True while the note is locked and its password has not been given. */
    val needsPassword: Boolean get() = store.locked { file[NoteFile.LOCK] != null && key == null }

    val isLocked: Boolean get() = store.locked { file[NoteFile.LOCK] != null }

    val isPinned: Boolean get() = store.locked { file[NoteFile.PINNED] != null }

    /** True once the note has been moved to the deleted notes, here or on the other device. */
    val isDeleted: Boolean get() = store.locked { file[NoteFile.DELETED] != null }

    /** True once the note has been deleted for good: there is nothing left to show. */
    val isGone: Boolean get() = store.locked { file[NoteFile.CLEARED] != null }

    /** The note as it was last stored or read. The text is empty while [needsPassword]. */
    val content: NoteContent get() = store.locked { base }

    private fun contentOf(file: NoteFile, body: String) = NoteContent(file[NoteFile.TITLE] ?: "", Markdown.tidy(body))

    /** Opens a locked note. Takes a moment on purpose. False if the password is wrong. */
    fun unlock(password: String): Boolean {
        val header = store.locked { file[NoteFile.LOCK] } ?: return true
        val candidate = NoteCrypto.keyFor(password, header) ?: return false
        return store.locked {
            val text = NoteCrypto.decrypt(file.body, candidate) ?: return@locked false
            key = candidate
            base = contentOf(file, text)
            true
        }
    }

    /**
     * Locks the note with [password], or changes the password. [shown] is what the editor shows,
     * and the return value the same as from [sync]: the other device may have written something
     * while the key was being made.
     */
    @Throws(IOException::class)
    fun lock(password: String, shown: NoteContent? = null): NoteContent? {
        require(password.isNotEmpty()) { "empty password" }
        val next = store.newKey(password)
        return withKey(next, shown)
    }

    /** Stores the note without a password again. [shown] and the return value are as in [lock]. */
    @Throws(IOException::class)
    fun removeLock(shown: NoteContent? = null): NoteContent? = withKey(null, shown)

    private fun withKey(next: NoteKey?, shown: NoteContent?): NoteContent? = change {
        checkOpen()
        val news = syncHeld(shown ?: base)
        checkOpen()
        key = next
        store(base)
        news
    }

    private fun checkOpen() {
        if (file[NoteFile.CLEARED] != null) throw NoteException(NoteException.Reason.ERASED_ELSEWHERE)
        if (file[NoteFile.LOCK] != null && key == null) throw NoteException(NoteException.Reason.LOCKED_ELSEWHERE)
    }

    /**
     * Runs [work] with the store's lock held. If it fails, this session is as it was before: what
     * the other device wrote is then found again on the next round, and a password that could not
     * be set does not take effect by itself later.
     */
    private fun <T> change(work: () -> T): T {
        var stored = false
        try {
            return store.locked {
                val oldId = id
                val oldFile = file
                val oldRaw = raw
                val oldKey = key
                val oldBase = base
                val oldEvent = event
                wrote = false
                try {
                    store.retried {
                        try {
                            work()
                        } catch (e: Exception) {
                            id = oldId
                            file = oldFile
                            raw = oldRaw
                            key = oldKey
                            base = oldBase
                            event = oldEvent
                            throw e
                        }
                    }
                } finally {
                    stored = wrote
                }
            }
        } finally {
            if (stored) store.noteChanged()
        }
    }

    /** Forgets the password and the text, as when the note is closed. */
    fun forget() = store.locked {
        if (file[NoteFile.LOCK] != null) {
            key = null
            base = contentOf(file, "")
            fullest = base
        }
    }

    @Throws(IOException::class)
    fun setPinned(pinned: Boolean) {
        change {
            val at = id ?: return@change
            store.checkUsable()
            val current = store.readFile(at) ?: file
            val same = current.write() == raw
            val next = current.with(NoteFile.PINNED to if (pinned) NotesStore.YES else null)
            store.writeFile(at, next, over = current.write())
            wrote = true
            if (same) {
                file = next
                raw = next.write()
            }
        }
    }

    /**
     * Brings the editor, which now shows [shown], and the stored note together. Returns what
     * the editor should show instead if the other device's changes are to be seen, or null if
     * it already shows the right thing. If the text on the screen has changed again meanwhile,
     * the caller joins the two with [NoteMerge], with [shown] as the common starting point.
     */
    @Throws(IOException::class)
    fun sync(shown: NoteContent): NoteContent? = change { syncHeld(shown) }

    private fun syncHeld(shown: NoteContent): NoteContent? {
        if (file[NoteFile.LOCK] != null && key == null) return null
        val edited = shown != base
        val at = id
        if (at == null) {
            if (shown.isBlank) return null
            store.checkUsable()
            id = store.newId()
            store(shown)
            return null
        }
        if (!store.isUsable()) {
            if (edited) store.checkUsable() // tells the user that nothing can be stored right now
            return null
        }
        val disk = store.readFile(at)
        if (disk == null || disk.write() == raw) {
            if (edited) store(shown)
            return null
        }

        // The other device changed the note.
        val theirs = readable(disk)
        if (theirs == null) {
            // Its password was changed there, or it was deleted for good. What was written
            // here meanwhile is kept as a note of its own.
            if (edited) {
                event = when {
                    disk[NoteFile.CLEARED] != null -> NoteEvent.ERASED_ELSEWHERE
                    key != null -> NoteEvent.PASSWORD_CHANGED_ELSEWHERE
                    else -> NoteEvent.LOCKED_ELSEWHERE
                }
                id = store.newId()
                store(shown)
                return null
            }
            file = disk
            raw = disk.write()
            key = null
            base = contentOf(disk, "")
            return base
        }
        // If both changed it without a connection, the sync has put the older version, this one, aside.
        if (store.wasSetAside(at, raw)) event = NoteEvent.OTHER_VERSION
        val before = base
        file = disk
        raw = disk.write()
        if (disk[NoteFile.LOCK] == null) key = null
        base = theirs
        if (!edited) return if (theirs == shown) null else theirs
        val joined = join(before, shown, theirs)
        if (joined != theirs) store(joined)
        return if (joined == shown) null else joined
    }

    private fun join(before: NoteContent, mine: NoteContent, theirs: NoteContent): NoteContent {
        val body = NoteMerge.merge(before.body, mine.body, theirs.body)
        if (mine.title == before.title || mine.title == theirs.title) return NoteContent(theirs.title, body)
        if (theirs.title == before.title || theirs.title.isBlank()) return NoteContent(mine.title, body)
        if (mine.title.isBlank()) return NoteContent(theirs.title, body)
        // Both gave it a new title. This one stays, and the other is kept as the first line of the text.
        return NoteContent(mine.title, Markdown.write(RichText.plain(theirs.title)) + "\n" + body)
    }

    /** What the file says, if it can be read with the key this session has. */
    private fun readable(disk: NoteFile): NoteContent? {
        if (disk[NoteFile.CLEARED] != null) return null
        val lock = disk[NoteFile.LOCK] ?: return contentOf(disk, disk.body)
        val mine = key ?: return null
        if (mine.header != lock) return null
        return NoteCrypto.decrypt(disk.body, mine)?.let { contentOf(disk, it) }
    }

    /** Writes [content]. Lock held. Changing a deleted note brings it back, unless [deleted] says otherwise. */
    private fun store(content: NoteContent, deleted: String? = null) {
        val at = id ?: store.newId()
        val now = store.now()
        val lock = key
        val next = file.with(
            NoteFile.TITLE to content.title.trim().ifEmpty { null },
            NoteFile.CREATED to (file[NoteFile.CREATED] ?: now),
            NoteFile.MODIFIED to if (content == base && file[NoteFile.MODIFIED] != null) file[NoteFile.MODIFIED] else now,
            NoteFile.DELETED to deleted,
            NoteFile.CLEARED to null,
            NoteFile.LOCK to lock?.header,
            body = if (lock == null) content.body else NoteCrypto.encrypt(content.body, lock),
        )
        store.writeFile(at, next, over = raw)
        wrote = true
        id = at
        file = next
        raw = next.write()
        base = content
        if (content.body.length + content.title.length >= fullest.body.length + fullest.title.length) fullest = content
    }

    /**
     * Called when the editor closes, after the last [sync]. A note emptied of everything is not
     * kept. If it had more than a few words in it, they may have been removed by mistake, so they
     * can still be found among the deleted notes.
     */
    fun close() {
        try {
            change {
                val at = id ?: return@change
                val empty = file[NoteFile.LOCK] == null && file[NoteFile.DELETED] == null && file[NoteFile.CLEARED] == null && base.isBlank
                if (!empty || store.readFile(at)?.write() != raw) return@change
                val had = fullest
                if (!had.isBlank && (isOld || had.body.length + had.title.length >= WORTH_KEEPING)) store(had, deleted = store.now())
                else store.erase(at)
            }
        } catch (_: IOException) {
        }
        forget()
    }

    private companion object {
        const val WORTH_KEEPING = 20
    }
}
