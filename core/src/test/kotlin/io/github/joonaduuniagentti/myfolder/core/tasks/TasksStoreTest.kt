package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.notes.RichText
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TasksStoreTest {
    private val base: Path = Files.createTempDirectory("myfolder-tasks")
    private var time = LocalDateTime.of(2026, 12, 22, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val stores = ArrayList<TasksStore>()

    /** A device: its own data, and a shared folder that the test copies to the other one. */
    private inner class Device(val name: String) {
        val root: Path = Files.createDirectories(base.resolve(name).resolve("shared"))
        val state: Path = base.resolve(name).resolve("state")
        var usable = true
        var written = 0
        var changes = 0
        var store = open()

        fun open() = TasksStore(root, state, { usable }, { written++ }, { changes++ }, { time++ }, { ZoneOffset.UTC }).also { stores += it }

        fun restart(): TasksStore {
            store.close()
            store = open()
            return store
        }

        fun files(): List<String> = root.resolve(Names.TASKS_DIR).let { if (Files.exists(it)) FileOps.list(it).map { f -> f.fileName.toString() }.sorted() else emptyList() }

        fun texts(list: String? = null): List<String> = store.board.lists.filter { list == null || it.id == list }.flatMap { it.tasks }.map { it.text }
    }

    /** What the sync does: every file goes to the other device, except the one that the other device itself writes. */
    private fun Device.sendTo(other: Device) {
        store.flush()
        val target = Files.createDirectories(other.root.resolve(Names.TASKS_DIR))
        val theirs = String(Files.readAllBytes(other.state.resolve("laite"))) + ".json"
        for (file in files()) {
            val bytes = Files.readAllBytes(store.folder.resolve(file))
            val there = target.resolve(file)
            if (file == theirs || Files.exists(there) && Files.readAllBytes(there).contentEquals(bytes)) continue
            Files.write(there, bytes)
            other.store.arrived(there)
        }
        other.store.refresh()
        other.store.flush()
    }

    private fun sync(a: Device, b: Device) {
        repeat(2) {
            a.store.refresh()
            a.sendTo(b)
            b.sendTo(a)
        }
    }

    private fun shown(store: TasksStore): String = store.board.run {
        views.joinToString { it.name } + " / " + tags.joinToString { it.name } + "\n" + lists.joinToString("\n") { list ->
            "${list.name} ${list.color} ${list.viewId}: " + list.tasks.joinToString(" | ") { "${it.text} ${it.done} ${it.due} ${it.time} ${it.repeat} ${it.pinned} ${it.tags}" }
        }
    }

    @AfterTest
    fun cleanUp() {
        stores.forEach { it.close() }
        FileOps.deleteTree(base)
    }

    @Test
    fun jsonIsReadAsItWasWritten() {
        val value = linkedMapOf(
            "teksti" to "rivi\nlainaus \" ja \\ \u2028 \u0001 äö 😀", "puolikas" to "\uD83D", "luku" to 5L, "iso" to 1766400000000L, "murto" to 0.1, "pieni" to 1e-7,
            "tyhjä" to null, "kyllä" to true, "lista" to listOf(1L, listOf<Any?>(), linkedMapOf<String, Any?>()),
        )
        assertEquals(value as Any, Json.parse(String(Json.write(value).toByteArray(), Charsets.UTF_8)))
        assertEquals(listOf(-3L, 2.5, "ä"), Json.parse(" [ -3 , 2.5e0 , \"\\u00e4\" ] "))
        for (bad in listOf("", "{", "[1,]", "{\"a\"}", "nul", "\"a", "[1] x", "{\"a\":1,}", "1a", "[".repeat(5000))) {
            assertNotNull(runCatching { Json.parse(bad) }.exceptionOrNull() as? Json.ParseException, bad.take(20))
        }
    }

    @Test
    fun addingEditingAndFinishing() {
        val a = Device("a")
        val store = a.store
        assertNull(store.addTask(null, "  "))
        assertTrue(store.board.isEmpty)
        val first = store.addTask(null, "Osta maitoa @huomenna 9:00")!!
        assertEquals("Osta maitoa", first.text)
        assertEquals(LocalDate.of(2026, 12, 23), first.due)
        assertEquals(LocalTime.of(9, 0), first.time)
        val list = store.board.lists.single()
        assertEquals("Tehtävät", list.name)
        store.addTask(list.id, "Toinen")
        assertEquals(listOf("Toinen", "Osta maitoa"), a.texts()) // the newest on top

        // A time alone does not move a task that has a day.
        assertTrue(store.editTask(first.id, "Osta kauramaitoa @14:30"))
        store.board.task(first.id)!!.let {
            assertEquals("Osta kauramaitoa", it.text)
            assertEquals(LocalDate.of(2026, 12, 23), it.due)
            assertEquals(LocalTime.of(14, 30), it.time)
        }
        assertNull(store.toggleDone(first.id))
        assertTrue(store.board.task(first.id)!!.done)
        assertEquals(1, store.board.lists.single().openCount)
        assertFalse(store.editTask(first.id, " \n "))
        assertNull(store.board.task(first.id))
        store.schedule(store.board.lists[0].tasks[0].id, null, LocalTime.of(8, 0), null)
        assertEquals(LocalDate.of(2026, 12, 22), store.board.lists[0].tasks[0].due)

        val before = shown(store)
        assertEquals(before, shown(a.restart()))
        assertEquals(emptyList(), FileOps.list(a.state).filter { it.toString().endsWith(".new") })
    }

    @Test
    fun repeatingTasks() {
        val store = Device("a").store
        val task = store.addTask(null, "Lääke @päivittäin 8:00")!!
        val next = store.toggleDone(task.id)!!
        assertEquals("${task.id}~2026-12-23", next.id)
        assertEquals(LocalTime.of(8, 0), next.time)
        assertEquals(listOf(next.id, task.id), store.board.lists[0].tasks.map { it.id })
        assertNull(store.toggleDone(task.id)) // taken back
        assertNull(store.board.task(next.id))
        assertNotNull(store.toggleDone(task.id))
        val third = store.toggleDone(next.id)!!
        assertEquals("${task.id}~2026-12-24", third.id)
        store.toggleDone(next.id)
        assertNull(store.board.task(third.id))
        assertEquals(2, store.board.lists[0].tasks.size)
        assertTrue(store.undo()) // the finishing is taken back again, so the third is there
        assertNotNull(store.board.task(third.id))
    }

    @Test
    fun movingKeepsTheOrder() {
        val a = Device("a")
        val store = a.store
        val list = store.addList(Board.DEFAULT_VIEW, "Eka")
        val other = store.addList(Board.DEFAULT_VIEW, "Toka")
        for (n in 5 downTo 1) store.addTask(list, "$n")
        fun id(text: String) = store.board.lists.flatMap { it.tasks }.first { it.text == text }.id
        store.moveTask(id("5"), list, id("2"))
        assertEquals("15234", a.texts(list).joinToString(""))
        store.moveTask(id("1"), list, null)
        assertEquals("52341", a.texts(list).joinToString(""))
        store.toggleDone(id("4"))
        store.moveTask(id("5"), list, null) // after the last unfinished one; the finished 4 keeps its place in between
        assertEquals("23415", a.texts(list).joinToString(""))
        store.moveTask(id("5"), list, id("4")) // before a finished one is the same as last
        assertEquals("23415", a.texts(list).joinToString(""))
        store.moveTask(id("3"), other, null)
        assertEquals("3", a.texts(other).joinToString(""))
        // Always into the same gap: the places run out and are made again.
        repeat(200) { n -> store.moveTask(id(if (n % 2 == 0) "1" else "5"), list, id(if (n % 2 == 0) "5" else "1")) }
        assertEquals("2451", a.texts(list).joinToString(""))
        store.moveList(other, list)
        assertEquals(listOf("Toka", "Eka"), store.board.lists.map { it.name })
        store.moveList(other, null)
        assertEquals(listOf("Eka", "Toka"), store.board.lists.map { it.name })
    }

    @Test
    fun undoTakesBackTheWholeAction() {
        val store = Device("a").store
        val tag = store.addTag("kauppa")!!
        val task = store.addTask(null, "Maito", listOf(tag))!!
        val list = store.board.lists[0].id
        store.addTask(list, "Leipä @tänään")
        val before = shown(store)
        store.deleteList(list)
        assertTrue(store.board.isEmpty)
        assertTrue(store.undo())
        assertEquals(before, shown(store))
        store.deleteTag(tag)
        assertEquals(emptyList(), store.board.task(task.id)!!.tags)
        store.undo()
        assertEquals(before, shown(store))
        val view = store.addView()
        assertEquals("Näkymä 2", store.board.views[1].name)
        assertEquals(1, store.board.listsOf(view).size)
        store.addTask(store.board.listsOf(view)[0].id, "Työasia")
        store.deleteView(view)
        assertEquals(before, shown(store))
        store.deleteView(Board.DEFAULT_VIEW) // the last one stays
        assertEquals(before, shown(store))
        val gone = store.deleted().first()
        assertEquals("Näkymä Näkymä 2, listoja 1, 1 tehtävä", gone.label)
        store.restore(gone)
        assertEquals(listOf("Työasia"), store.board.listsOf(view).flatMap { it.tasks }.map { it.text })
        while (store.canUndo) store.undo()
        assertTrue(store.board.isEmpty)
    }

    @Test
    fun changesOnBothDevicesAreJoined() {
        val a = Device("a")
        val b = Device("b")
        val task = a.store.addTask(null, "Yhteinen")!!
        b.store.addTask(null, "Toisella") // both begin on their own: still one list
        sync(a, b)
        assertEquals(shown(a.store), shown(b.store))
        assertEquals(1, a.store.board.lists.size)
        assertEquals(setOf("Yhteinen", "Toisella"), a.texts().toSet())

        // Different things of the same task.
        a.store.toggleDone(task.id)
        b.store.editTask(task.id, "Yhteinen, tarkennettu @pe")
        sync(a, b)
        assertEquals(shown(a.store), shown(b.store))
        a.store.board.task(task.id)!!.let {
            assertTrue(it.done)
            assertEquals("Yhteinen, tarkennettu", it.text)
            assertEquals(LocalDate.of(2026, 12, 25), it.due)
        }
        // The same thing: the later one holds.
        a.store.editTask(task.id, "Aikaisempi")
        b.store.editTask(task.id, "Myöhempi")
        sync(a, b)
        assertEquals("Myöhempi", a.store.board.task(task.id)!!.text)
        assertEquals(shown(a.store), shown(b.store))

        // Undoing here does not take back what was done there since.
        a.store.editTask(task.id, "Täällä")
        sync(a, b)
        b.store.editTask(task.id, "Tuolla")
        sync(a, b)
        a.store.undo()
        assertEquals("Tuolla", a.store.board.task(task.id)!!.text)
    }

    @Test
    fun nothingIsWrittenBackWithoutReason() {
        val a = Device("a")
        val b = Device("b")
        a.store.addTask(null, "Yksi")
        sync(a, b)
        sync(b, a)
        val before = a.written + b.written
        assertEquals(1, before) // b has only read
        repeat(3) { sync(a, b) }
        assertEquals(before, a.written + b.written)
        b.restart()
        a.restart()
        repeat(3) { sync(a, b) }
        assertEquals(before, a.written + b.written)
    }

    @Test
    fun aTaskPutIntoAListDeletedElsewhereIsNotLost() {
        val a = Device("a")
        val b = Device("b")
        val list = a.store.addList(Board.DEFAULT_VIEW, "Reissu")
        a.store.addTask(list, "Passi")
        sync(a, b)
        a.store.deleteList(list)
        b.store.addTask(list, "Liput")
        sync(a, b)
        assertEquals(shown(a.store), shown(b.store))
        assertEquals("Palautetut tehtävät", a.store.board.lists.single().name)
        assertEquals(listOf("Liput"), a.texts())
        val stable = a.written + b.written
        repeat(3) { sync(a, b) }
        assertEquals(stable, a.written + b.written)
    }

    @Test
    fun oldDeletionsShrinkAndStayDeleted() {
        val a = Device("a")
        val b = Device("b")
        val task = a.store.addTask(null, "Salainen lahja")!!
        a.store.addTask(null, "Jää")
        sync(a, b)
        a.store.deleteTask(task.id)
        sync(a, b)
        assertEquals(1, b.store.deleted().size)
        time += 31L * 24 * 3600 * 1000
        assertEquals(0, b.store.deleted().size)
        a.restart()
        a.store.addTask(null, "Uusi")
        b.restart()
        b.store.addTask(null, "Uusi 2")
        sync(a, b)
        assertEquals(setOf("Jää", "Uusi", "Uusi 2"), a.texts().toSet())
        assertEquals(shown(a.store), shown(b.store))
        for (device in listOf(a, b)) for (file in device.files()) {
            assertFalse("Salainen" in String(Files.readAllBytes(device.store.folder.resolve(file))), "$file of ${device.name}")
        }
        val stable = a.written + b.written
        repeat(3) { sync(a, b) }
        assertEquals(stable, a.written + b.written)
    }

    @Test
    fun theFolderMayBeAway() {
        val a = Device("a")
        a.usable = false
        a.store.addTask(null, "Ilman kansiota")
        a.store.refresh()
        a.store.flush()
        assertEquals(emptyList(), a.files())
        a.restart()
        assertEquals(listOf("Ilman kansiota"), a.texts())
        a.usable = true
        a.store.refresh()
        a.store.flush()
        assertEquals(1, a.files().size)
        // The user empties the folder: what this device knows is put there again.
        FileOps.deleteTree(a.store.folder)
        a.store.refresh()
        a.store.flush()
        assertEquals(1, a.files().size)
        // The whole shared folder is gone: it is not made again here.
        FileOps.deleteTree(a.root)
        a.store.addTask(null, "Vielä")
        a.store.flush()
        assertFalse(Files.exists(a.root))
        assertNull(a.store.problem)
    }

    @Test
    fun damagedFiles() {
        val a = Device("a")
        val b = Device("b")
        a.store.addTask(null, "Tärkeä")
        a.store.flush()
        time += 24L * 3600 * 1000
        a.store.addTask(null, "Tänään lisätty")
        a.store.flush()
        a.store.close()
        Files.write(a.state.resolve("tehtavat.json"), "{\"tehtavat\":1,\"tiedot\":[".toByteArray())
        a.usable = false
        assertEquals(listOf("Tärkeä"), a.restart().board.lists[0].tasks.map { it.text }) // from yesterday's copy
        a.usable = true
        a.store.refresh()
        assertEquals(setOf("Tärkeä", "Tänään lisätty"), a.texts().toSet()) // the rest from the shared folder

        // Files that are not ours, or are broken, change nothing.
        val folder = Files.createDirectories(b.store.folder)
        Files.write(folder.resolve("jotain.json"), "[1,2]".toByteArray())
        Files.write(folder.resolve("rikki.json"), ByteArray(100))
        Files.write(folder.resolve("outo.json"), """{"tehtavat":1,"tiedot":[{"id":"x"},5,{"id":"y","laji":"task","kentat":{"text":"z","done":[1]}},{"id":"l","laji":"uusi laji","kentat":{"a":["b",5]}}]}""".toByteArray())
        b.store.refresh()
        b.store.addTask(null, "Toimii")
        b.store.flush()
        assertEquals(listOf("Toimii"), b.texts())
        assertTrue("uusi laji" in b.files().filter { it.matches(Regex("[0-9a-f]{8}.json")) }.joinToString { String(Files.readAllBytes(folder.resolve(it))) }) // kept for a newer version
    }

    @Test
    fun copiesMadeByTheSyncAreTakenInAndRemoved() {
        val a = Device("a")
        a.store.addTask(null, "Yksi")
        a.store.flush()
        val own = a.files().single()
        val old = Files.readAllBytes(a.store.folder.resolve(own))
        a.store.addTask(null, "Kaksi")
        a.store.flush()
        // An older version took the place of this device's file, and the newer became a copy.
        val copy = Names.conflictPath(own, time, "puhelin")
        Files.move(a.store.folder.resolve(own), a.store.folder.resolve(copy))
        Files.write(a.store.folder.resolve(own), old)
        a.store.refresh()
        a.store.flush()
        assertEquals(listOf(own), a.files())
        assertTrue("Kaksi" in String(Files.readAllBytes(a.store.folder.resolve(own))))
        assertEquals(listOf("Kaksi", "Yksi"), a.texts())
    }

    @Test
    fun theOldAppsFile() {
        val file = """
            {"version":4,"settings":{"theme":"dark"},"workspaces":[{"id":"ws-default","name":"Koti"},{"id":"w2","name":"Työ"}],
             "tags":[{"id":"t1","name":"kiire","color":"#f43f5e"}],
             "lists":[
              {"id":"l1","name":"Arki","type":"tasks","color":"#22c55e","workspaceId":"ws-default","groupByTag":true,"tasks":[
                {"id":"a","text":"Maito\nja leipä","done":false,"due":"2026-12-24","time":"09:30","repeat":"weekly","pinned":true,"tags":["t1"],"created":1700000000000},
                {"id":"b","text":"Vanha","done":true,"doneAt":1700000000001,"due":null,"time":null}]},
              {"id":"l2","name":"Projekti","color":"#4f7cff","workspaceId":"w2","tasks":[]},
              {"id":"m1","name":"Muistio","type":"note","workspaceId":"ws-default","note":"Eka rivi<div><b>Toka</b> &amp; loput</div><div><br></div><div>Neljäs <i>rivi</i></div>","tasks":[]},
              {"id":"m2","name":"","type":"note","note":"<div><br></div>","tasks":[]}]}
        """.trimIndent()
        val found = OldTasks.read(file.toByteArray())!!
        assertEquals(1, found.notes.size)
        found.notes[0].let {
            assertEquals("Muistio", it.title)
            assertEquals("Eka rivi\nToka & loput\n\nNeljäs rivi", it.text.text)
            assertEquals(RichText.BOLD, it.text.styleAt(it.text.text.indexOf("Toka")))
            assertEquals(0, it.text.styleAt(it.text.text.indexOf("&")))
            assertEquals(RichText.ITALIC, it.text.styleAt(it.text.length - 1))
        }
        assertEquals("a\nb\n\nc", OldTasks.fromHtml("a<br>b<br><br>c<br>").text)
        assertEquals("a\nb", OldTasks.fromHtml("<div>a<br></div><div>b</div>").text)
        val c = Device("c")
        val notes = NotesStore(c.root)
        assertEquals("Tuotu 2 listaa, 2 tehtävää ja 1 muistiinpano.", OldTasks.take(file.toByteArray(), c.store, notes))
        assertEquals("Muistio", notes.list().single().title)
        notes.open(notes.list().single().id)!!.let { session -> assertTrue("**Toka** & loput" in session.content.body, session.content.body) }
        notes.delete(notes.list().single().id)
        assertEquals("Kaikki tiedot olivat jo täällä.", OldTasks.take(file.toByteArray(), c.store, notes))
        assertEquals(0, notes.list().size)
        assertTrue(OldTasks.take("{}".toByteArray(), c.store, notes).startsWith("Tiedosto ei ole"))

        val a = Device("a")
        a.store.addTask(null, "Oma")
        assertEquals(2 to 2, a.store.take(found))
        a.store.board.let { board ->
            assertEquals(listOf("Koti", "Työ"), board.views.map { it.name })
            assertEquals(listOf("Tehtävät", "Arki"), board.listsOf("ws-default").map { it.name })
            val task = board.task("a")!!
            assertEquals("Maito\nja leipä", task.text)
            assertEquals(Repeat.WEEKLY, task.repeat)
            assertEquals(LocalTime.of(9, 30), task.time)
            assertEquals("kiire", board.tagsOf(task).single().name)
            assertEquals(0x22C55E, board.list("l1")!!.color)
            assertEquals(listOf("a", "b"), board.list("l1")!!.tasks.map { it.id })
        }
        a.store.deleteTask("b")
        assertEquals(0 to 0, a.store.take(found)) // again: nothing twice, and the deleted one stays deleted
        assertNull(a.store.board.task("b"))
        assertNull(OldTasks.read("{}".toByteArray()))
        assertNull(OldTasks.read("moi".toByteArray()))
        assertNull(OldTasks.read(Files.readAllBytes(a.store.run { flush(); folder.resolve(a.files().single()) })))
    }

    @Test
    fun remindersComeOnce() {
        var now = LocalDateTime.of(2026, 12, 22, 12, 0)
        val store = Device("a").store
        store.addTask(null, "Soita @tänään 12:30")
        store.addTask(null, "Eilinen")!!.let { store.schedule(it.id, LocalDate.of(2026, 12, 21), LocalTime.of(20, 0), null) }
        store.addTask(null, "Aamulla")!!.let { store.schedule(it.id, LocalDate.of(2026, 12, 22), LocalTime.of(8, 0), null) }
        val file = base.resolve("muistutettu")
        var reminders = Reminders(file) { now }
        assertEquals(listOf("Aamulla"), reminders.take(store.board).map { it.text }) // yesterday's is too old to tell
        assertEquals(LocalDateTime.of(2026, 12, 22, 12, 30), reminders.next(store.board))
        assertEquals(0, reminders.take(store.board).size)
        now = now.plusMinutes(30)
        reminders = Reminders(file) { now }
        assertEquals(listOf("Tehtävät, tänään klo 12.30"), reminders.take(store.board).map { it.detail })
        assertEquals(0, reminders.take(store.board).size)
        assertNull(reminders.next(store.board))
        // Moved to a later time: told again then.
        val task = store.board.lists[0].tasks.first { it.text == "Soita" }
        store.schedule(task.id, task.due, LocalTime.of(13, 0), null)
        assertEquals(LocalDateTime.of(2026, 12, 22, 13, 0), reminders.next(store.board))
        store.toggleDone(task.id)
        assertNull(reminders.next(store.board))
    }

    /** Two devices do whatever they like, sync now and then, are restarted, and must end up the same with nothing lost. */
    @Test
    fun randomChangesEndUpTheSame() {
        val seeds = System.getenv("MYFOLDER_SEEDS")?.toIntOrNull() ?: 25
        for (seed in 0 until seeds) {
            val random = kotlin.random.Random(seed)
            val devices = listOf(Device("a$seed"), Device("b$seed"))
            val added = HashSet<String>()
            repeat(120) { step ->
                val device = devices[random.nextInt(2)]
                val store = device.store
                time += random.nextLong(3) * 1000
                val tasks = store.board.lists.flatMap { it.tasks }
                val task = tasks.randomOrNull(random)
                val list = store.board.lists.randomOrNull(random)
                when (random.nextInt(18)) {
                    0, 1, 2, 3 -> store.addTask(list?.id, "$seed-$step${if (random.nextInt(4) == 0) " @päivittäin" else ""}")?.let { added += it.text }
                    4 -> store.addList(store.board.views.random(random).id, "L$step")
                    5 -> if (random.nextInt(4) == 0 && list != null) store.deleteList(list.id)
                    6 -> task?.let { store.toggleDone(it.id) }
                    7 -> task?.let { store.togglePin(it.id) }
                    8 -> if (task != null && list != null) store.moveTask(task.id, list.id, list.tasks.randomOrNull(random)?.id)
                    9 -> task?.let { store.schedule(it.id, LocalDate.of(2027, 1, 1 + random.nextInt(28)), null, null) }
                    10 -> if (list != null) store.moveList(list.id, store.board.lists.randomOrNull(random)?.id)
                    11 -> store.addTag("T$step")
                    12 -> if (random.nextInt(3) == 0) task?.let { store.deleteTask(it.id) }
                    13 -> store.undo()
                    14 -> devices.let { (x, y) -> sync(x, y) }
                    15 -> device.restart()
                    16 -> devices[0].sendTo(devices[1])
                    17 -> if (random.nextInt(5) == 0) store.addView()
                }
            }
            sync(devices[0], devices[1])
            assertEquals(shown(devices[0].store), shown(devices[1].store), "seed $seed")
            val stable = devices.sumOf { it.written }
            repeat(2) { sync(devices[0], devices[1]) }
            assertEquals(stable, devices.sumOf { it.written }, "seed $seed writes on and on")
            // Every task is in a list that is shown.
            val board = devices[0].store.board
            assertEquals(board.lists.map { it.id }.toSet(), board.views.flatMap { board.listsOf(it.id) }.map { it.id }.toSet())
            // Whatever was added is there, or can be brought back.
            for (store in devices.map { it.store }) {
                for (group in store.deleted()) store.restore(group)
                assertEquals(emptySet(), added - store.board.lists.flatMap { it.tasks }.map { it.text }.toSet(), "seed $seed")
            }
            devices.forEach { it.store.close() }
            stores.clear()
        }
    }
}
