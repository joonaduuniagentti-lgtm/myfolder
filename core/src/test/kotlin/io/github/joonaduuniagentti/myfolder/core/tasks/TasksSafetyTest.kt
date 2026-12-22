package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Things that go wrong: wrong clocks, late files, broken files, everything at once. */
class TasksSafetyTest {
    private val base: Path = Files.createTempDirectory("myfolder-tasks")
    private var time = LocalDateTime.of(2026, 12, 22, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val stores = ArrayList<TasksStore>()

    private inner class Device(val name: String) {
        val root: Path = Files.createDirectories(base.resolve(name).resolve("shared"))
        val state: Path = base.resolve(name).resolve("state")
        var skew = 0L
        var written = 0
        var usable = true
        var store = open()

        fun open() = TasksStore(root, state, { usable }, { written++ }, { }, { time++ + skew }, { ZoneOffset.UTC }).also { stores += it }

        fun restart() {
            store.close()
            store = open()
        }

        val id get() = String(Files.readAllBytes(state.resolve("laite")))
        fun texts(): List<String> = store.board.lists.flatMap { it.tasks }.map { it.text }
        fun open(list: String) = store.board.list(list)!!.tasks.filter { !it.done }.joinToString("") { it.text }
    }

    @AfterTest
    fun cleanUp() {
        stores.forEach { it.close() }
        FileOps.deleteTree(base)
    }

    // ---------------------------------------------------------------- repeating tasks

    /** Tomorrow's round is moved to today and finished: the round after it has to come. */
    @Test
    fun aRepeatingTaskDoneAheadOfItsDayGoesOn() {
        val store = Device("a").store
        val first = store.addTask(null, "Lääke @päivittäin")!!
        val second = store.toggleDone(first.id)!! // due 23.12.
        store.schedule(second.id, LocalDate.of(2026, 12, 22), null, Repeat.DAILY)
        store.toggleDone(second.id)
        val open = store.board.lists[0].tasks.filter { !it.done }
        assertEquals(listOf("Lääke"), open.map { it.text }, "the repeating task ended")
    }

    /** The same task, and the press is taken back: at least the task itself has to be there. */
    @Test
    fun takingBackTheFinishingDoesNotDeleteTheTask() {
        val store = Device("a").store
        val first = store.addTask(null, "Viikkoraportti @joka ma")!! // due 28.12.
        val second = store.toggleDone(first.id)!! // due 4.1.
        store.schedule(second.id, LocalDate.of(2026, 12, 28), null, Repeat.WEEKLY)
        store.toggleDone(second.id)
        store.toggleDone(second.id)
        assertNotNull(store.board.task(second.id), "the task vanished when its finishing was taken back")
        assertEquals(1, store.board.lists[0].tasks.count { !it.done })
    }

    /** The next round has already been changed when the finishing of the one before is taken back: the change is not thrown away. */
    @Test
    fun aRoundThatHasBeenChangedStays() {
        val store = Device("a").store
        val first = store.addTask(null, "Lääke @päivittäin")!!
        val second = store.toggleDone(first.id)!!
        store.editTask(second.id, "Lääke, uusi annostus")
        store.toggleDone(first.id)
        assertNotNull(store.board.task(second.id))
        // Taken back on another day than it was finished: the round made then goes away, and no other.
        val third = store.toggleDone(second.id)!!
        time += 3L * 24 * 3600 * 1000
        store.toggleDone(second.id)
        assertEquals(null, store.board.task(third.id))
    }

    /** Edited while the other device deletes it: the new text wins over the deletion. */
    @Test
    fun aTaskDeletedWhileItWasEditedComesBack() {
        val store = Device("a").store
        val task = store.addTask(null, "Vanha")!!
        store.deleteTask(task.id)
        store.editTask(task.id, "Uusi")
        assertEquals(null, store.board.task(task.id))
        store.editTask(task.id, "Uusi", revive = true)
        assertEquals("Uusi", store.board.task(task.id)!!.text)
    }

    @Test
    fun whatIsExportedCanBeBroughtBack() {
        val a = Device("a")
        val tag = a.store.addTag("Kauppa")!!
        val task = a.store.addTask(null, "Maito \"rasvaton\" @joka ma 9:00", listOf(tag))!!
        a.store.addTask(null, "Tehty")!!.let { a.store.toggleDone(it.id) }
        a.store.addView()
        val b = Device("b")
        assertEquals("Tuotu 2 listaa ja 2 tehtävää.", OldTasks.take(OldTasks.export(a.store.board), b.store, NotesStore(b.root)))
        assertEquals(a.store.board.views.map { it.name }, b.store.board.views.map { it.name })
        assertEquals(a.store.board.task(task.id)!!.copy(order = 0.0), b.store.board.task(task.id)!!.copy(order = 0.0))
    }

    // ---------------------------------------------------------------- dragging

    /** Finished tasks stay where they were among the others, also when they are not shown. */
    @Test
    fun aTaskDraggedToTheEndIsAtTheEnd() {
        val a = Device("a")
        val store = a.store
        val list = store.addList(Board.DEFAULT_VIEW, "L")
        for (n in listOf("d", "c", "b", "a")) store.addTask(list, n)
        fun id(text: String) = store.board.list(list)!!.tasks.first { it.text == text }.id
        store.toggleDone(id("b"))
        assertEquals("acd", a.open(list))
        store.moveTask(id("a"), list, null) // what TasksUi.drop() asks for below the last open task
        assertEquals("cda", a.open(list))
    }

    /** A long press without moving on the last open task: TasksUi.aim() finds nothing below it. */
    @Test
    fun aTaskHeldAndLetGoStaysInItsPlace() {
        val a = Device("a")
        val store = a.store
        val list = store.addList(Board.DEFAULT_VIEW, "L")
        for (n in listOf("d", "c", "b", "a")) store.addTask(list, n)
        fun id(text: String) = store.board.list(list)!!.tasks.first { it.text == text }.id
        store.toggleDone(id("a"))
        assertEquals("bcd", a.open(list))
        store.moveTask(id("d"), list, null)
        assertEquals("bcd", a.open(list))
    }

    // ---------------------------------------------------------------- importing

    @Test
    fun anImportTakenBackIsFoundAmongTheDeleted() {
        val a = Device("a")
        val file = """{"lists":[{"id":"l1","name":"Arki","tasks":[{"id":"t1","text":"Maito"}]}]}""".toByteArray()
        val notes = NotesStore(a.root)
        assertEquals("Tuotu 1 lista ja 1 tehtävä.", OldTasks.take(file, a.store, notes))
        a.store.undo()
        assertEquals(emptyList(), a.texts())
        // What was deleted here on purpose does not come back by itself, but the user is told where it is.
        assertTrue("Poistetut" in OldTasks.take(file, a.store, notes))
        a.store.restore(a.store.deleted().first())
        assertEquals(listOf("Maito"), a.texts())
    }

    // ---------------------------------------------------------------- broken files

    @Test
    fun brokenFilesOnlyFailInTheExpectedWay() {
        val a = Device("a")
        repeat(20) { a.store.addTask(null, "Tehtävä $it @huomenna 9:00 \"ä\\") }
        a.store.flush()
        val good = Files.readAllBytes(a.store.folder.resolve(a.id + ".json"))
        val old = """{"version":2,"workspaces":[{"id":"w","name":"K"}],"tags":[{"id":"t","name":"x","color":"#123456"}],"lists":[{"id":"l","name":"A","type":"note","note":"<b>a&#x1F600;<br>&#99999999;</b><"},{"id":"m","tasks":[{"id":"q","text":"z","due":"2026-02-30","time":"99:99","tags":[1],"created":1e999}]}]}""".toByteArray()
        val random = Random(7)
        val b = Device("b")
        val arriving = Files.createDirectories(b.store.folder).resolve("0badf11e.json")
        repeat(4_000) { n ->
            val from = if (n % 2 == 0) good else old
            val bytes = from.copyOf()
            repeat(1 + random.nextInt(4)) {
                val at = random.nextInt(bytes.size)
                bytes[at] = if (random.nextBoolean()) random.nextInt(256).toByte() else "{}[]\",:0-9e\\u".random(random).code.toByte()
            }
            val cut = if (random.nextInt(5) == 0) bytes.copyOf(random.nextInt(bytes.size)) else bytes
            if (n % 2 == 0) {
                Files.write(arriving, cut)
                b.store.arrived(arriving)
                b.store.refresh()
            } else {
                OldTasks.read(cut)
            }
        }
        // Whatever came in, the tasks go on working.
        b.store.addTask(null, "Yhä toimii")
        b.restart()
        assertTrue("Yhä toimii" in b.texts())
    }

    // ---------------------------------------------------------------- two devices, wrong clocks, late files

    /** Files travel at any time and in any order, also old ones after new ones, and as conflict copies. */
    @Test
    fun clocksApartAndFilesInOddOrders() {
        val seeds = System.getenv("MYFOLDER_SEEDS")?.toIntOrNull() ?: 40
        for (seed in 0 until seeds) {
            val random = Random(seed + 1000)
            val devices = listOf(Device("a$seed"), Device("b$seed"))
            devices[0].skew = random.nextLong(-3, 3) * 24 * 3600 * 1000L * random.nextInt(0, 20)
            val sent = ArrayList<Triple<Device, String, ByteArray>>() // to, name, bytes
            val added = HashSet<String>()
            fun ship(from: Device, to: Device) {
                from.store.flush()
                if (!Files.isDirectory(from.store.folder)) return
                for (file in FileOps.list(from.store.folder)) {
                    val name = file.fileName.toString()
                    if (name == to.id + ".json" || !name.endsWith(".json")) continue
                    // The store may be removing a copy that it has taken in, at this very moment.
                    val bytes = try {
                        Files.readAllBytes(file)
                    } catch (_: java.nio.file.NoSuchFileException) {
                        continue
                    }
                    sent += Triple(to, name, bytes)
                }
            }
            fun deliver(one: Triple<Device, String, ByteArray>) {
                val folder = Files.createDirectories(one.first.store.folder)
                Files.write(folder.resolve(one.second), one.third)
                one.first.store.arrived(folder.resolve(one.second))
            }
            repeat(150) { step ->
                val at = random.nextInt(2)
                val device = devices[at]
                val store = device.store
                time += random.nextLong(5) * 1000
                val task = store.board.lists.flatMap { it.tasks }.randomOrNull(random)
                val list = store.board.lists.randomOrNull(random)
                when (random.nextInt(22)) {
                    0, 1, 2, 3 -> store.addTask(list?.id, "$seed-$step${if (random.nextInt(3) == 0) " @päivittäin" else ""}")?.let { added += it.text }
                    4 -> store.addList(store.board.views.random(random).id, "L$step")
                    5 -> if (random.nextInt(3) == 0 && list != null) store.deleteList(list.id)
                    6, 7 -> task?.let { store.toggleDone(it.id) }
                    8 -> if (task != null && list != null) store.moveTask(task.id, list.id, list.tasks.randomOrNull(random)?.id)
                    9 -> if (random.nextInt(3) == 0) task?.let { store.deleteTask(it.id) }
                    10, 11 -> store.undo()
                    12, 13 -> ship(device, devices[1 - at])
                    14, 15, 16 -> if (sent.isNotEmpty()) deliver(sent.removeAt(random.nextInt(sent.size)))
                    17 -> device.restart()
                    18 -> store.refresh()
                    19 -> if (random.nextInt(4) == 0) { // the hidden folder is emptied
                        FileOps.deleteTree(store.folder)
                        store.refresh()
                    }
                    20 -> if (random.nextInt(3) == 0 && Files.exists(store.folder.resolve(device.id + ".json"))) { // an older version of the own file comes back
                        store.flush()
                        val own = store.folder.resolve(device.id + ".json")
                        if (Files.exists(own)) {
                            Files.move(own, FileOps.firstFree(store.folder.resolve(Names.conflictPath(device.id + ".json", time, "puhelin"))))
                            Files.write(own, """{"tehtavat":1,"laite":"x","tiedot":[]}""".toByteArray())
                            store.arrived(own)
                        }
                    }
                    21 -> if (random.nextInt(8) == 0) device.skew = random.nextLong(-40, 40) * 24 * 3600 * 1000L // the clock is set
                }
            }
            // Whatever happens, there comes a time when everything has arrived.
            repeat(4) {
                for ((x, y) in listOf(devices[0] to devices[1], devices[1] to devices[0])) {
                    x.store.refresh()
                    ship(x, y)
                    while (sent.isNotEmpty()) deliver(sent.removeAt(sent.size - 1))
                    // Late old files must not matter: the newest is sent last.
                    ship(x, y)
                    while (sent.isNotEmpty()) deliver(sent.removeAt(0))
                    y.store.refresh()
                    y.store.flush()
                }
            }
            fun all(device: Device) = device.store.board.run {
                lists.joinToString("\n") { l -> "${l.id} ${l.name} ${l.viewId} ${l.color}: " + l.tasks.joinToString { "${it.id} ${it.text} ${it.done} ${it.due} ${it.pinned}" } }
            }
            assertEquals(all(devices[0]), all(devices[1]), "seed $seed")
            val stable = devices.sumOf { it.written }
            repeat(3) {
                for ((x, y) in listOf(devices[0] to devices[1], devices[1] to devices[0])) {
                    x.store.refresh()
                    ship(x, y)
                    while (sent.isNotEmpty()) deliver(sent.removeAt(0))
                    y.store.refresh()
                    y.store.flush()
                }
            }
            assertEquals(stable, devices.sumOf { it.written }, "seed $seed writes on and on")
            devices.forEach { it.restart() }
            assertEquals(all(devices[0]), all(devices[1]), "seed $seed after a restart")
            stores.forEach { it.close() }
            stores.clear() // or thousands of them would stay in memory
        }
    }

    // ---------------------------------------------------------------- threads

    @Test
    fun noDeadlockWhenEverythingHappensAtOnce() {
        val a = Device("a")
        val list = a.store.addList(Board.DEFAULT_VIEW, "L")
        a.store.watch { a.store.board.lists.size; a.store.canUndo; a.store.deleted().size }
        val threads = (0 until 6).map { n ->
            Thread {
                val random = Random(n)
                repeat(400) { step ->
                    when (random.nextInt(8)) {
                        0, 1 -> a.store.addTask(list, "$n-$step")
                        2 -> a.store.board.lists[0].tasks.randomOrNull(random)?.let { a.store.toggleDone(it.id) }
                        3 -> a.store.undo()
                        4 -> a.store.refresh()
                        5 -> a.store.arrived(a.store.folder.resolve("x.json"))
                        6 -> a.store.flush(50)
                        7 -> a.store.prefs["k"] = "$step"
                    }
                }
            }.apply { isDaemon = true }.also { it.start() }
        }
        threads.forEach { it.join(60_000) }
        assertTrue(threads.none { it.isAlive }, "stuck: " + threads.filter { it.isAlive }.joinToString { t -> t.stackTrace.take(6).joinToString(" < ") })
        val before = a.texts()
        a.restart()
        assertEquals(before, a.texts())
    }

    // ---------------------------------------------------------------- size

    @Test
    fun aLotOfTasks() {
        val a = Device("a")
        val list = a.store.addList(Board.DEFAULT_VIEW, "L")
        val tasks = (0 until 10_000).joinToString(",") { """{"id":"t$it","text":"Tehtävä numero $it, jossa on jonkin verran tekstiä","done":${it % 3 == 0}}""" }
        a.store.take(OldTasks.read("""{"lists":[{"id":"l1","name":"Iso","tasks":[$tasks]}]}""".toByteArray())!!)
        repeat(20) { a.store.addTask(list, "lämmittely $it") }
        val started = System.nanoTime()
        repeat(20) { a.store.addTask(list, "x$it") }
        println("  one change with 10 000 tasks: ${(System.nanoTime() - started) / 20 / 1_000_000.0} ms on the calling thread")
        a.store.flush(20_000)
        println("  file: ${Files.size(a.store.folder.resolve(a.id + ".json")) / 1024} kB")
    }
}
