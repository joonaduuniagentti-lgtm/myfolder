package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The tasks. They are kept in this device's own data and shown from memory, so the screens may
 * call everything here directly except [refresh], [flush], [close] and the constructor, which use
 * the disk.
 *
 * For the other device there is a hidden folder ([Names.TASKS_DIR]) in the shared folder, where
 * each device writes one file of its own and reads the others'. A file never has two writers, so
 * the sync never finds a conflict in it. What the files say is joined field by field ([Record]).
 */
class TasksStore(
    root: Path,
    private val stateDir: Path,
    /** False while the shared folder is missing or is not the right one. The tasks work without it. */
    private val usable: () -> Boolean = { true },
    /** Called on a background thread after this device's file in the shared folder has changed. */
    private val written: () -> Unit = {},
    /** Called after the tasks have changed, here or on the other device. */
    private val changed: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : Closeable {
    val folder: Path = root.resolve(Names.TASKS_DIR)
    private val ownFile: Path = stateDir.resolve("tehtavat.json")
    private val backups: Path = stateDir.resolve("varmuuskopiot")
    private val lock = Any()

    // Guarded by lock.
    private var records = LinkedHashMap<String, Record>()
    private var lastStamp = 0L
    private var revision = 0L
    private val undo = ArrayDeque<List<Change>>()

    private class Change(val id: String, val field: String, val before: Any?, val after: Any?)

    /** What is shown. Always the latest, and cheap to read. */
    @Volatile
    var board: Board = Board.EMPTY
        private set

    /** True while the last changes are not on the disk. Writing them is tried again and again. */
    @Volatile
    var isUnsaved = false
        private set

    /** What to tell the user when saving has not succeeded in a while, or null. */
    @Volatile
    var problem: String? = null
        private set

    private val watchers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Has [watcher] called after every change, on whichever thread it was made. */
    fun watch(watcher: () -> Unit) {
        watchers += watcher
    }

    fun unwatch(watcher: () -> Unit) {
        watchers -= watcher
    }

    private fun tell() {
        for (watcher in watchers) watcher()
        changed()
    }

    /** The name of this device's file. */
    private val device: String = deviceName()

    private fun deviceName(): String {
        Files.createDirectories(stateDir)
        val file = stateDir.resolve("laite")
        if (Files.exists(file)) {
            val name = String(AtomicFile.readWithRetries(file), Charsets.UTF_8).trim()
            if (name.matches(DEVICE)) return name
        }
        val name = Integer.toHexString(SecureRandom().nextInt()).padStart(8, '0')
        AtomicFile.write(file, name.toByteArray(Charsets.UTF_8))
        return name
    }

    /** Reads this device's own data. If the file is damaged, the newest backup that is not is used: the rest comes from the other device. */
    private fun load() {
        if (Files.exists(ownFile)) {
            val found = TaskFile.read(AtomicFile.readWithRetries(ownFile))
            if (found != null) {
                join(found)
                return
            }
            try {
                Files.move(ownFile, FileOps.firstFree(stateDir.resolve("vioittunut-${clock()}.json")))
            } catch (_: IOException) {
            }
        }
        for (backup in backupFiles().asReversed()) {
            val found = try {
                TaskFile.read(Files.readAllBytes(backup))
            } catch (_: IOException) {
                null
            } ?: continue
            join(found)
            return
        }
    }

    private fun backupFiles(): List<Path> = try {
        FileOps.list(backups).filter { it.fileName.toString().endsWith(".json") }.sortedBy { it.fileName.toString() }
    } catch (_: IOException) {
        emptyList()
    }

    /** Lock held (or not shared yet). True if something was new. */
    private fun join(found: List<Record>): Boolean {
        val limit = keepUntil()
        var any = false
        for (record in found) {
            lastStamp = maxOf(lastStamp, record.newest)
            val mine = records[record.id]
            if (mine != null && (mine.kind != record.kind || record.isIn(mine))) continue
            val joined = (mine?.join(record) ?: record).stripped(limit)
            if (mine != null && joined.isIn(mine)) continue // only what had been stripped away already
            records[record.id] = joined
            any = true
        }
        return any
    }

    private fun keepUntil(): Long = clock() - KEEP_DELETED_DAYS * DAY_MS

    // ------------------------------------------------------------------ the other device

    /** A file as it was when it was last read. */
    private class Seen(val size: Long, val mtime: Long, val records: Map<String, Record>)

    // Guarded by refreshLock, which is taken before lock.
    private val seen = HashMap<String, Seen>()
    private var compared = -1L
    private var busyRounds = 0
    private val refreshLock = Any()

    /** Files that have to be read again whatever their size and time say: Android tells the time only to the second. */
    private val arrived: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The sync has just put [file] in its place. */
    fun arrived(file: Path) {
        arrived += file.fileName.toString()
        refreshSoon(0) // the phone may go back to sleep in a moment, and a new reminder has to be set before that
    }

    /**
     * Takes in what the other device has written, and sees to it that what this one has done is
     * in the shared folder. Uses the disk. Returns true if the tasks changed.
     */
    fun refresh(): Boolean {
        var changedHere = false
        synchronized(refreshLock) {
            if (!isUsable()) {
                retrySave()
                return false
            }
            val names = try {
                if (Files.isDirectory(folder)) FileOps.list(folder).map { it.fileName.toString() }.filter { it.endsWith(SUFFIX) } else emptyList()
            } catch (_: IOException) {
                return false // on the next round
            }
            val news = ArrayList<Seen>()
            val vanished = seen.keys.retainAll(names.toSet())
            var allRead = true
            var busy = false
            for (name in names) {
                val path = folder.resolve(name)
                try {
                    val stat = FileOps.stat(path) ?: continue
                    val known = if (arrived.remove(name)) null else seen[name]
                    if (!stat.isFile || known != null && known.size == stat.size && known.mtime == stat.mtime) continue
                    val found = TaskFile.read(Files.readAllBytes(path))
                    if (found == null) {
                        allRead = false
                        continue
                    }
                    news += Seen(stat.size, stat.mtime, found.associateBy { it.id }).also { seen[name] = it }
                } catch (_: IOException) {
                    // In use for a moment, or being replaced.
                    allRead = false
                    busy = true
                    arrived += name
                }
            }
            busyRounds = if (busy) busyRounds + 1 else 0
            if (busyRounds in 1..MAX_BUSY_ROUNDS) refreshSoon(1_000)
            var behind = false
            synchronized(lock) {
                for (one in news) if (join(one.records.values.toList())) changedHere = true
                if (changedHere) {
                    if (allRead) rescue()
                    rebuild()
                }
                if (news.isNotEmpty() || vanished || compared != revision) {
                    // Something that is in none of the files: the folder was away, or it is another one now.
                    behind = records.values.any { !isStored(it) }
                    compared = revision
                }
            }
            val copies = names.any { Names.parseConflict(it) != null }
            if (changedHere || behind || copies) save(toFolder = behind || copies) else retrySave()
        }
        if (changedHere) tell()
        return changedHere
    }

    /** True if the files in the shared folder have everything in [mine], alone or together. */
    private fun isStored(mine: Record): Boolean {
        val theirs = seen.values.mapNotNull { it.records[mine.id] }
        return theirs.any { mine.isIn(it) } || theirs.isNotEmpty() && mine.isIn(theirs.reduce(Record::join))
    }

    private val refreshWaits = AtomicBoolean()

    /** [refresh] in the background, soon. May be called as often as one likes. */
    fun refreshSoon(delayMs: Long = 300) {
        if (!refreshWaits.compareAndSet(false, true)) return
        try {
            worker.schedule({
                refreshWaits.set(false)
                refresh()
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun isUsable(): Boolean = try {
        usable()
    } catch (_: Exception) {
        false
    }

    // ------------------------------------------------------------------ storing

    private val worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "myfolder-tasks").apply { isDaemon = true } }

    /** What this device remembers for itself. */
    val prefs = TaskPrefs(stateDir.resolve("asetukset")) { work ->
        try {
            pending = worker.submit(work)
        } catch (_: RejectedExecutionException) {
        }
    }

    @Volatile
    private var pending: Future<*>? = null

    /** True while this device's file in the shared folder is not up to date. Guarded by lock. */
    private var folderWaits = false

    private fun save(toFolder: Boolean = true) {
        synchronized(lock) { folderWaits = folderWaits || toFolder }
        try {
            pending = worker.submit { write() }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun retrySave() {
        if (isUnsaved || synchronized(lock) { folderWaits } && isUsable()) save(toFolder = false)
    }

    private var storedRevision = -1L // used only by the worker
    private var failures = 0 // used only by the worker

    private fun retryLater() {
        try {
            worker.schedule({ if (isUnsaved) write() }, minOf(500L shl minOf(failures, 6), 30_000L), TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
        }
    }

    /** On the worker's thread, so that the writes come one after another. */
    private fun write() {
        val now: Long
        val all: List<Record>
        val toFolder: Boolean
        synchronized(lock) {
            now = revision
            all = records.values.toList()
            toFolder = folderWaits
        }
        if (now == storedRevision && !toFolder && !isUnsaved) return
        val bytes = TaskFile.write(all, device)
        if (now != storedRevision || isUnsaved) {
            try {
                backup()
            } catch (_: IOException) {
                // Only extra safety: the tasks themselves are stored all the same.
            }
            try {
                AtomicFile.write(ownFile, bytes)
                storedRevision = now
                failures = 0
                isUnsaved = false
                if (problem != null) {
                    problem = null
                    tell()
                }
            } catch (_: IOException) {
                // Often over in a moment, for example when a virus scanner holds the file. The user is told only if it goes on.
                isUnsaved = true
                failures++
                retryLater()
                if (failures == TELL_AFTER) {
                    problem = "Tehtävien viimeisin muutos ei tallennu. Yritetään uudelleen. Tarkista, että laitteessa on vapaata tilaa."
                    tell()
                }
                return
            }
        }
        if (!toFolder || !isUsable()) return
        try {
            val target = folder.resolve(device + SUFFIX)
            if (!Files.isDirectory(folder)) {
                Files.createDirectory(folder) // never the shared folder itself: it may only be away for a moment
                hide()
            }
            // The same again would only make the other device fetch it for nothing.
            val same = Files.exists(target) && Files.size(target) == bytes.size.toLong() && Files.readAllBytes(target).contentEquals(bytes)
            synchronized(refreshLock) {
                if (!same) {
                    val temp = folder.resolve("$device$SUFFIX.part")
                    Files.write(temp, bytes)
                    FileOps.moveInto(temp, target)
                }
                FileOps.stat(target)?.let { seen[device + SUFFIX] = Seen(it.size, it.mtime, all.associateBy { one -> one.id }) }
                synchronized(lock) { if (revision == now) folderWaits = false }
                removeCopies()
            }
            if (!same) written()
        } catch (_: IOException) {
            // Tried again on the next round; this device's own data is safe already.
        }
    }

    /**
     * Copies of the files that the sync has made ("ristiriita"), for example when a folder was
     * brought back. What is in them has been taken in, and is now in this device's file.
     */
    private fun removeCopies() {
        val copies = seen.keys.filter { Names.parseConflict(it) != null }
        for (name in copies) {
            Files.deleteIfExists(folder.resolve(name))
            seen.remove(name)
        }
    }

    private fun hide() {
        if (!System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)) return
        try {
            Files.setAttribute(folder, "dos:hidden", true)
        } catch (_: Exception) {
        }
    }

    /** The data as it was before the first change of each day, for two weeks. */
    private fun backup() {
        if (!Files.exists(ownFile)) return
        val today = backups.resolve("${now().toLocalDate()}.json")
        if (Files.exists(today)) return
        Files.createDirectories(backups)
        Files.copy(ownFile, today)
        for (old in backupFiles().dropLast(BACKUPS)) Files.deleteIfExists(old)
    }

    /** Waits until everything is on the disk, for when the app ends. */
    fun flush(timeoutMs: Long = 3_000) {
        try {
            pending?.get(timeoutMs, TimeUnit.MILLISECONDS)
            repeat(FLUSH_TRIES) {
                if (!isUnsaved) return
                Thread.sleep(200)
                worker.submit { write() }.get(timeoutMs, TimeUnit.MILLISECONDS)
            }
        } catch (_: Exception) {
        }
    }

    override fun close() {
        flush()
        worker.shutdown()
    }

    // ------------------------------------------------------------------ what is shown

    private fun now(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())

    private fun Record.text(name: String): String = this[name] as? String ?: ""

    private fun Record.number(name: String): Double = (this[name] as? Number)?.toDouble() ?: 0.0

    private fun live(kind: String): List<Record> = records.values.filter { it.kind == kind && !it.isDeleted }

    private val byOrder = compareBy<Record>({ it.number(Record.ORDER) }, { it.id })

    /** Lock held. */
    private fun rebuild() {
        revision++
        val tasks = live(Record.TASK).sortedWith(byOrder).groupBy({ it.text(Record.LIST_ID) }, ::task)
        val views = live(Record.VIEW).sortedWith(byOrder).map { TaskView(it.id, it.text(Record.NAME).ifBlank { "Näkymä" }, it.number(Record.ORDER)) }
        board = Board(
            views = views.ifEmpty { Board.EMPTY.views },
            lists = live(Record.LIST).sortedWith(byOrder).mapIndexed { index, one ->
                TaskList(
                    one.id, one.text(Record.NAME), color(one[Record.COLOR], index), one.text(Record.VIEW_ID).ifEmpty { Board.DEFAULT_VIEW },
                    one[Record.SHOW_DONE] == true, one[Record.GROUP] == true, one.number(Record.ORDER), tasks[one.id] ?: emptyList(),
                )
            },
            tags = live(Record.TAG).sortedWith(byOrder).mapIndexed { index, one ->
                TaskTag(one.id, one.text(Record.NAME), color(one[Record.COLOR], index), one.number(Record.ORDER))
            },
            revision = revision,
        )
    }

    private fun color(value: Any?, index: Int): Int = (value as? Long)?.toInt()?.and(0xFFFFFF) ?: Board.COLORS[index % Board.COLORS.size]

    private fun task(one: Record) = Task(
        id = one.id,
        listId = one.text(Record.LIST_ID),
        text = one.text(Record.TEXT),
        done = one[Record.DONE] == true,
        doneAt = one[Record.DONE_AT] as? Long,
        due = day(one[Record.DUE]),
        time = clockTime(one[Record.TIME]),
        repeat = Repeat.of(one[Record.REPEAT] as? String),
        pinned = one[Record.PINNED] == true,
        tags = (one[Record.TAGS] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
        created = one[Record.CREATED] as? Long ?: 0,
        order = one.number(Record.ORDER),
    )

    // ------------------------------------------------------------------ changing

    /** Collects the changes of one action. All of them get the same time, which is also how they are brought back together. */
    private inner class Edit {
        val stamp: Long = maxOf(clock(), lastStamp + 1).also { lastStamp = it }
        val changes = ArrayList<Change>()

        fun set(id: String, vararg values: Pair<String, Any?>) {
            val record = records[id] ?: return
            val new = values.filter { (name, value) -> record.fields[name].let { it == null || it.value != value } }
            if (new.isEmpty()) return
            for ((name, value) in new) changes += Change(id, name, record[name], value)
            records[id] = record.with(new.toMap(), stamp)
        }

        fun add(id: String, kind: String, vararg values: Pair<String, Any?>) {
            val old = records[id]
            if (old != null && !old.isDeleted) return
            records[id] = (old ?: Record(id, kind, emptyMap())).with(values.toMap() + (Record.DELETED to false), stamp)
            changes += Change(id, Record.DELETED, true, false)
        }

        fun delete(id: String) = set(id, Record.DELETED to true)

        /** Makes the view that is shown while there is none a real one, before something is put into it. */
        fun needView(id: String) {
            if (id == Board.DEFAULT_VIEW && live(Record.VIEW).isEmpty()) {
                // As if it had always been there: a name given to it on the other device wins.
                val old = records[id]
                if (old == null) records[id] = Record(id, Record.VIEW, emptyMap()).with(mapOf(Record.NAME to "Päänäkymä", Record.ORDER to 0L, Record.DELETED to false), 1)
                else set(id, Record.DELETED to false)
            }
        }
    }

    private fun <T> edit(undoable: Boolean = true, work: Edit.() -> T): T {
        val result = synchronized(lock) {
            val edit = Edit()
            val result = edit.work()
            if (edit.changes.isEmpty()) return result
            if (undoable) {
                undo.addLast(edit.changes)
                while (undo.size > MAX_UNDO) undo.removeFirst()
            }
            rescue()
            rebuild()
            result
        }
        save()
        tell()
        return result
    }

    /**
     * Takes back the last action of this device. What has been changed again since then, for
     * example on the other device, is left as it is.
     */
    fun undo(): Boolean {
        val last = synchronized(lock) { undo.removeLastOrNull() } ?: return false
        edit(undoable = false) {
            for (change in last.asReversed()) {
                val record = records[change.id] ?: continue
                if (record[change.field] == change.after) set(change.id, change.field to change.before)
            }
        }
        return true
    }

    val canUndo: Boolean get() = synchronized(lock) { undo.isNotEmpty() }

    private fun newId(): String = clock().toString(36) + (1..6).map { ID_LETTERS[random.nextInt(ID_LETTERS.length)] }.joinToString("")

    private val random = SecureRandom()

    /** A task whose list was deleted on the other device just as the task was put there is not left out of sight. Lock held. */
    private fun rescue() {
        val lists = live(Record.LIST).mapTo(HashSet()) { it.id }
        val lost = live(Record.TASK).filter { it.text(Record.LIST_ID) !in lists }
        if (lost.isEmpty()) return
        val stamp = maxOf(clock(), lastStamp + 1).also { lastStamp = it }
        if (RESCUED !in lists) {
            val first = live(Record.LIST).minOfOrNull { it.number(Record.ORDER) } ?: 0.0
            records[RESCUED] = (records[RESCUED] ?: Record(RESCUED, Record.LIST, emptyMap())).with(
                mapOf(
                    Record.NAME to "Palautetut tehtävät", Record.COLOR to 0xF43F5EL, Record.VIEW_ID to (board.views.firstOrNull()?.id ?: Board.DEFAULT_VIEW),
                    Record.ORDER to first - STEP, Record.DELETED to false,
                ),
                stamp,
            )
        }
        for (one in lost) records[one.id] = one.with(mapOf(Record.LIST_ID to RESCUED), stamp)
    }

    private fun lastOrder(kind: String): Double = (live(kind).maxOfOrNull { it.number(Record.ORDER) } ?: -STEP) + STEP

    // ---- lists

    private fun nextColor(viewId: String): Long {
        val used = board.listsOf(viewId).mapTo(HashSet()) { it.color }
        return (Board.COLORS.firstOrNull { it !in used } ?: Board.COLORS[board.lists.size % Board.COLORS.size]).toLong()
    }

    /** A new list at the end of the view. Returns its id. */
    fun addList(viewId: String, name: String = ""): String = edit {
        needView(viewId)
        newId().also { id ->
            add(
                id, Record.LIST, Record.NAME to name, Record.COLOR to nextColor(viewId), Record.VIEW_ID to viewId, Record.SHOW_DONE to false,
                Record.GROUP to false, Record.ORDER to lastOrder(Record.LIST),
            )
        }
    }

    fun renameList(id: String, name: String) = edit { set(id, Record.NAME to name.trim().take(60)) }

    fun setListColor(id: String, color: Int) = edit { set(id, Record.COLOR to color.toLong()) }

    fun setListView(id: String, viewId: String) = edit { set(id, Record.VIEW_ID to viewId, Record.ORDER to lastOrder(Record.LIST)) }

    fun setShowDone(id: String, on: Boolean) = edit(undoable = false) { set(id, Record.SHOW_DONE to on) }

    fun setGroupByTag(id: String, on: Boolean) = edit(undoable = false) { set(id, Record.GROUP to on) }

    /** Deletes the list and its tasks. They can be restored together. */
    fun deleteList(id: String) = edit {
        for (task in live(Record.TASK)) if (task.text(Record.LIST_ID) == id) delete(task.id)
        delete(id)
    }

    /** Deletes the finished tasks of the list and returns how many there were. */
    fun clearDone(id: String): Int = edit {
        val done = live(Record.TASK).filter { it.text(Record.LIST_ID) == id && it[Record.DONE] == true }
        done.forEach { delete(it.id) }
        done.size
    }

    /** Puts the list before [beforeId], or last. */
    fun moveList(id: String, beforeId: String?) {
        if (id == beforeId) return
        edit { place(live(Record.LIST).sortedWith(byOrder), id, beforeId) }
    }

    /** Lock held. Gives [id] a place among [siblings], which are in order: before [beforeId], or last. */
    private fun Edit.place(siblings: List<Record>, id: String, beforeId: String?) {
        val others = siblings.filter { it.id != id }
        val at = others.indexOfFirst { it.id == beforeId }.let { if (it < 0) others.size else it }
        val before = others.getOrNull(at - 1)?.number(Record.ORDER)
        val after = others.getOrNull(at)?.number(Record.ORDER)
        val middle = when {
            before == null && after == null -> 0.0
            before == null -> after!! - STEP
            after == null -> before + STEP
            else -> (before + after) / 2
        }
        if ((before == null || middle > before + TIGHT) && (after == null || middle < after - TIGHT)) {
            set(id, Record.ORDER to middle)
            return
        }
        // No room left between the two: everyone gets a new place.
        val all = others.map { it.id }.toMutableList().apply { add(at, id) }
        for ((index, one) in all.withIndex()) set(one, Record.ORDER to index * STEP)
    }

    // ---- tasks

    /**
     * Adds a task at the top of the list. [raw] may have "@" marks in it. Without a [listId] it
     * goes into the first list of the view [viewId], which is made if there is none. Returns the
     * task, or null if there is nothing to add.
     */
    fun addTask(listId: String?, raw: String, tags: List<String> = emptyList(), viewId: String = Board.DEFAULT_VIEW): Task? {
        val parsed = TaskDates.parse(raw.replace("\r\n", "\n").take(MAX_TEXT), now())
        if (parsed.text.isEmpty()) return null
        val id = edit {
            val target = listId ?: board.listsOf(viewId).firstOrNull()?.id ?: firstList(viewId)
            if (!isList(target)) return@edit null
            newId().also { id ->
                add(
                    id, Record.TASK, Record.LIST_ID to target, Record.TEXT to parsed.text, Record.DONE to false, Record.DUE to parsed.due?.toString(),
                    Record.TIME to parsed.time?.let(::stored), Record.REPEAT to parsed.repeat?.key, Record.PINNED to false, Record.TAGS to tags,
                    Record.CREATED to clock(), Record.ORDER to firstOrder(target),
                )
            }
        }
        return id?.let { board.task(it) }
    }

    private fun isList(id: String): Boolean = records[id]?.let { it.kind == Record.LIST && !it.isDeleted } == true

    /**
     * The list for the first task of a view without any. When there are no lists at all it has
     * the same id on every device, so that beginning on both does not make two.
     */
    private fun Edit.firstList(viewId: String): String {
        needView(viewId)
        val id = if (live(Record.LIST).isEmpty()) FIRST_LIST else newId()
        add(
            id, Record.LIST, Record.NAME to "Tehtävät", Record.COLOR to Board.COLORS[0].toLong(), Record.VIEW_ID to viewId, Record.SHOW_DONE to false,
            Record.GROUP to false, Record.ORDER to lastOrder(Record.LIST),
        )
        return id
    }

    private fun firstOrder(listId: String): Double =
        (live(Record.TASK).filter { it.text(Record.LIST_ID) == listId }.minOfOrNull { it.number(Record.ORDER) } ?: STEP) - STEP

    /**
     * What the editor of a task leaves behind. Without any text the task is deleted: then this
     * returns false. With [revive] a task that was deleted meanwhile comes back with the new text.
     */
    fun editTask(id: String, raw: String, tags: List<String>? = null, revive: Boolean = false): Boolean {
        val parsed = TaskDates.parse(raw.replace("\r\n", "\n").take(MAX_TEXT), now())
        if (parsed.text.isEmpty()) {
            deleteTask(id)
            return false
        }
        edit {
            val old = records[id]?.takeIf { !it.isDeleted || revive } ?: return@edit
            val values = ArrayList<Pair<String, Any?>>()
            if (old.isDeleted) values += Record.DELETED to false
            values += Record.TEXT to parsed.text
            // A time alone ("@14:00") does not move a task that already has a day.
            if (parsed.due != null && !(parsed.dayFromTime && old[Record.DUE] != null)) values += Record.DUE to parsed.due.toString()
            if (parsed.time != null) values += Record.TIME to stored(parsed.time)
            if (parsed.repeat != null) values += Record.REPEAT to parsed.repeat.key
            if (tags != null) values += Record.TAGS to tags
            set(id, *values.toTypedArray())
        }
        return true
    }

    /** Sets the day, the time and the repeating. Without a day there is no time and no repeating either. */
    fun schedule(id: String, due: LocalDate?, time: LocalTime?, repeat: Repeat?) = edit {
        val day = due ?: if (time != null || repeat != null) now().toLocalDate() else null
        set(id, Record.DUE to day?.toString(), Record.TIME to time?.let(::stored), Record.REPEAT to repeat?.key)
    }

    /**
     * Finishes the task, or takes that back. When a repeating task is finished, its next time
     * is made in its place and returned. The id comes from the task and the day, so a task
     * finished on both devices does not get two.
     */
    fun toggleDone(id: String): Task? {
        val next = edit {
            val old = records[id]?.takeIf { it.kind == Record.TASK && !it.isDeleted } ?: return@edit null
            val done = old[Record.DONE] != true
            set(id, Record.DONE to done, Record.DONE_AT to if (done) clock() else null)
            if (!done) {
                // Taken back: the next time that was made then goes away, unless something has been done to it since.
                val made = (old[Record.NEXT] as? String)?.let { records[it] }
                if (made != null && made.id != id && !made.isDeleted && made.fields.values.all { it.time == made.newest }) delete(made.id)
                set(id, Record.NEXT to null)
                return@edit null
            }
            val repeat = Repeat.of(old[Record.REPEAT] as? String) ?: return@edit null
            val today = now().toLocalDate()
            var due = TaskDates.next(day(old[Record.DUE]), repeat, today)
            // Done ahead of its day, so that this very task has the id of that day: the one after it is next.
            while ("${id.substringBefore('~')}~$due" == id) due = TaskDates.next(due, repeat, today)
            val nextId = "${id.substringBefore('~')}~$due"
            if (records[nextId]?.isDeleted == false) return@edit null
            add(
                nextId, Record.TASK, Record.LIST_ID to old[Record.LIST_ID], Record.TEXT to old[Record.TEXT], Record.DONE to false, Record.DONE_AT to null,
                Record.DUE to due.toString(), Record.TIME to old[Record.TIME], Record.REPEAT to repeat.key, Record.PINNED to old[Record.PINNED],
                Record.TAGS to old[Record.TAGS], Record.CREATED to clock(), Record.ORDER to old.number(Record.ORDER) - TIGHT, Record.NEXT to null,
            )
            set(id, Record.NEXT to nextId)
            nextId
        }
        return next?.let { board.task(it) }
    }

    fun togglePin(id: String) = edit { records[id]?.let { set(id, Record.PINNED to (it[Record.PINNED] != true)) } }

    fun deleteTask(id: String) = edit { delete(id) }

    /**
     * Moves the task into [listId] before the task [beforeId]. Without one, or before one that is
     * finished, an unfinished task goes right after the last unfinished one: the finished ones
     * keep their old places in between, where they are not seen.
     */
    fun moveTask(id: String, listId: String, beforeId: String?) {
        if (id == beforeId) return
        edit {
            val task = records[id]?.takeIf { !it.isDeleted } ?: return@edit
            if (!isList(listId)) return@edit
            val siblings = live(Record.TASK).filter { it.text(Record.LIST_ID) == listId }.sortedWith(byOrder)
            val finished = task[Record.DONE] == true
            val wanted = siblings.firstOrNull { it.id == beforeId }?.takeIf { finished || it[Record.DONE] != true }
            val target = when {
                wanted != null -> wanted.id
                finished -> null
                else -> siblings.filter { it.id != id }.let { others -> others.getOrNull(others.indexOfLast { it[Record.DONE] != true } + 1)?.id }
            }
            set(id, Record.LIST_ID to listId)
            place(siblings, id, target)
        }
    }

    // ---- views

    /** A new view with an empty list in it, as there is nothing to do in a view without lists. Returns its id. */
    fun addView(): String = edit {
        needView(Board.DEFAULT_VIEW)
        val id = newId()
        add(id, Record.VIEW, Record.NAME to "Näkymä ${live(Record.VIEW).size + 1}", Record.ORDER to lastOrder(Record.VIEW))
        add(
            newId(), Record.LIST, Record.NAME to "Tehtävät", Record.COLOR to Board.COLORS[0].toLong(), Record.VIEW_ID to id, Record.SHOW_DONE to false,
            Record.GROUP to false, Record.ORDER to lastOrder(Record.LIST),
        )
        id
    }

    fun renameView(id: String, name: String) {
        if (name.isBlank()) return
        edit {
            needView(id)
            set(id, Record.NAME to name.trim().take(40))
        }
    }

    /** Deletes the view with its lists and tasks. The last view stays. */
    fun deleteView(id: String) = edit {
        if (live(Record.VIEW).size < 2) return@edit
        val lists = live(Record.LIST).filter { it.text(Record.VIEW_ID) == id }.mapTo(HashSet()) { it.id }
        for (task in live(Record.TASK)) if (task.text(Record.LIST_ID) in lists) delete(task.id)
        lists.forEach { delete(it) }
        delete(id)
    }

    // ---- tags

    fun addTag(name: String): String? {
        if (name.isBlank()) return null
        return edit {
            val used = board.tags.mapTo(HashSet()) { it.color }
            val color = Board.COLORS.firstOrNull { it !in used } ?: Board.COLORS[board.tags.size % Board.COLORS.size]
            newId().also { add(it, Record.TAG, Record.NAME to name.trim().take(30), Record.COLOR to color.toLong(), Record.ORDER to lastOrder(Record.TAG)) }
        }
    }

    fun renameTag(id: String, name: String) {
        if (name.isNotBlank()) edit { set(id, Record.NAME to name.trim().take(30)) }
    }

    fun setTagColor(id: String, color: Int) = edit { set(id, Record.COLOR to color.toLong()) }

    fun deleteTag(id: String) = edit {
        for (task in live(Record.TASK)) {
            val tags = task[Record.TAGS] as? List<*> ?: continue
            if (id in tags) set(task.id, Record.TAGS to tags.filter { it != id })
        }
        delete(id)
    }

    // ---- what was deleted

    /** What was deleted in the last [KEEP_DELETED_DAYS] days, on either device, the latest first. */
    fun deleted(): List<DeletedGroup> = synchronized(lock) {
        val limit = keepUntil()
        val gone = records.values.filter { it.isDeleted && it.fields.getValue(Record.DELETED).time > limit && it.fields.size > 1 && it.kind in KINDS }
        gone.groupBy { it.fields.getValue(Record.DELETED).time }.map { (at, together) -> DeletedGroup(label(together), at, together.map { it.id }) }
            .sortedByDescending { it.at }
    }

    private fun label(together: List<Record>): String {
        fun name(one: Record) = one.text(Record.NAME).ifBlank { "Nimetön" }
        val tasks = together.filter { it.kind == Record.TASK }
        val lists = together.filter { it.kind == Record.LIST }
        fun count() = if (tasks.size == 1) "1 tehtävä" else "${tasks.size} tehtävää"
        together.firstOrNull { it.kind == Record.VIEW }?.let { return "Näkymä ${name(it)}, listoja ${lists.size}, ${count()}" }
        lists.firstOrNull()?.let { return "Lista ${name(it)}, ${count()}" }
        together.firstOrNull { it.kind == Record.TAG }?.let { return "Tägi ${name(it)}" }
        return if (tasks.size == 1) tasks[0].text(Record.TEXT).lineSequence().first().take(120) else count()
    }

    fun restore(group: DeletedGroup) = edit { for (id in group.ids) set(id, Record.DELETED to false) }

    // ---- from the old app

    /** How many lists and tasks of the old app are here among the deleted ones, from where they can be brought back. */
    fun deletedOf(found: OldTasks): Int = synchronized(lock) {
        (found.lists.map { it.id } + found.lists.flatMap { list -> list.tasks.map { it.id } }).count { id -> records[id]?.let { it.isDeleted && it.fields.size > 1 } == true }
    }

    /** Adds what was read from the old app's file, except what is here already. Returns the number of lists and tasks added. */
    fun take(found: OldTasks): Pair<Int, Int> = edit {
        fun missing(id: String) = records[id] == null
        var lists = 0
        var tasks = 0
        for ((index, view) in found.views.withIndex()) {
            if (missing(view.id)) add(view.id, Record.VIEW, Record.NAME to view.name, Record.ORDER to index * STEP)
            // The first view was made by itself here, and nobody has named it: the old name is better.
            else if (records[view.id]?.fields?.get(Record.NAME)?.time == 1L) set(view.id, Record.NAME to view.name)
        }
        for (tag in found.tags) {
            if (missing(tag.id)) add(tag.id, Record.TAG, Record.NAME to tag.name, Record.COLOR to tag.color.toLong(), Record.ORDER to lastOrder(Record.TAG))
        }
        for (list in found.lists) {
            if (missing(list.id)) {
                add(
                    list.id, Record.LIST, Record.NAME to list.name, Record.COLOR to list.color.toLong(), Record.VIEW_ID to list.viewId, Record.SHOW_DONE to list.showDone,
                    Record.GROUP to list.groupByTag, Record.ORDER to lastOrder(Record.LIST),
                )
                lists++
            }
            for ((index, task) in list.tasks.withIndex()) {
                if (!missing(task.id)) continue
                add(
                    task.id, Record.TASK, Record.LIST_ID to list.id, Record.TEXT to task.text, Record.DONE to task.done, Record.DONE_AT to task.doneAt,
                    Record.DUE to task.due?.toString(), Record.TIME to task.time?.let(::stored), Record.REPEAT to task.repeat?.key, Record.PINNED to task.pinned,
                    Record.TAGS to task.tags, Record.CREATED to task.created, Record.ORDER to index * STEP,
                )
                tasks++
            }
        }
        lists to tasks
    }

    // Last, when everything above is in its place.
    init {
        load()
        synchronized(lock) { rebuild() }
    }

    companion object {
        const val KEEP_DELETED_DAYS = 30L
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val BACKUPS = 14
        private const val FLUSH_TRIES = 4
        private const val TELL_AFTER = 3
        private const val MAX_BUSY_ROUNDS = 10
        private const val MAX_UNDO = 100
        private const val MAX_TEXT = 100_000
        private const val SUFFIX = ".json"
        private const val STEP = 1024.0
        private const val TIGHT = 1e-6
        private const val RESCUED = "palautetut-tehtavat"
        private const val FIRST_LIST = "ensimmainen-lista"
        private const val ID_LETTERS = "0123456789abcdefghijklmnopqrstuvwxyz"
        private val DEVICE = Regex("[0-9a-f]{8}")
        private val KINDS = setOf(Record.LIST, Record.TASK, Record.VIEW, Record.TAG)

        internal fun stored(time: LocalTime): String = "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"

        internal fun day(value: Any?): LocalDate? = try {
            (value as? String)?.let { LocalDate.parse(it) }
        } catch (_: java.time.DateTimeException) {
            null
        }

        internal fun clockTime(value: Any?): LocalTime? = try {
            (value as? String)?.let { LocalTime.parse(it) }
        } catch (_: java.time.DateTimeException) {
            null
        }
    }
}
