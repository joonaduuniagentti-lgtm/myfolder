package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.Rig
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tasks through the real sync engine. */
class TasksSyncTest {
    private fun Rig.Node.tasks() = TasksStore(root, state.resolve("tasks"), usable = { engine.isFolderReady() }, written = { engine.requestScan() })

    private fun TasksStore.texts() = board.lists.flatMap { it.tasks }.map { "${it.text} ${it.done}" }

    private fun Rig.same(a: TasksStore, b: TasksStore, what: String) = waitUntil(what) {
        a.refresh()
        b.refresh()
        a.texts() == b.texts() && a.texts().isNotEmpty()
    }

    @Test
    fun tasksGoBothWays() {
        Rig(windowsNamesOnA = true).use { rig ->
            rig.waitUntil("the folders") { rig.a.engine.isFolderReady() && rig.b.engine.isFolderReady() }
            val a = rig.a.tasks()
            val b = rig.b.tasks()
            // Both begin before they have ever met.
            a.addTask(null, "Koneelta")
            b.addTask(null, "Puhelimesta")
            rig.connect()
            rig.same(a, b, "the first tasks on both")
            assertEquals(1, a.board.lists.size)
            val id = b.board.lists[0].tasks.first { it.text == "Koneelta" }.id
            b.toggleDone(id)
            rig.same(a, b, "the finishing on both")
            assertTrue(a.board.task(id)!!.done)
            rig.settle()
            // One file from each device, nothing in the trash, no copies.
            assertEquals(2, FileOps.list(a.folder).size)
            assertEquals(2, FileOps.list(b.folder).size)
            assertEquals(0, rig.a.trash().size + rig.b.trash().size)
            assertEquals(0, rig.a.engine.conflicts().size)
            a.close()
            b.close()
        }
    }

    /** The app's data is lost on one device: its tasks come back from the other, and both go on. */
    @Test
    fun aDeviceStartsAgainFromNothing() {
        Rig().use { rig ->
            rig.waitUntil("the folders") { rig.a.engine.isFolderReady() && rig.b.engine.isFolderReady() }
            val a = rig.a.tasks()
            var b = rig.b.tasks()
            repeat(5) { a.addTask(null, "a$it") }
            repeat(5) { b.addTask(null, "b$it") }
            rig.connect()
            rig.same(a, b, "all on both")
            assertEquals(10, a.texts().size)
            rig.settle()
            b.close()
            rig.disconnect()
            rig.b.restart(loseIndex = true)
            a.addTask(null, "sillä välin")
            a.flush()
            b = rig.b.tasks()
            rig.connect()
            rig.same(a, b, "all on both again")
            assertEquals(11, b.texts().size)
            b.addTask(null, "uusi")
            rig.same(a, b, "the new one on both")
            rig.settle()
            a.close()
            b.close()
        }
    }

    /** Ticking and adding on both devices all the time while the files travel. */
    @Test
    fun busyOnBothSides() {
        Rig().use { rig ->
            rig.waitUntil("the folders") { rig.a.engine.isFolderReady() && rig.b.engine.isFolderReady() }
            rig.connect()
            val stores = listOf(rig.a.tasks(), rig.b.tasks())
            stores[0].addTask(null, "ensimmäinen")
            rig.same(stores[0], stores[1], "the first one")
            val threads = stores.mapIndexed { index, store ->
                Thread {
                    val random = Random(index)
                    repeat(60) { step ->
                        store.addTask(null, "$index-$step")
                        store.board.lists[0].tasks.random(random).let { store.toggleDone(it.id) }
                        if (step % 5 == 0) store.refresh()
                        Thread.sleep(random.nextLong(40))
                    }
                }.also { it.start() }
            }
            threads.forEach { it.join() }
            rig.same(stores[0], stores[1], "the same on both")
            assertEquals(121, stores[0].texts().size)
            rig.settle()
            assertEquals(2, FileOps.list(stores[0].folder).size)
            assertEquals(0, rig.a.trash().size + rig.b.trash().size)
            stores.forEach { it.close() }
        }
    }
}
