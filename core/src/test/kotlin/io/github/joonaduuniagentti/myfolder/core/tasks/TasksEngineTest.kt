package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Rig
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tasks through two real engines while connections break, data is lost and folders are emptied. */
class TasksEngineTest {
    private class Side(val node: Rig.Node, val writes: AtomicInteger, val skew: Long) {
        var store = open()
        fun open(): TasksStore {
            // As in Node: the engine's events reach the store by polling here, as the rig has its own listener.
            return TasksStore(node.root, node.state.resolve("tasks"), { node.engine.isFolderReady() }, { writes.incrementAndGet(); node.engine.requestScan() }, clock = { System.currentTimeMillis() + skew })
        }
    }

    private fun shown(store: TasksStore) = store.board.lists.joinToString("\n") { l -> "${l.id} ${l.name}: " + l.tasks.joinToString { "${it.id} ${it.text} ${it.done}" } }

    @Test
    fun brokenConnectionsLostDataAndEmptiedFolders() {
        val seeds = System.getenv("MYFOLDER_SEEDS")?.toIntOrNull()?.div(20) ?: 4
        for (seed in 0 until seeds) {
            val random = Random(seed)
            Rig(windowsNamesOnA = true).use { rig ->
                rig.waitUntil("the folders") { rig.a.engine.isFolderReady() && rig.b.engine.isFolderReady() }
                val writes = AtomicInteger()
                val sides = listOf(Side(rig.a, writes, 0), Side(rig.b, writes, random.nextLong(-3, 4) * 3600_000))
                val added = HashSet<String>()
                var connected = false
                repeat(60) { step ->
                    val side = sides[random.nextInt(2)]
                    val store = side.store
                    val task = store.board.lists.flatMap { it.tasks }.randomOrNull(random)
                    val what = random.nextInt(16)
                    when (what) {
                        0, 1, 2, 3 -> store.addTask(store.board.lists.randomOrNull(random)?.id, "$seed-$step")?.let { added += it.text }
                        4, 5 -> task?.let { store.toggleDone(it.id) }
                        6 -> store.undo()
                        7 -> store.addList(Board.DEFAULT_VIEW, "L$step")
                        8, 9 -> sides.forEach { it.store.refresh() }
                        10 -> if (connected) { rig.disconnect(); connected = false }
                        11, 12 -> if (!connected) { rig.connect(); connected = true }
                        13 -> if (random.nextInt(4) == 0) { // the app's own data is cleared, or the app is installed again
                            store.refresh() // the hidden folder may have been emptied: both copies gone at once would be a real loss
                            store.flush()
                            store.close()
                            if (connected) { rig.disconnect(); connected = false }
                            side.node.restart(loseIndex = true)
                            rig.waitUntil("the folder again") { side.node.engine.isFolderReady() }
                            side.store = side.open()
                            side.store.refresh()
                            side.store.addTask(null, "$seed-$step")?.let { added += it.text } // writes the new device's own file
                            side.store.flush()
                        }
                        14 -> if (random.nextInt(4) == 0) FileOps.deleteTree(store.folder)
                        15 -> Thread.sleep(random.nextLong(60))
                    }
                }
                if (!connected) rig.connect()
                rig.waitUntil("the same on both, seed $seed", 20_000) {
                    sides.forEach { it.store.refresh() }
                    sides.forEach { it.store.flush() }
                    shown(sides[0].store) == shown(sides[1].store)
                }
                rig.settle()
                sides.forEach { it.store.refresh(); it.store.flush() }
                rig.settle()
                val before = writes.get()
                repeat(5) {
                    sides.forEach { it.store.refresh(); it.store.flush() }
                    rig.settle()
                }
                assertEquals(before, writes.get(), "seed $seed writes on and on")
                val copies = FileOps.list(sides[0].store.folder).map { it.fileName.toString() }.filter { "ristiriita" in it }
                assertTrue(copies.isEmpty(), "seed $seed left $copies")
                val there = sides[0].store.run { deleted().forEach { restore(it) }; board.lists.flatMap { it.tasks }.map { it.text }.toSet() }
                assertEquals(emptySet(), added - there, "seed $seed lost")
                sides.forEach { it.store.close() }
            }
        }
    }

    /** Windows' virus scanner holds the new file for a moment, exactly when it is put in its place. Then the app is closed. */
    @Test
    fun aSaveThatFailedOnceIsTriedAgainBeforeTheAppEnds() {
        val base = Files.createTempDirectory("myfolder-tasks")
        try {
            val root = Files.createDirectories(base.resolve("shared"))
            val state = base.resolve("state")
            var store = TasksStore(root, state)
            store.addTask(null, "Yksi")
            store.flush()
            val obstacle = Files.createDirectory(state.resolve("tehtavat.json.new")) // the write fails with an IOException
            store.addTask(null, "Kaksi")
            store.flush()
            assertTrue(store.isUnsaved)
            Files.delete(obstacle) // over in a moment
            store.close() // the app is quit, or Windows is shut down
            store = TasksStore(root, state)
            store.refresh()
            val texts = store.board.lists.flatMap { it.tasks }.map { it.text }
            store.close()
            assertEquals(listOf("Kaksi", "Yksi"), texts)
        } finally {
            FileOps.deleteTree(base)
        }
    }

    /** The same while the app goes on: nobody has to do anything for the change to be stored. */
    @Test
    fun aSaveThatFailedIsTriedAgainByItself() {
        val base = Files.createTempDirectory("myfolder-tasks")
        try {
            val state = Files.createDirectories(base.resolve("state"))
            val store = TasksStore(Files.createDirectories(base.resolve("shared")), state)
            val obstacle = Files.createDirectory(state.resolve("tehtavat.json.new"))
            store.addTask(null, "Yksi")
            store.flush()
            assertTrue(store.isUnsaved)
            val deadline = System.currentTimeMillis() + 20_000
            while (store.problem == null && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue(store.problem != null, "the user is told when it goes on")
            Files.delete(obstacle)
            while (store.isUnsaved && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals(null, store.problem)
            assertTrue("Yksi" in String(Files.readAllBytes(state.resolve("tehtavat.json"))))
            store.close()
        } finally {
            FileOps.deleteTree(base)
        }
    }

    /** The daily copy is extra safety: that it cannot be made must not stop the tasks from being stored. */
    @Test
    fun tasksAreStoredAlsoWhenTheBackupCannotBeMade() {
        val base = Files.createTempDirectory("myfolder-tasks")
        try {
            val root = Files.createDirectories(base.resolve("shared"))
            val state = Files.createDirectories(base.resolve("state"))
            Files.write(state.resolve("varmuuskopiot"), byteArrayOf(1))
            val store = TasksStore(root, state)
            store.addTask(null, "Yksi")
            store.flush()
            store.addTask(null, "Kaksi")
            store.flush()
            val unsaved = store.isUnsaved
            store.close()
            assertEquals(false, unsaved)
        } finally {
            FileOps.deleteTree(base)
        }
    }
}
