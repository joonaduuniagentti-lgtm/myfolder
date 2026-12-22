package io.github.joonaduuniagentti.myfolder.core.sync

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Random sequences of file operations on both devices, with random
 * disconnections, checked against the two promises of the engine:
 *
 * 1. Convergence: once both sides are idle, the folders are identical.
 * 2. Nothing is lost: for each device and path, the content that device's
 *    user wrote last still exists somewhere, in the folders or in a trash,
 *    unless a user later overwrote or deleted that very content themselves.
 */
class RandomSyncTest {
    private val dirs = listOf("", "", "docs/", "docs/sub/", "photos/")
    private val names = listOf("a.txt", "b.txt", "c.jpg", "d.bin", "e")

    @Test
    fun randomOperationsConverge() {
        for (seed in 1L..12L) runSeed(seed, steps = 40)
    }

    @Test
    fun longRandomRun() {
        runSeed(seed = 2026, steps = 150)
    }

    /**
     * Stress run for hunting rare timing bugs. Does nothing unless MYFOLDER_STRESS is set,
     * for example MYFOLDER_STRESS=100:160:120 for seeds 100..160 with 120 steps each.
     */
    @Test
    fun stressRun() {
        val spec = System.getenv("MYFOLDER_STRESS") ?: return
        val (from, to, steps) = spec.split(":").map { it.toLong() }
        for (seed in from..to) runSeed(seed, steps.toInt())
    }

    private fun runSeed(seed: Long, steps: Int) {
        val random = Random(seed)
        Rig().use { rig ->
            // Last thing each device's user did to each path: the content written, or null for a deletion.
            val lastWrite = mapOf(rig.a to HashMap<String, String?>(), rig.b to HashMap())
            var counter = 0
            val log = ArrayList<String>()
            // Contents a user knowingly replaced or removed: not the engine's doing.
            val destroyedByUser = HashSet<String>()
            try {
                rig.connect()
                for (step in 1..steps) {
                    val node = if (random.nextBoolean()) rig.a else rig.b
                    val mine = lastWrite.getValue(node)
                    val existing = node.tree().filterValues { it != "<dir>" }.keys.toList()
                    val choice = random.nextInt(10)
                    log += "step $step ${node.name} op $choice connected=${rig.connected} files=$existing"
                    try {
                        when (choice) {
                            0, 1, 2 -> { // create or overwrite
                                val path = dirs[random.nextInt(dirs.size)] + names[random.nextInt(names.size)]
                                if (!node.exists(path) || java.nio.file.Files.isRegularFile(node.file(path))) {
                                    val content = "seed $seed content ${++counter} " + "x".repeat(random.nextInt(50))
                                    node.read(path)?.let { destroyedByUser += it }
                                    node.write(path, content)
                                    mine[path] = content
                                    log += "  write $path = ${content.take(24)}"
                                }
                            }
                            3, 4 -> if (existing.isNotEmpty()) { // edit
                                val path = existing[random.nextInt(existing.size)]
                                val content = "seed $seed edit ${++counter} " + "y".repeat(random.nextInt(50))
                                node.read(path)?.let { destroyedByUser += it }
                                node.write(path, content)
                                mine[path] = content
                                log += "  edit $path = ${content.take(24)}"
                            }
                            5 -> if (existing.isNotEmpty()) { // delete
                                val path = existing[random.nextInt(existing.size)]
                                node.read(path)?.let { destroyedByUser += it }
                                node.delete(path)
                                mine[path] = null
                                log += "  delete $path"
                            }
                            6 -> if (existing.isNotEmpty()) { // rename or move
                                val from = existing[random.nextInt(existing.size)]
                                val to = dirs[random.nextInt(dirs.size)] + "moved-${++counter}-" + names[random.nextInt(names.size)]
                                val content = node.read(from)
                                node.move(from, to)
                                mine[from] = null
                                mine[to] = content
                                log += "  move $from -> $to (${content?.take(24)})"
                            }
                            7 -> { // delete a whole directory
                                val dir = listOf("docs", "docs/sub", "photos")[random.nextInt(3)]
                                if (node.exists(dir)) {
                                    for (path in existing.filter { it.startsWith("$dir/") }) mine[path] = null
                                    for ((path, content) in node.tree()) {
                                        if (path.startsWith("$dir/") && content != "<dir>") destroyedByUser += content
                                    }
                                    node.delete(dir)
                                    log += "  rmdir $dir"
                                }
                            }
                            8 -> if (rig.connected) rig.disconnect() else rig.connect()
                            9 -> {
                                rig.a.engine.requestScan()
                                rig.b.engine.requestScan()
                            }
                        }
                    } catch (e: java.io.IOException) {
                        // The engine moved the file between listing and use, as can happen to a real user. Skip the step.
                        log += "  skipped: $e"
                    }
                    if (random.nextInt(3) == 0) node.engine.requestScan()
                    if (random.nextInt(4) == 0) Thread.sleep(random.nextInt(30).toLong())
                }
                if (!rig.connected) rig.connect()
                rig.settle(40_000)

                val tree = rig.a.tree()
                assertEquals(tree, rig.b.tree(), "seed $seed: folders differ")
                val surviving = HashSet<String>()
                surviving += tree.values
                surviving += rig.a.trash()
                surviving += rig.b.trash()
                for ((node, writes) in lastWrite) {
                    for ((path, content) in writes) {
                        if (content == null) continue
                        assertTrue(
                            content in surviving || content in destroyedByUser,
                            "seed $seed: content last written to ${node.name}:$path was lost (\"${content.take(40)}\")",
                        )
                    }
                }
            } catch (e: Throwable) {
                if (System.getenv("MYFOLDER_TEST_LOG") != null) {
                    log.forEach(::println)
                    println("A tree: ${rig.a.tree()}\nB tree: ${rig.b.tree()}")
                    println("A trash: ${rig.a.trash()}\nB trash: ${rig.b.trash()}")
                }
                throw AssertionError("seed $seed failed: ${e.message}", e)
            }
        }
    }
}
