package io.github.joonaduuniagentti.myfolder.desktop

import io.github.joonaduuniagentti.myfolder.core.notes.NoteContent
import io.github.joonaduuniagentti.myfolder.core.CoreInfo
import io.github.joonaduuniagentti.myfolder.core.app.ComputerNode
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.app.NodeConfig
import io.github.joonaduuniagentti.myfolder.core.app.PhoneNode
import java.nio.file.Files
import java.nio.file.Path

/**
 * Checks the installed app from the inside: `MyFolder.exe --self-test result.txt`.
 * A phone and a computer node are started in temporary folders, paired over an
 * encrypted loopback connection, and a file is synced each way. This proves that
 * the packaged Java runtime has everything the app needs (notably the elliptic
 * curve cryptography), which unit tests on a full JDK cannot show.
 */
object SelfTest {
    fun run(resultFile: Path?): Int {
        val result = try {
            check()
            Autostart.selfCheck()?.let { throw IllegalStateException(it) }
            SendHook.selfCheck()?.let { throw IllegalStateException(it) }
            "OK version ${CoreInfo.version}"
        } catch (e: Throwable) {
            "FAILED: $e\n" + e.stackTrace.take(12).joinToString("\n") { "  at $it" }
        }
        println(result)
        if (resultFile != null) Files.write(resultFile, result.toByteArray())
        return if (result.startsWith("OK")) 0 else 1
    }

    private fun check() {
        val base = Files.createTempDirectory("myfolder-selftest")
        val phone = PhoneNode(
            NodeConfig(base.resolve("phone/shared"), base.resolve("phone/state"), "Self-test phone", "puhelin", port = 0),
        )
        phone.start()
        val computer = ComputerNode(
            NodeConfig(base.resolve("computer/shared"), base.resolve("computer/state"), "Self-test computer", "tietokone", port = phone.localPort),
            candidates = { listOf("127.0.0.1") },
            minRetryMs = 100,
            maxRetryMs = 500,
        )
        try {
            computer.start()
            phone.beginPairing(computer.beginPairing())
            waitFor("pairing") { phone.linkState == LinkState.CONNECTED && computer.linkState == LinkState.CONNECTED }

            Files.write(base.resolve("phone/shared/from-phone.txt"), "phone".toByteArray())
            Files.write(base.resolve("computer/shared/from-computer.txt"), "computer".toByteArray())
            phone.engine.requestScan()
            computer.engine.requestScan()
            waitFor("files to sync") {
                Files.exists(base.resolve("computer/shared/from-phone.txt")) &&
                    Files.exists(base.resolve("phone/shared/from-computer.txt"))
            }
            check(String(Files.readAllBytes(base.resolve("computer/shared/from-phone.txt"))) == "phone") { "wrong content" }

            // A note written on one side, locked with a password and opened on the other.
            val note = phone.notes.newNote()
            note.sync(NoteContent("Testi", "- [ ] muistiinpano"))
            waitFor("the note on the computer") { computer.notes.list().any { it.title == "Testi" && it.tasks == 1 } }
            note.lock("salasana")
            waitFor("the locked note on the computer") { computer.notes.list().any { it.title == "Testi" && it.locked } }
            val opened = checkNotNull(computer.notes.open(checkNotNull(note.id))) { "the note does not open" }
            check(!opened.unlock("väärä") && opened.unlock("salasana") && opened.content.body == "- [ ] muistiinpano") { "the locked note does not open" }
            if (System.getProperty("os.name").startsWith("Windows")) {
                check(Files.getAttribute(computer.notes.folder, "dos:hidden") == true) { "the folder of the notes is not hidden" }
            }
            checkNotNull(faces) { "the typefaces are missing" }

            // A task written on one side and finished on the other.
            val task = checkNotNull(phone.tasks.addTask(null, "Testitehtävä @huomenna 9:00")) { "the task was not added" }
            waitFor("the task on the computer") { computer.tasks.board.task(task.id)?.time != null }
            computer.tasks.toggleDone(task.id)
            waitFor("the finished task on the phone") { phone.tasks.board.task(task.id)?.done == true }
            if (System.getProperty("os.name").startsWith("Windows")) {
                check(Files.getAttribute(phone.tasks.folder, "dos:hidden") == true) { "the folder of the tasks is not hidden" }
                checkHotkeys()
            }

            // A single file sent each way, outside the shared folders.
            val document = base.resolve("document.bin")
            Files.write(document, ByteArray(2_000_000) { (it % 200).toByte() })
            checkNotNull(computer.courier.queueFile(document)) { "the file was not queued" }
            phone.courier.queueStream("note.txt", 0, "from the phone".toByteArray().inputStream())
            waitFor("sent files to arrive") {
                computer.courier.status().outgoing.isEmpty() && phone.courier.status().outgoing.isEmpty() &&
                    Files.exists(base.resolve("phone/received/document.bin")) && Files.exists(base.resolve("computer/received/note.txt"))
            }
            check(Files.readAllBytes(base.resolve("phone/received/document.bin")).contentEquals(Files.readAllBytes(document))) { "wrong sent content" }
        } finally {
            computer.close()
            phone.close()
            base.toFile().deleteRecursively()
        }
    }

    /** Windows gives a shortcut to the first that asks for it, and only to it. */
    private fun checkHotkeys() {
        val keys = checkNotNull(KeyCombination.of("Ctrl+Alt+Shift+F11")) { "a shortcut is not understood" }
        val first = GlobalKeys { }
        check(first.set(1, keys)) { "Windows does not give the shortcut" }
        check(!GlobalKeys { }.set(1, keys)) { "the shortcut was given twice" }
        check(first.set(1, null))
        val again = GlobalKeys { }
        check(again.set(1, keys)) { "the shortcut was not freed" }
        again.set(1, null)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw IllegalStateException("timed out waiting for $what")
    }
}
