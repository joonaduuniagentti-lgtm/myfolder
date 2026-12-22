package io.github.joonaduuniagentti.myfolder.core.sync

import java.nio.file.Files
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The random test of the engine, for the notes folder, whose replaced versions do not go to the trash. */
class RandomNotesTest {
    @Test
    fun notes() {
        val lost = ArrayList<String>()
        val (from, to) = (System.getenv("MYFOLDER_SEEDS") ?: "1:6").split(":").map { it.toLong() }
        for (seed in from..to) try { run(seed) } catch (e: Throwable) { lost += "seed $seed: ${e.message?.take(300)}" }
        assertTrue(lost.isEmpty(), lost.joinToString("\n"))
    }

    private fun run(seed: Long) {
        val random = Random(seed)
        Rig().use { rig ->
            val lastWrite = mapOf(rig.a to HashMap<String, String?>(), rig.b to HashMap())
            val destroyed = HashSet<String>()
            var counter = 0
            rig.connect()
            for (step in 1..120) {
                val node = if (random.nextBoolean()) rig.a else rig.b
                val path = ".muistiinpanot/n${random.nextInt(2)}.md"
                try {
                    when (random.nextInt(8)) {
                        in 0..5 -> {
                            val content = "seed $seed content ${++counter} " + "x".repeat(random.nextInt(50))
                            // as NotesStore does: a temporary file moved over the note
                            val temp = node.file("$path.part")
                            Files.createDirectories(temp.parent)
                            Files.write(temp, content.toByteArray())
                            Files.setLastModifiedTime(temp, java.nio.file.attribute.FileTime.fromMillis(rig.tick()))
                            // and never in the middle of the sync putting a file there
                            node.engine.undisturbed {
                                node.read(path)?.let { destroyed += it }
                                FileOps.moveInto(temp, node.file(path))
                            }
                            lastWrite.getValue(node)[path] = content
                        }
                        6 -> if (rig.connected) rig.disconnect() else rig.connect()
                        else -> { rig.a.engine.requestScan(); rig.b.engine.requestScan() }
                    }
                } catch (_: java.io.IOException) {}
                if (random.nextInt(2) == 0) node.engine.requestScan()
                if (random.nextInt(3) == 0) Thread.sleep(random.nextInt(25).toLong())
            }
            if (!rig.connected) rig.connect()
            rig.settle(40_000)
            assertEquals(rig.a.tree(), rig.b.tree())
            val left = HashSet<String>(rig.a.tree().values) + rig.a.trash() + rig.b.trash()
            for ((node, writes) in lastWrite) for ((p, c) in writes)
                assertTrue(c!! in left || c in destroyed, "last written to ${node.name}:$p was lost (${c.take(30)})")
        }
    }
}
