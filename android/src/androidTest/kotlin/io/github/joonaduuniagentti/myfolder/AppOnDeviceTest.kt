package io.github.joonaduuniagentti.myfolder

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.joonaduuniagentti.myfolder.core.app.ComputerNode
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.app.NodeConfig
import io.github.joonaduuniagentti.myfolder.core.notes.NoteContent
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.Courier
import io.github.joonaduuniagentti.myfolder.core.send.DestinationResult
import io.github.joonaduuniagentti.myfolder.core.sync.FileOps
import io.github.joonaduuniagentti.myfolder.core.sync.ProblemKind
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import io.github.joonaduuniagentti.myfolder.ui.Tab
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * The real app on a real Android system, synced with a "computer" that runs in the same
 * process and connects over the loopback network. Everything the phone side does is the
 * app's own code: its node, its foreground service, its folder watcher, its share target,
 * on the phone's shared storage. The steps run in name order and build on each other.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AppOnDeviceTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()

    /**
     * For the steps that press buttons on the app's own screens. With this version of the rule the
     * screens are drawn in the main thread only, as in the real app. The older one could go on
     * drawing in the background thread that had just read a list, and that ended the test.
     */
    @get:Rule
    val screen = createEmptyComposeRule()

    private fun waitForText(text: String, seconds: Int = 20) = waitForNode(text, substring = false, seconds = seconds)

    /** Waits for a text that only has to contain [part]. */
    private fun waitForTextWith(part: String, seconds: Int = 20) = waitForNode(part, substring = true, seconds = seconds)

    /** Waits until the screen shows [text]. On a timeout it reports what the screen showed and the app's own state. */
    private fun waitForNode(text: String, substring: Boolean, seconds: Int) {
        val seen = LinkedHashSet<String>()
        try {
            screen.waitUntil(seconds * 1000L) {
                NodeHolder.node?.engine?.status()?.let { seen += Texts.sync(it) }
                screen.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val engine = NodeHolder.node?.engine
            val onScreen = try {
                screen.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().joinToString(" || ") { root ->
                    val texts = ArrayList<String>()
                    fun collect(node: androidx.compose.ui.semantics.SemanticsNode) {
                        node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.forEach { texts += it.text.take(60) }
                        node.children.forEach { collect(it) }
                    }
                    collect(root)
                    texts.take(40).joinToString(" | ")
                }
            } catch (failure: Throwable) {
                "could not be read: $failure"
            }
            // Where the app's own threads are right now, in case reading the state is stuck somewhere.
            val threads = Thread.getAllStackTraces().filter { (_, stack) ->
                stack.any { it.className.startsWith("io.github.joonaduuniagentti.myfolder") && !it.className.contains("AppOnDeviceTest") }
            }.entries.joinToString("\n") { (thread, stack) ->
                "  [${thread.name} ${thread.state}] " + stack.take(14).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            }
            val screenOn = app.getSystemService(android.os.PowerManager::class.java).isInteractive
            throw AssertionError(
                "the screen never showed \"$text\" in $seconds s\n" +
                    "device screen on: $screenOn\n" +
                    "on screen: $onScreen\n" +
                    "threads:\n$threads\n" +
                    "status texts meanwhile: $seen\n" +
                    "phone: ${engine?.status()} problems=${engine?.problems()} held=${engine?.massDeletion()} error=${NodeHolder.error}\n" +
                    "computer: ${computer?.engine?.status()} problems=${computer?.engine?.problems()}",
            )
        }
    }

    private val phoneFolder: File get() = NodeHolder.sharedFolder()

    companion object {
        private var computer: ComputerNode? = null
        private lateinit var pcBase: Path
        private val pcFolder: Path get() = pcBase.resolve("Jakokansio")

        @AfterClass
        @JvmStatic
        fun tearDown() {
            computer?.close()
        }

        private fun newComputer(): ComputerNode = ComputerNode(
            NodeConfig(
                sharedFolder = pcFolder,
                stateDir = pcBase.resolve("state"),
                deviceName = "Testikone",
                deviceLabel = "tietokone",
            ),
            candidates = { listOf("127.0.0.1") },
            minRetryMs = 500,
            maxRetryMs = 3_000,
        )
    }

    /** Opens the app at the place where the step looks for something. */
    private fun openApp(tab: Tab): ActivityScenario<MainActivity> {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            AppUi.nav.closeNote()
            AppUi.nav.show(tab)
        }
        return ActivityScenario.launch(MainActivity::class.java)
    }

    private fun waitForPicture(label: String, seconds: Int = 20) = screen.waitUntil(seconds * 1000L) {
        screen.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
    }

    private fun press(label: String) {
        waitForPicture(label)
        screen.onNodeWithContentDescription(label).performClick()
    }

    /**
     * Writes into the field that has the cursor like the phone's keyboard does. Everything in
     * [write] is over before the screen is drawn again: keyboards finish the last word once more, or
     * begin the next one, before the app's own change is on the screen.
     */
    private fun ActivityScenario<MainActivity>.keyboard(write: android.view.inputmethod.InputConnection.() -> Unit) {
        screen.waitForIdle()
        onActivity { it.currentFocus!!.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.write() }
        screen.waitForIdle()
    }

    /**
     * Like [waitFor], for things the screen itself does after a while, such as storing a note.
     * The pauses inside the screens follow the test's own clock, which runs at full speed only in here.
     */
    private fun waitWithScreen(what: String, seconds: Int = 60, condition: () -> Boolean) = try {
        screen.waitUntil(seconds * 1000L) { condition() }
    } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
        waitFor(what, seconds = 1, condition = condition) // tells what the state is
    }

    /** The note's text as the computer has it, or null if it has no note with this title. */
    private fun pcNote(title: String): String? = computer!!.notes.list().firstOrNull { it.title == title }?.let { info ->
        computer!!.notes.open(info.id)?.content?.body
    }

    private fun notesOf(store: NotesStore?): List<String>? = try {
        store?.list()?.map { "${it.title}: ${store.open(it.id)?.content}" }
    } catch (e: Exception) {
        listOf("$e")
    }

    private fun waitFor(what: String, seconds: Int = 60, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            screen.mainClock.advanceTimeByFrame() // what a button started goes on only when the test's clock runs
            Thread.sleep(100)
        }
        val node = NodeHolder.node
        throw AssertionError(
            "timed out waiting for: $what\n" +
                "phone: link=${node?.linkState} status=${node?.engine?.status()} problems=${node?.engine?.problems()} error=${NodeHolder.error}\n" +
                "computer: link=${computer?.linkState} status=${computer?.engine?.status()} problems=${computer?.engine?.problems()}\n" +
                "tasks: phone=${open(node?.tasks).map { it.text }} computer=${open(computer?.tasks).map { it.text }}\n" +
                "notes: phone=${notesOf(node?.notes)} computer=${notesOf(computer?.notes)}\n" +
                "phone folder: ${phoneFolder.walkTopDown().map { it.relativeTo(phoneFolder).path }.take(60).toList()}\n" +
                "computer folder: ${pcFolder.toFile().walkTopDown().map { it.relativeTo(pcFolder.toFile()).path }.take(60).toList()}",
        )
    }

    private fun pcWrite(name: String, content: String) {
        val file = pcFolder.resolve(name)
        Files.createDirectories(file.parent)
        Files.write(file, content.toByteArray())
        computer!!.engine.requestScan()
    }

    // A file may be replaced at the very moment it is read (the old version moves aside, the new
    // one moves in). For these helpers that simply means "not there right now".
    private fun phoneRead(name: String): String? = try {
        File(phoneFolder, name).takeIf { it.isFile }?.readText()
    } catch (_: java.io.IOException) {
        null
    }

    private fun pcRead(name: String): String? = try {
        pcFolder.resolve(name).takeIf { Files.isRegularFile(it) }?.let { String(Files.readAllBytes(it)) }
    } catch (_: java.io.IOException) {
        null
    }

    /** Names of the user's files in the computer's folder (the hidden folder is not counted). */
    private fun pcFiles(): Set<String> = pcFolder.toFile().walkTopDown()
        .filter { it.isFile && !it.relativeTo(pcFolder.toFile()).path.startsWith(".myfolder") }.map { it.name }.toSet()

    /** A file in the computer's folder for files sent from the phone. */
    private fun pcReceived(name: String): String? = try {
        pcBase.resolve("received").resolve(name).takeIf { Files.isRegularFile(it) }?.let { String(Files.readAllBytes(it)) }
    } catch (_: java.io.IOException) {
        null
    }

    /** A file that belongs to "another app", as the share menu would hand it over. */
    private fun fileToShare(name: String, content: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/myfolder-test-${System.nanoTime()}")
        }
        val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        app.contentResolver.openOutputStream(uri)!!.use { it.write(content.toByteArray()) }
        return uri
    }

    private fun waitUntilConnected() = waitFor("the devices to be connected", seconds = 90) {
        NodeHolder.node!!.linkState == LinkState.CONNECTED && computer!!.linkState == LinkState.CONNECTED
    }

    private fun bothIdle(): Boolean =
        NodeHolder.node?.engine?.isIdle() == true && computer?.engine?.isIdle() == true

    @Test
    fun t01_storageAccessIsGrantedAndTheFolderIsFresh() {
        assertTrue("the app must have all-files access for these tests", Environment.isExternalStorageManager())
        // Start from nothing, as on a newly installed phone.
        NodeHolder.sharedFolder().deleteRecursively()
        NodeHolder.stateDir(app).toFile().deleteRecursively()
        pcBase = Files.createTempDirectory("myfolder-pc")
    }

    @Test
    fun t02_openingTheAppStartsTheNodeAndCreatesTheFolder() {
        // The window is closed again when this step ends; from then on the app runs in the
        // background, as it does on a phone in a pocket.
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the app's node to start") { NodeHolder.node != null }
            waitFor("the foreground service to start", seconds = 20) { NodeHolder.serviceRunning }
        }
        assertNull(NodeHolder.error)
        assertTrue(phoneFolder.isDirectory)
        assertTrue(File(phoneFolder, ".myfolder/folder-id").isFile)
        assertEquals(LinkState.NOT_PAIRED, NodeHolder.node!!.linkState)
        waitFor("the foreground service to start", seconds = 20) { NodeHolder.serviceRunning }
    }

    @Test
    fun t02b_rotatingTheScreenDoesNotBreakTheApp() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate() // what Android does on rotation
            scenario.onActivity { assertFalse(it.isFinishing) }
            scenario.recreate()
            scenario.onActivity { assertFalse(it.isFinishing) }
        }
        assertNotNull(NodeHolder.node)
        assertTrue(NodeHolder.serviceRunning)
    }

    @Test
    fun t03_pairingWithAComputerOverTheNetwork() {
        val pc = newComputer().also { computer = it }
        pc.start()
        NodeHolder.node!!.beginPairing(pc.beginPairing())
        waitFor("both devices to be connected") {
            NodeHolder.node!!.linkState == LinkState.CONNECTED && pc.linkState == LinkState.CONNECTED
        }
    }

    @Test
    fun t04_fileFromTheComputerArrivesOnThePhone() {
        pcWrite("tietokoneelta.txt", "terveisiä tietokoneelta")
        waitFor("the computer's file on the phone") { phoneRead("tietokoneelta.txt") == "terveisiä tietokoneelta" }
        assertTrue(NodeHolder.node!!.engine.problems().isEmpty())
    }

    @Test
    fun t05_fileAddedOnThePhoneIsNoticedAndSentWithoutOpeningTheApp() {
        File(phoneFolder, "puhelimesta.txt").writeText("terveisiä puhelimesta")
        // No scan is requested: the app's own folder watcher has to notice the new file.
        waitFor("the phone's file on the computer", seconds = 45) { pcRead("puhelimesta.txt") == "terveisiä puhelimesta" }
    }

    @Test
    fun t06_subfoldersTravelBothWays() {
        File(phoneFolder, "Kuvat/2026").mkdirs()
        File(phoneFolder, "Kuvat/2026/kuva.bin").writeBytes(ByteArray(300_000) { (it % 251).toByte() })
        NodeHolder.node!!.engine.requestScan()
        waitFor("the phone's subfolder on the computer") { Files.isRegularFile(pcFolder.resolve("Kuvat/2026/kuva.bin")) }
        assertEquals(300_000L, Files.size(pcFolder.resolve("Kuvat/2026/kuva.bin")))
        pcWrite("Asiakirjat/Työ/muistio.txt", "ääkköset polussa")
        waitFor("the computer's subfolder on the phone") { phoneRead("Asiakirjat/Työ/muistio.txt") == "ääkköset polussa" }
    }

    @Test
    fun t07_deletionOnTheComputerMovesThePhonesCopyToItsTrash() {
        Files.delete(pcFolder.resolve("tietokoneelta.txt"))
        computer!!.engine.requestScan()
        waitFor("the file to leave the phone's folder") { !File(phoneFolder, "tietokoneelta.txt").exists() }
        val trashed = File(phoneFolder, ".myfolder/trash").walkTopDown().filter { it.isFile && it.name == "tietokoneelta.txt" }.toList()
        assertEquals("the deleted file must be in the phone's trash", 1, trashed.size)
        assertEquals("terveisiä tietokoneelta", trashed.single().readText())
    }

    @Test
    fun t07b_trashedFileIsListedAndCanBeRestored() {
        val engine = NodeHolder.node!!.engine
        val item = engine.trashItems().single { it.name == "tietokoneelta.txt" }
        assertEquals("tietokoneelta.txt", item.originalPath)
        assertTrue(engine.trashStats().bytes > 0)
        assertEquals("tietokoneelta.txt", engine.restoreFromTrash(item.id))
        assertEquals("terveisiä tietokoneelta", phoneRead("tietokoneelta.txt"))
        waitFor("the restored file back on the computer") { pcRead("tietokoneelta.txt") == "terveisiä tietokoneelta" }
        assertTrue(engine.trashItems().none { it.name == "tietokoneelta.txt" })
    }

    @Test
    fun t07c_trashScreenDeletesOneFileAndThenEverything() {
        // Two files end up in the phone's trash because the computer deletes them.
        pcWrite("roskiin-1.txt", "ensimmäinen")
        pcWrite("roskiin-2.txt", "toinen")
        waitFor("the files on the phone") { phoneRead("roskiin-1.txt") != null && phoneRead("roskiin-2.txt") != null && bothIdle() }
        Files.delete(pcFolder.resolve("roskiin-1.txt"))
        Files.delete(pcFolder.resolve("roskiin-2.txt"))
        computer!!.engine.requestScan()
        waitFor("both files in the phone's trash") {
            NodeHolder.node!!.engine.trashItems().map { it.name }.containsAll(listOf("roskiin-1.txt", "roskiin-2.txt"))
        }
        val userFiles = pcFiles()
        val inTrash = NodeHolder.node!!.engine.trashItems().size

        openApp(Tab.SETTINGS).use {
            waitForText("Avaa roskakori")
            screen.onNodeWithText("Avaa roskakori").performScrollTo().performClick()
            waitForText("Tyhjennä roskakori")
            // The files must be what the screen shows first, above the settings.
            waitForText("roskiin-1.txt", seconds = 5)
            screen.onNodeWithText("roskiin-2.txt").assertExists()

            // Delete one file with its own button.
            screen.onAllNodesWithText("Poista")[0].performClick()
            waitFor("one file to be deleted from the trash", seconds = 20) { NodeHolder.node!!.engine.trashItems().size == inTrash - 1 }

            // Then everything, which asks first.
            screen.onNodeWithText("Tyhjennä roskakori").performClick()
            waitForText("Poista kaikki")
            screen.onNodeWithText("Poista kaikki").performClick()
            waitForText("Roskakori on tyhjä.")
            assertTrue(NodeHolder.node!!.engine.trashItems().isEmpty())
            assertEquals(0L, NodeHolder.node!!.engine.trashStats().bytes)

            screen.onNodeWithText("Takaisin").performClick()
            waitForText("Avaa roskakori")
        }
        assertFalse("no trashed file may remain on disk", File(phoneFolder, ".myfolder/trash").walkTopDown().any { it.isFile })
        // Emptying the trash is local: the shared files are untouched on both devices.
        Thread.sleep(2_000)
        assertEquals(userFiles, pcFiles())
        assertEquals("terveisiä tietokoneelta", phoneRead("tietokoneelta.txt"))
    }

    @Test
    fun t07d_storageIsShownAndTrashSettingsCanBeChanged() {
        val engine = NodeHolder.node!!.engine
        val info = engine.storage()
        assertTrue("free space must be known on the phone", info.freeBytes > 0)
        assertTrue(info.sharedFiles > 0)
        assertEquals(TrashPolicy(30, 0), engine.trashPolicy())
        // A transfer that was cut off, as it would be left behind by a lost connection.
        val cut = File(phoneFolder, ".myfolder/tmp/" + "0f".repeat(32) + ".part")
        cut.parentFile!!.mkdirs()
        cut.writeBytes(ByteArray(4096))
        assertEquals(1, engine.storage().unfinishedFiles)

        openApp(Tab.SETTINGS).use {
            waitForTextWith("Vapaata tilaa:")
            waitForTextWith("Keskeneräiset siirrot: 1 tiedosto")
            screen.onNodeWithText("Poista keskeneräiset siirrot").performScrollTo().performClick()
            waitFor("the cut-off transfer to be deleted", seconds = 20) { !cut.exists() }

            screen.onNodeWithText("Avaa roskakori").performScrollTo().performClick()
            waitForText("Roskakorin asetukset")
            screen.onNodeWithText("Roskakorin asetukset").performClick()
            waitForText("7 pv")
            screen.onNodeWithText("7 pv").performClick()
            waitFor("the retention time to change", seconds = 20) { engine.trashPolicy().days == 7 }
            // The buttons are off for a moment while the first change is saved, so the press is repeated until it takes.
            waitFor("the size limit to change", seconds = 20) {
                if (engine.trashPolicy().maxBytes != 1L shl 30) {
                    try {
                        screen.onNodeWithText("1 Gt").performScrollTo().performClick()
                    } catch (_: AssertionError) {
                    }
                    Thread.sleep(400)
                }
                engine.trashPolicy().maxBytes == 1L shl 30
            }
            waitForTextWith("vanhimmat poistetaan heti")
        }
        engine.setTrashPolicy(TrashPolicy(30, 0)) // back to the defaults for the steps that follow
    }

    @Test
    fun t08_deletionOnThePhoneReachesTheComputer() {
        assertTrue(File(phoneFolder, "puhelimesta.txt").delete())
        waitFor("the file to leave the computer's folder", seconds = 45) { !Files.exists(pcFolder.resolve("puhelimesta.txt")) }
    }

    @Test
    fun t09_renameOnTheComputerIsFollowedOnThePhone() {
        pcWrite("vanha nimi.txt", "sama sisältö")
        waitFor("the file on the phone") { phoneRead("vanha nimi.txt") == "sama sisältö" }
        Files.move(pcFolder.resolve("vanha nimi.txt"), pcFolder.resolve("uusi nimi.txt"))
        computer!!.engine.requestScan()
        waitFor("the new name on the phone") { phoneRead("uusi nimi.txt") == "sama sisältö" && !File(phoneFolder, "vanha nimi.txt").exists() }
    }

    @Test
    fun t10_largeFileTravelsBothWaysUnchanged() {
        val big = pcFolder.resolve("iso.bin")
        Files.newOutputStream(big).use { out ->
            val block = ByteArray(1 shl 20) { (it * 31 % 253).toByte() }
            repeat(48) { out.write(block) } // 48 MB
        }
        val hash = FileOps.sha256(big)
        computer!!.engine.requestScan()
        waitFor("the large file on the phone", seconds = 240) {
            File(phoneFolder, "iso.bin").let { it.isFile && it.length() == 48L shl 20 } && bothIdle()
        }
        assertEquals(hash, FileOps.sha256(File(phoneFolder, "iso.bin").toPath()))

        // And back: the phone's copy under another name, which the computer must fetch from the phone.
        File(phoneFolder, "iso.bin").copyTo(File(phoneFolder, "iso-puhelimesta.bin"))
        File(phoneFolder, "iso-puhelimesta.bin").appendBytes(byteArrayOf(1, 2, 3)) // different content, so it is really sent
        NodeHolder.node!!.engine.requestScan()
        waitFor("the phone's large file on the computer", seconds = 240) {
            Files.isRegularFile(pcFolder.resolve("iso-puhelimesta.bin")) && Files.size(pcFolder.resolve("iso-puhelimesta.bin")) == (48L shl 20) + 3
        }
        assertEquals(
            FileOps.sha256(File(phoneFolder, "iso-puhelimesta.bin").toPath()),
            FileOps.sha256(pcFolder.resolve("iso-puhelimesta.bin")),
        )
    }

    @Test
    fun t10b_manySmallFilesArriveOnThePhone() {
        val count = 300
        val folder = pcFolder.resolve("Paljon")
        Files.createDirectories(folder)
        for (i in 1..count) Files.write(folder.resolve("tiedosto-$i.txt"), "sisältö $i".toByteArray())
        val started = System.currentTimeMillis()
        computer!!.engine.requestScan()
        waitFor("$count files on the phone", seconds = 300) {
            (File(phoneFolder, "Paljon").list()?.size ?: 0) == count && bothIdle()
        }
        println("MYFOLDER-MEASURE $count small files reached the phone in ${System.currentTimeMillis() - started} ms")
        assertEquals("sisältö 217", phoneRead("Paljon/tiedosto-217.txt"))
        assertTrue(NodeHolder.node!!.engine.problems().isEmpty())
    }

    @Test
    fun t10ba_bothDevicesTellEachOtherWhenTheyAreDone() {
        waitFor("both devices to report that the other is done too", seconds = 60) {
            NodeHolder.node!!.engine.status().let { it.settled && it.peerSettled == true } &&
                computer!!.engine.status().let { it.settled && it.peerSettled == true }
        }
        openApp(Tab.HOME).use {
            waitForTextWith("Valmista molemmissa laitteissa. Yhteyden voi katkaista.", seconds = 60)
        }
    }

    @Test
    fun t10bb_largeDeletionOnThePhoneWaitsAndCanBeUndone() {
        val engine = NodeHolder.node!!.engine
        val folder = File(phoneFolder, "Paljon")
        assertEquals(300, folder.list()!!.size)
        // The folder vanishes in one go, as when it is dragged somewhere else by mistake.
        val away = File(Environment.getExternalStorageDirectory(), "Paljon-pois-${System.nanoTime()}")
        assertTrue(folder.renameTo(away))
        away.deleteRecursively()
        engine.requestScan()
        waitFor("the deletion to be held for confirmation", seconds = 60) { engine.massDeletion() != null }
        assertEquals(300, engine.massDeletion()!!.files)
        // A new file in the folder must not let the held deletion through.
        File(phoneFolder, "uusi pidatyksen aikana.txt").writeText("uusi")
        engine.requestScan()
        waitFor("the new file on the computer", seconds = 60) { pcRead("uusi pidatyksen aikana.txt") == "uusi" }
        Thread.sleep(3_000)
        assertEquals(300, engine.massDeletion()!!.files)
        assertEquals("nothing may be deleted on the computer yet", 300, pcFolder.resolve("Paljon").toFile().list()!!.size)
        assertTrue(engine.problems().any { it.kind == ProblemKind.MASS_DELETE })

        openApp(Tab.HOME).use {
            waitForText("Suuri poisto odottaa vahvistusta")
            screen.onNodeWithText("Hae tiedostot takaisin").performScrollTo().performClick()
            waitFor("the files to come back from the computer", seconds = 300) {
                (folder.list()?.size ?: 0) == 300 && bothIdle()
            }
        }
        assertNull(engine.massDeletion())
        assertEquals("sisältö 217", phoneRead("Paljon/tiedosto-217.txt"))
        assertEquals(300, pcFolder.resolve("Paljon").toFile().list()!!.size)
        assertTrue(engine.problems().toString(), engine.problems().isEmpty())
    }

    @Test
    fun t10bc_confirmedLargeDeletionReachesTheComputersTrash() {
        val engine = NodeHolder.node!!.engine
        waitFor("both devices to be idle") { bothIdle() }
        val away = File(Environment.getExternalStorageDirectory(), "Paljon-pois-${System.nanoTime()}")
        assertTrue(File(phoneFolder, "Paljon").renameTo(away))
        away.deleteRecursively()
        engine.requestScan()
        waitFor("the deletion to be held for confirmation", seconds = 60) { engine.massDeletion() != null }
        engine.confirmMassDeletion()
        waitFor("the folder to leave the computer", seconds = 300) { !Files.exists(pcFolder.resolve("Paljon")) && bothIdle() }
        assertNull(engine.massDeletion())
        val trashed = pcFolder.resolve(".myfolder/trash").toFile().walkTopDown().count { it.isFile && it.name.startsWith("tiedosto-") }
        assertEquals("the computer keeps the deleted files in its trash", 300, trashed)
    }

    @Test
    fun t10c_fileRestoredFromTheTrashSyncsAgain() {
        pcWrite("palautettava.txt", "tämä poistetaan ja palautetaan")
        waitFor("the file on the phone") { phoneRead("palautettava.txt") != null && bothIdle() }
        Files.delete(pcFolder.resolve("palautettava.txt"))
        computer!!.engine.requestScan()
        waitFor("the file to go to the phone's trash") { !File(phoneFolder, "palautettava.txt").exists() }
        val trashed = File(phoneFolder, ".myfolder/trash").walkTopDown().first { it.isFile && it.name == "palautettava.txt" }
        trashed.copyTo(File(phoneFolder, "palautettava.txt")) // the user restores it by hand
        waitFor("the restored file back on the computer", seconds = 60) { pcRead("palautettava.txt") == "tämä poistetaan ja palautetaan" }
    }

    @Test
    fun t10d_deletionMadeWhileDisconnectedIsAppliedOnReconnect() {
        pcWrite("poistuu offline.txt", "poistetaan puhelimesta, kun yhteyttä ei ole")
        waitFor("the file on the phone") { phoneRead("poistuu offline.txt") != null && bothIdle() }
        computer!!.close()
        waitFor("the phone to notice the computer is gone") { NodeHolder.node!!.linkState == LinkState.WAITING }
        assertTrue(File(phoneFolder, "poistuu offline.txt").delete())
        File(phoneFolder, "syntyi offline.txt").writeText("luotu puhelimessa ilman yhteyttä")
        computer = newComputer().also { it.start() }
        waitFor("the offline changes on the computer", seconds = 90) {
            !Files.exists(pcFolder.resolve("poistuu offline.txt")) && pcRead("syntyi offline.txt") == "luotu puhelimessa ilman yhteyttä"
        }
    }

    @Test
    fun t11_editsOnBothDevicesWhileDisconnectedKeepBothVersions() {
        pcWrite("yhteinen.txt", "alkuperäinen")
        waitFor("the file on the phone") { phoneRead("yhteinen.txt") == "alkuperäinen" && bothIdle() }
        computer!!.close()
        waitFor("the phone to notice the computer is gone") { NodeHolder.node!!.linkState == LinkState.WAITING }

        File(phoneFolder, "yhteinen.txt").writeText("puhelimen muokkaus")
        Thread.sleep(2_500) // the computer's edit is clearly the later one
        Files.write(pcFolder.resolve("yhteinen.txt"), "tietokoneen muokkaus".toByteArray())

        computer = newComputer().also { it.start() } // same state folder: still paired
        waitFor("the reconnection") { NodeHolder.node!!.linkState == LinkState.CONNECTED }
        waitFor("the conflict to be resolved the same way on both", seconds = 90) {
            phoneRead("yhteinen.txt") == "tietokoneen muokkaus" && pcRead("yhteinen.txt") == "tietokoneen muokkaus" &&
                phoneFolder.listFiles()!!.any { it.name.contains("ristiriita") } &&
                pcFolder.toFile().listFiles()!!.any { it.name.contains("ristiriita") }
        }
        val copy = phoneFolder.listFiles()!!.single { it.name.contains("ristiriita") }
        assertEquals("puhelimen muokkaus", copy.readText())
        assertTrue(copy.name, copy.name.contains("puhelin"))
    }

    @Test
    fun t11b_conflictIsListedAndSettledFromTheApp() {
        val engine = NodeHolder.node!!.engine
        waitFor("the conflict to be listed on both devices") {
            engine.conflicts().size == 1 && computer!!.engine.conflicts().size == 1 && bothIdle()
        }
        val conflict = engine.conflicts().single()
        assertEquals("yhteinen.txt", conflict.originalPath)
        assertEquals("puhelin", conflict.copyDevice)
        assertTrue(conflict.originalExists)

        openApp(Tab.HOME).use {
            waitForText("Näytä ristiriidat")
            screen.onNodeWithText("Näytä ristiriidat").performScrollTo().performClick()
            waitForText("Ota kopio tilalle")
            screen.onNodeWithText("yhteinen.txt").assertExists()
            screen.onNodeWithText("Ota kopio tilalle").performClick()
            waitFor("the phone's version to become the file on both devices", seconds = 90) {
                phoneRead("yhteinen.txt") == "puhelimen muokkaus" && pcRead("yhteinen.txt") == "puhelimen muokkaus" && bothIdle()
            }
            waitForText("Ei ristiriitoja.")
        }
        assertTrue(engine.conflicts().isEmpty())
        waitFor("the conflict copy to leave the computer too") {
            pcFolder.toFile().listFiles()!!.none { it.name.contains("ristiriita") } && computer!!.engine.conflicts().isEmpty()
        }
        assertFalse(phoneFolder.listFiles()!!.any { it.name.contains("ristiriita") })
        // The version that lost is in the phone's trash, not gone.
        assertTrue(engine.trashItems().any { it.name == "yhteinen.txt" })
    }

    @Test
    fun t12_sharingTextSavesADatedTextFile() {
        val before = phoneFolder.listFiles()!!.map { it.name }.toSet()
        val intent = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com/artikkeli")
        ActivityScenario.launch<ShareActivity>(intent).use {
            waitFor("the shared text as a file") { phoneFolder.listFiles()!!.any { it.name !in before && it.name.startsWith("Jaettu teksti ") } }
        }
        val saved = phoneFolder.listFiles()!!.single { it.name !in before && it.name.startsWith("Jaettu teksti ") }
        assertTrue(saved.name, Regex("""Jaettu teksti \d{4}-\d{2}-\d{2} \d{2}\.\d{2}\.\d{2}\.txt""").matches(saved.name))
        assertEquals("https://example.com/artikkeli", saved.readText().trim())
        waitFor("the shared text on the computer") { Files.isRegularFile(pcFolder.resolve(saved.name)) }
    }

    @Test
    fun t13_sharingAFileFromAnotherAppCopiesItIntoTheFolder() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "jaettava asiakirja.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        }
        val uri: Uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        app.contentResolver.openOutputStream(uri)!!.use { it.write("jaettu toisesta sovelluksesta".toByteArray()) }
        val intent = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<ShareActivity>(intent).use {
            waitFor("the shared file in the folder") { phoneRead("jaettava asiakirja.txt") == "jaettu toisesta sovelluksesta" }
        }
        waitFor("the shared file on the computer") { pcRead("jaettava asiakirja.txt") == "jaettu toisesta sovelluksesta" }
    }

    @Test
    fun t13b_sharingSeveralFilesAtOnce() {
        val uris = ArrayList<Uri>()
        for (i in 1..3) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "monijako-$i.txt")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            app.contentResolver.openOutputStream(uri)!!.use { it.write("jaettu tiedosto $i".toByteArray()) }
            uris += uri
        }
        val intent = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("text/plain")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<ShareActivity>(intent).use {
            waitFor("all three shared files in the folder") { (1..3).all { phoneRead("monijako-$it.txt") == "jaettu tiedosto $it" } }
        }
        waitFor("all three on the computer") { (1..3).all { pcRead("monijako-$it.txt") == "jaettu tiedosto $it" } }
    }

    @Test
    fun t13c_sharingTheSameNameTwiceKeepsBoth() {
        fun share(text: String) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "sama nimi.txt")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/myfolder-test-${System.nanoTime()}")
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            app.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
            val intent = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val before = phoneFolder.list()!!.size
            ActivityScenario.launch<ShareActivity>(intent).use {
                waitFor("the shared file to be saved") { phoneFolder.list()!!.size > before }
            }
        }
        share("ensimmäinen")
        share("toinen")
        val saved = phoneFolder.listFiles()!!.filter { it.name.startsWith("sama nimi") }.map { it.readText() }.toSet()
        assertEquals("the second share must not replace the first", setOf("ensimmäinen", "toinen"), saved)
    }

    @Test
    fun t13d_sendToComputerInTheShareMenuDeliversTheFileAndKeepsNoCopy() {
        waitUntilConnected()
        val uri = fileToShare("tietokoneelle.txt", "lähetetty jakovalikosta")
        // The second entry of the share menu: the same screen, started under its other name.
        val intent = Intent(Intent.ACTION_SEND).setClassName(app, ShareActivity.SEND_ALIAS).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<ShareActivity>(intent).use {
            waitFor("the file in the computer's folder for received files") { pcReceived("tietokoneelle.txt") == "lähetetty jakovalikosta" }
        }
        waitFor("the phone to hear that the file arrived") { NodeHolder.node!!.courier.status().outgoing.isEmpty() }
        assertNull("a sent file must not be added to the phone's shared folder", phoneRead("tietokoneelle.txt"))
        assertFalse("nor to the computer's", Files.exists(pcFolder.resolve("tietokoneelle.txt")))
        val copies = File(app.filesDir, "state/send/outbox").list() ?: emptyArray()
        assertEquals("the copy made for sending is deleted once the file has arrived", 0, copies.size)
        assertTrue(NodeHolder.activityLines().any { it.contains("Lähetetty toiselle laitteelle: tietokoneelle.txt") })
    }

    @Test
    fun t13e_sharingTextToTheComputerSendsADatedTextFile() {
        waitUntilConnected()
        val received = pcBase.resolve("received").toFile()
        val before = received.list()?.toSet() ?: emptySet()
        val intent = Intent(Intent.ACTION_SEND).setClassName(app, ShareActivity.SEND_ALIAS).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com/tietokoneelle")
        ActivityScenario.launch<ShareActivity>(intent).use {
            waitFor("the shared text as a file on the computer") {
                received.list()?.any { it !in before && it.startsWith("Jaettu teksti ") } == true
            }
        }
        val saved = received.listFiles()!!.single { it.name !in before && it.name.startsWith("Jaettu teksti ") }
        assertTrue(saved.name, Regex("""Jaettu teksti \d{4}-\d{2}-\d{2} \d{2}\.\d{2}\.\d{2}\.txt""").matches(saved.name))
        assertEquals("https://example.com/tietokoneelle", saved.readText().trim())
        assertFalse(phoneFolder.listFiles()!!.any { it.name == saved.name })
    }

    @Test
    fun t13f_fileSentFromTheComputerIsSavedInDownloadsAndShownInTheApp() {
        waitUntilConnected()
        val source = pcBase.resolve("puhelimeen.txt")
        Files.write(source, "lähetetty tietokoneelta".toByteArray())
        val target = File(NodeHolder.defaultInbox(), "puhelimeen.txt")
        target.delete()
        assertNotNull(computer!!.courier.queueFile(source))
        waitFor("the file in the phone's folder for received files") { target.isFile && target.readText() == "lähetetty tietokoneelta" }
        try {
            waitFor("the computer to hear that the file arrived") { computer!!.courier.status().outgoing.isEmpty() }
            assertTrue("the computer's own file stays where it is", Files.exists(source))
            assertNull("a sent file must not be added to the shared folder", phoneRead("puhelimeen.txt"))
            assertFalse("nothing half-received is left behind", File(NodeHolder.defaultInbox(), Courier.TMP_DIR).exists())
            openApp(Tab.HOME).use {
                waitForTextWith("Vastaanotettu toiselta laitteelta: puhelimeen.txt", seconds = 60)
                screen.onNodeWithText("Siirrot").performClick()
                waitForText("Sisäinen tallennustila > Download")
            }
        } finally {
            target.delete()
        }
    }

    @Test
    fun t13g_fileSharedWhileTheComputerIsAwayWaitsCanBeCancelledAndGoesWhenItReturns() {
        computer!!.close()
        waitFor("the phone to notice the computer is gone") { NodeHolder.node!!.linkState == LinkState.WAITING }
        val told = ShareActivity.sendToComputer(
            app, listOf(fileToShare("odottava.txt", "lähtee myöhemmin"), fileToShare("peruttava.txt", "ei lähde")), null,
        )
        assertTrue(told, told.startsWith("Jonossa tietokoneelle: 2 tiedostoa. Lähtee, kun tietokone on yhteydessä."))
        val courier = NodeHolder.node!!.courier
        assertEquals(listOf("odottava.txt", "peruttava.txt"), courier.status().outgoing.map { it.name })
        openApp(Tab.TRANSFER).use {
            waitForTextWith("odottava.txt (")
            waitForTextWith("peruttava.txt (")
            waitForTextWith("odottaa yhteyttä")
            // The second file is taken back before it has gone anywhere.
            screen.onAllNodesWithText("Peruuta lähetys")[1].performScrollTo().performClick()
            waitFor("the cancelled file to leave the queue") { courier.status().outgoing.map { it.name } == listOf("odottava.txt") }
        }
        computer = newComputer().also { it.start() }
        waitFor("the waiting file on the computer", seconds = 90) { pcReceived("odottava.txt") == "lähtee myöhemmin" }
        waitFor("the queue to be empty") { courier.status().outgoing.isEmpty() }
        assertNull("the cancelled file must not arrive", pcReceived("peruttava.txt"))
    }

    @Test
    fun t13h_receivedFilesGoToTheFolderChosenOnThePhone() {
        waitUntilConnected()
        val courier = NodeHolder.node!!.courier
        assertEquals(
            "the shared folder cannot be the folder for received files",
            DestinationResult.INSIDE_SHARED_FOLDER, courier.setDestination(File(phoneFolder, "saapuneet").toPath()),
        )
        val chosen = File(Environment.getExternalStorageDirectory(), "Documents/myfolder-test-saapuneet")
        chosen.deleteRecursively()
        assertEquals(DestinationResult.OK, courier.setDestination(chosen.toPath()))
        try {
            val source = pcBase.resolve("valittuun.txt")
            Files.write(source, "valittuun kansioon".toByteArray())
            assertNotNull(computer!!.courier.queueFile(source))
            waitFor("the file in the chosen folder") { File(chosen, "valittuun.txt").let { it.isFile && it.readText() == "valittuun kansioon" } }
            openApp(Tab.TRANSFER).use {
                waitForText("Sisäinen tallennustila > Documents > myfolder-test-saapuneet")
                waitForText("Palauta oletuskansio (Download)")
                screen.onNodeWithText("Palauta oletuskansio (Download)").performScrollTo().performClick()
                waitFor("the default folder to be back in use") { courier.destination() == NodeHolder.defaultInbox().toPath() }
                waitForText("Sisäinen tallennustila > Download")
            }
        } finally {
            courier.setDestination(NodeHolder.defaultInbox().toPath())
            chosen.deleteRecursively()
        }
    }

    @Test
    fun t14_nameThatWindowsCannotStoreIsReportedOnThePhone() {
        // Android's shared storage refuses some of the characters Windows refuses; a name that
        // ends in a dot or a space is the kind a phone keyboard really produces.
        val candidates = listOf("kuitit joulukuu.", "kuitti: joulukuu?.txt", "muistiinpano ")
        val odd = candidates.map { File(phoneFolder, it) }.firstOrNull { file ->
            try {
                file.writeText("x")
                phoneFolder.list()!!.contains(file.name)
            } catch (_: Exception) {
                false
            }
        }
        assumeTrue("this Android version stores none of the tested names as given", odd != null)
        NodeHolder.node!!.engine.requestScan()
        waitFor("the name to be reported") {
            NodeHolder.node!!.engine.problems().any { it.kind == ProblemKind.INVALID_NAME && it.path == odd!!.name }
        }
        odd!!.delete()
        candidates.forEach { File(phoneFolder, it).delete() }
        NodeHolder.node!!.engine.requestScan()
        waitFor("the report to go away") { NodeHolder.node!!.engine.problems().none { it.kind == ProblemKind.INVALID_NAME } }
    }

    @Test
    fun t15_renamingTheSharedFolderStopsSyncingAndDeletesNothing() {
        waitFor("everything to be in sync first") { bothIdle() }
        val computerFiles = pcFiles()
        assertTrue(computerFiles.size >= 4)
        val moved = File(phoneFolder.parentFile, "Jakokansio-siirretty")
        moved.deleteRecursively()
        assertTrue(phoneFolder.renameTo(moved))
        try {
            NodeHolder.node!!.engine.scan()
            assertNotNull(NodeHolder.node!!.engine.folderProblem())
            assertEquals(ProblemKind.FOLDER_MISSING, NodeHolder.node!!.engine.problems().single().kind)
            Thread.sleep(4_000)
            computer!!.engine.scan()
            val after = pcFiles()
            assertEquals("nothing may disappear from the computer", computerFiles, after)
            assertFalse("the app must not recreate the folder", phoneFolder.exists())
        } finally {
            assertTrue(moved.renameTo(phoneFolder))
        }
        NodeHolder.node!!.engine.scan()
        assertNull(NodeHolder.node!!.engine.folderProblem())
        pcWrite("kansio palasi.txt", "taas mukana")
        waitFor("syncing to continue after the folder came back", seconds = 90) { phoneRead("kansio palasi.txt") == "taas mukana" }
    }

    @Test
    fun t15b_takingANewFolderIntoUseMergesAndDeletesNothing() {
        waitFor("everything to be in sync first") { bothIdle() }
        val computerFiles = pcFiles()
        val old = File(phoneFolder.parentFile, "Jakokansio-vanha")
        old.deleteRecursively()
        assertTrue(phoneFolder.renameTo(old))
        try {
            // The user makes a new folder in its place, with one new file in it, and accepts it in the app.
            assertTrue(phoneFolder.mkdirs())
            File(phoneFolder, "uuden kansion tiedosto.txt").writeText("uusi")
            NodeHolder.node!!.engine.scan()
            assertNotNull(NodeHolder.node!!.engine.folderProblem())
            NodeHolder.adoptFolder()
            assertNull(NodeHolder.error)
            assertNull(NodeHolder.node!!.engine.folderProblem())
            waitFor("the folders to be merged", seconds = 300) {
                pcRead("uuden kansion tiedosto.txt") == "uusi" && bothIdle() &&
                    computerFiles.all { name -> phoneFolder.walkTopDown().any { it.isFile && it.name == name } }
            }
            assertTrue("nothing may disappear from the computer", pcFiles().containsAll(computerFiles))
        } finally {
            old.deleteRecursively()
        }
    }

    @Test
    fun t16_bootReceiverStartsTheServiceWithoutCrashing() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        waitFor("the service to be running", seconds = 20) { NodeHolder.serviceRunning }
        assertNotNull(NodeHolder.node)
    }

    @Test
    fun t16b_noteWrittenOnThePhoneAppearsOnTheComputerAndBack() {
        waitUntilConnected()
        openApp(Tab.HOME).use {
            waitForText("Tapahtumat")
            // One press from wherever the user is, and the note is ready for writing.
            press("Uusi muistiinpano")
            waitForPicture("Muistiinpanon teksti")
            val text = screen.onNodeWithContentDescription("Muistiinpanon teksti")
            text.assertIsFocused()
            val started = System.currentTimeMillis()
            waitWithScreen("time to pass") { System.currentTimeMillis() - started > 6_000 }
            assertTrue("an empty note must not be stored", NodeHolder.node!!.notes.list().isEmpty())

            text.performTextInput("Ostokset")
            text.performTextInput("\n")
            press("Tehtävälista")
            it.keyboard {
                commitText("maito", 1)
                commitText("\n", 1) // the list goes on by itself
                finishComposingText()
            }
            it.keyboard {
                commitText("voi\n", 1)
                commitText("le", 1)
            }
            text.performTextInput("ipä")
            press("Lihavointi")
            text.performTextInput(" x2")
            waitWithScreen("the note on the computer") { pcNote("Ostokset") == "Ostokset\n- [ ] maito\n- [ ] voi\n- [ ] leipä** x2**" }

            // The title line is its own; without it the first line is the title.
            screen.onNodeWithContentDescription("Otsikko").performTextInput("Kauppalista")
            waitWithScreen("the title on the computer") { pcNote("Kauppalista") != null }

            // A press on the box ticks the task. It is on the second line of the text.
            text.performTouchInput { click(Offset(9.dp.toPx(), 39.sp.toPx())) }
            waitWithScreen("the ticked task on the computer") { pcNote("Kauppalista") == "Ostokset\n- [x] maito\n- [ ] voi\n- [ ] leipä** x2**" }

            // What is written on the computer appears in the note that is open on the phone.
            val there = computer!!.notes.open(computer!!.notes.list().single().id)!!
            there.sync(NoteContent("Kauppalista", there.content.body + "\ntietokoneelta"))
            waitForTextWith("tietokoneelta", seconds = 60)
            press("Takaisin")
            waitForText("Kauppalista")
            waitForTextWith("1/3 tehty")
        }
        assertTrue("notes are not listed as files", NodeHolder.activityLines().none { it.contains(".muistiinpanot") })
        assertTrue("earlier versions of a note do not go to the trash", NodeHolder.node!!.engine.trashItems().none { it.originalPath.contains(".muistiinpanot") })
        assertEquals("one hidden file for the note, and nothing half-written", 1, File(phoneFolder, ".muistiinpanot").list()!!.size)
    }

    @Test
    fun t16ba_textIsSafeWhenTheAppIsLeftInTheMiddleOfWriting() {
        val phone = NodeHolder.node!!.notes
        openApp(Tab.NOTES).use { scenario ->
            press("Uusi muistiinpano")
            waitForPicture("Muistiinpanon teksti")
            // Pasted from Windows: the two characters of its line ends are one here.
            screen.onNodeWithContentDescription("Muistiinpanon teksti").performTextInput("eka rivi\r\ntoka rivi")
            screen.onNodeWithContentDescription("Muistiinpanon teksti").performTextInput("!")
            screen.waitForIdle()
            scenario.moveToState(Lifecycle.State.CREATED) // the home button, before the note has stored itself
            waitFor("the note to be stored") { phone.list().any { it.title == "eka rivi" && it.preview == "toka rivi!" } }
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForText("Tallennettu")
        }
        val id = phone.list().first { it.title == "eka rivi" }.id
        phone.erase(id)
        waitFor("it to be gone from the computer") { computer!!.notes.list().none { it.id == id } }
    }

    @Test
    fun t16c_noteIsLockedWithAPasswordAndOpenedAgain() {
        waitUntilConnected()
        val phone = NodeHolder.node!!.notes
        val id = phone.create("Salainen", "avainkoodi 4417")
        waitFor("the note on the computer") { pcNote("Salainen") == "avainkoodi 4417" }
        openApp(Tab.NOTES).use {
            waitForText("Salainen")
            screen.onNodeWithText("Salainen").performClick()
            press("Suojaa salasanalla")
            waitForPicture("Uusi salasana")
            screen.onNodeWithContentDescription("Uusi salasana").performTextInput("Äiti 1")
            screen.onNodeWithContentDescription("Salasana uudelleen").performTextInput("Äiti 1")
            screen.onNodeWithText("Ota käyttöön").performClick()
            waitWithScreen("the note to be locked", seconds = 90) { phone.list().first { it.id == id }.locked }
            press("Takaisin")

            waitForText("Salainen")
            assertTrue(screen.onAllNodesWithText("avainkoodi 4417", substring = true).fetchSemanticsNodes().isEmpty())
            screen.onNodeWithText("Salainen").performClick()
            waitForPicture("Salasana")
            screen.onNodeWithContentDescription("Salasana").performTextInput("väärä")
            screen.onNodeWithText("Avaa").performClick()
            waitForText("Salasana ei ole oikea.", seconds = 60)
            screen.onNodeWithContentDescription("Salasana").performTextReplacement("Äiti 1")
            screen.onNodeWithText("Avaa").performClick()
            waitForTextWith("avainkoodi 4417", seconds = 60)
            if (android.os.Build.VERSION.SDK_INT < 33) {
                screen.waitForIdle()
                it.onActivity { activity ->
                    assertTrue(
                        "the text must not be seen in the list of open apps",
                        activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0,
                    )
                }
            }
        }
        waitFor("the locked note on the computer") { computer!!.notes.list().any { it.title == "Salainen" && it.locked } }
        // The computer opens it with the same password, and nothing readable is left on either device.
        val there = computer!!.notes.open(id)!!
        assertFalse(there.unlock("äiti 1"))
        assertTrue(there.unlock("Äiti 1"))
        assertEquals("avainkoodi 4417", there.content.body)
        for (folder in listOf(phoneFolder, pcFolder.toFile())) {
            assertTrue(folder.walkTopDown().filter { it.isFile && it.length() < 100_000 }.none { it.readText().contains("avainkoodi") })
        }
        assertTrue("the open note was closed when the app went out of sight", AppUi.nav.note == null)
    }

    @Test
    fun t16d_deletingANoteCanBeTakenBack() {
        waitUntilConnected()
        val phone = NodeHolder.node!!.notes
        val id = phone.create("Turha muistiinpano", "pois")
        waitFor("the note on the computer") { pcNote("Turha muistiinpano") == "pois" }
        openApp(Tab.NOTES).use {
            press("Poista muistiinpano Turha muistiinpano")
            waitWithScreen("the note to leave the computer's list too") { pcNote("Turha muistiinpano") == null }
            waitForText("Kumoa poisto")
            screen.onNodeWithText("Kumoa poisto").performClick()
            waitWithScreen("the note to come back on both") { pcNote("Turha muistiinpano") == "pois" && phone.list().any { it.id == id } }

            // Deleted from inside the note, and then for good.
            waitForText("Turha muistiinpano")
            screen.onNodeWithText("Turha muistiinpano").performClick()
            press("Poista tämä muistiinpano")
            waitWithScreen("the note among the deleted ones") { phone.deleted().any { it.id == id } }
            waitForTextWith("Poistetut (")
            screen.onNodeWithText("Poistetut (", substring = true).performScrollTo().performClick()
            waitForText("Poista pysyvästi")
            screen.onNodeWithText("Poista pysyvästi").performClick()
            waitForText("Poista") // it asks first
            screen.onNodeWithText("Poista").performClick()
            waitWithScreen("the note to be gone from both") { phone.deleted().isEmpty() && computer!!.notes.deleted().isEmpty() }
        }
        assertNull(phone.open(id))
    }

    @Test
    fun t16e_widgetListsTheNotesAndOpensThem() {
        val rows = NotesRows(app)
        rows.onDataSetChanged()
        val notes = NodeHolder.node!!.notes.list()
        assertEquals(notes.size, rows.count)
        val parent = android.widget.FrameLayout(app)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            // Android refuses here if the widget uses something that is not allowed on the home screen.
            assertNotNull(NotesWidget.views(app).apply(app, parent).findViewById<android.view.View>(R.id.widget_new))
            val locked = notes.indexOfFirst { it.locked }
            val row = rows.getViewAt(locked)!!.apply(app, parent)
            assertEquals("Salainen", row.findViewById<android.widget.TextView>(R.id.note_title).text.toString())
            assertEquals(android.view.View.GONE, row.findViewById<android.view.View>(R.id.note_text).visibility)
            assertEquals(android.view.View.VISIBLE, row.findViewById<android.view.View>(R.id.note_lock).visibility)
        }
        val open = notes.first { !it.locked }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { AppUi.nav.show(Tab.HOME) }
        val intent = Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_NOTE).putExtra(MainActivity.EXTRA_NOTE, open.id)
        ActivityScenario.launch<MainActivity>(intent).use {
            waitWithScreen("the note to open") { AppUi.nav.note?.id == open.id }
            waitForText(open.title)
        }
        // The widget's plus, the icon's shortcut: an empty note at once, and nothing stored if nothing is written.
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_NEW_NOTE)).use {
            waitForText("Uusi muistiinpano")
            screen.onNodeWithContentDescription("Muistiinpanon teksti").assertIsFocused()
        }
        assertEquals(notes.size, NodeHolder.node!!.notes.list().size)
    }

    @Test
    fun t16f_sharedTextBecomesANote() {
        val intent = Intent(Intent.ACTION_SEND).setClassName(app, ShareActivity.NOTE_ALIAS).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Resepti").putExtra(Intent.EXTRA_TEXT, "https://example.com/pulla")
        ActivityScenario.launch<ShareActivity>(intent).use {
            waitWithScreen("the note on the computer") { pcNote("Resepti") == "https://example.com/pulla" }
        }
        assertTrue("nothing is added to the visible shared folder", phoneFolder.listFiles()!!.none { it.name.startsWith("Jaettu teksti") && it.readText().contains("pulla") })
    }

    private fun open(tasks: io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore?) = tasks?.board?.lists?.flatMap { list -> list.tasks.filter { !it.done } } ?: emptyList()
    private fun phoneTasks() = open(NodeHolder.node!!.tasks).map { it.text }
    private fun pcTasks() = open(computer!!.tasks).map { it.text }

    @Test
    fun t16g_tasksAreWrittenTickedEditedAndDragged() {
        waitUntilConnected()
        val store = NodeHolder.node!!.tasks
        assertTrue("a phone where nothing has been done yet", store.board.isEmpty)
        openApp(Tab.TASKS).use {
            val field = "Lisää tehtävä listaan Tehtävät"
            press(field)
            screen.onNodeWithContentDescription(field).performTextInput("Maito @huomenna 9:00")
            screen.onNodeWithContentDescription(field).performImeAction()
            waitWithScreen("the task on the computer") { open(computer!!.tasks).any { it.text == "Maito" && it.time?.hour == 9 } }
            // The field is ready for the next one at once, also with a keyboard that writes a line break.
            for (text in listOf("Leipä", "Voi", "Juusto")) {
                waitForPicture(field)
                screen.waitForIdle()
                screen.onNodeWithContentDescription(field).assertIsFocused()
                screen.onNodeWithContentDescription(field).performTextInput(text + "\n")
            }
            waitWithScreen("all on the computer, the newest on top") { pcTasks() == listOf("Juusto", "Voi", "Leipä", "Maito") }

            // A press elsewhere closes the keyboard, and the whole list is in sight again.
            screen.onNodeWithText("Tehtävät 4").performClick()
            screen.waitForIdle()
            val stillThere = androidx.compose.ui.test.isFocused().and(androidx.compose.ui.test.hasContentDescription(field))
            assertTrue("the field lets the keyboard go", screen.onAllNodes(stillThere).fetchSemanticsNodes().isEmpty())
            press("Merkitse valmiiksi: Maito")
            waitWithScreen("the finished task on the computer") { pcTasks() == listOf("Juusto", "Voi", "Leipä") }
            waitForText("Valmiit (1)")
            computer!!.tasks.addTask(null, "Kahvi")
            waitForText("Kahvi", seconds = 60)

            // A press on the task opens it for editing.
            screen.onNodeWithText("Kahvi").performClick()
            waitForPicture("Tehtävän teksti")
            screen.onNodeWithContentDescription("Tehtävän teksti").performTextReplacement("Kahvi ja tee")
            waitForText("Kiinnitä")
            screen.onNodeWithText("Kiinnitä").performClick()
            waitWithScreen("the edited and pinned task on the computer") { open(computer!!.tasks).any { it.text == "Kahvi ja tee" && it.pinned } }

            // Held for a moment and dragged above another one.
            waitForText("Leipä")
            screen.waitForIdle()
            fun place(text: String) = screen.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
            val up = place("Juusto").top - place("Leipä").center.y - 10
            screen.onNodeWithText("Leipä").performTouchInput {
                down(center)
                advanceEventTime(700)
                repeat(10) { moveBy(Offset(0f, up / 10), 40) }
                advanceEventTime(200)
                up()
            }
            waitWithScreen("the new order on both") { phoneTasks() == listOf("Kahvi ja tee", "Leipä", "Juusto", "Voi") && pcTasks() == phoneTasks() }
            assertNull("the drag did not open the task", AppUi.nav.tasks!!.let { if (screen.onAllNodesWithContentDescription("Tehtävän teksti").fetchSemanticsNodes().isEmpty()) null else it })

            // Half-written text is there after the app has been left and the phone turned.
            press(field)
            screen.onNodeWithContentDescription(field).performTextInput("kesken")
            it.recreate()
            waitForText("kesken")
            screen.onNodeWithContentDescription(field).performTextReplacement("")

            // The other places of the tasks.
            press("Näytä kalenteri")
            waitForText("Näytä seuraavat 2 viikkoa")
            press("Näytä listat")
            waitForPicture("Näkymä Päänäkymä. Vaihda näkymää")
        }
        assertTrue("tasks are not listed as files", NodeHolder.activityLines().none { it.contains(".tehtavat") })
        assertTrue("earlier versions do not go to the trash", NodeHolder.node!!.engine.trashItems().none { it.originalPath.contains(".tehtavat") })
        waitFor("both to be done") { bothIdle() }
        assertEquals("one hidden file from each device", 2, File(phoneFolder, ".tehtavat").list()!!.size)
    }

    @Test
    fun t16gb_keyboardThatGoesOnAfterEnterAddsTheTaskOnce() {
        waitUntilConnected()
        openApp(Tab.TASKS).use {
            val field = "Lisää tehtävä listaan Tehtävät"
            press(field)
            screen.waitForIdle()
            screen.onNodeWithContentDescription(field).assertIsFocused()
            it.keyboard {
                commitText("Rusinat\n", 1)
                finishComposingText()
            }
            assertEquals("added once", 1, phoneTasks().count { text -> text == "Rusinat" })
            it.keyboard {
                commitText("Sokeri\n", 1)
                commitText("Ma", 1)
            }
            assertEquals("added once", 1, phoneTasks().count { text -> text == "Sokeri" })
            val left = screen.onNodeWithContentDescription(field).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
            assertEquals("only the new word is in the field", "Ma", left)
            screen.onNodeWithContentDescription(field).performTextReplacement("")
        }
        val store = NodeHolder.node!!.tasks
        open(store).filter { task -> task.text == "Rusinat" || task.text == "Sokeri" }.forEach { task -> store.deleteTask(task.id) }
    }

    @Test
    fun t16h_tasksWidgetListsTasksAndFinishesThem() {
        waitUntilConnected()
        val store = NodeHolder.node!!.tasks
        store.addTask(null, "Vanhin @1.1.2026")
        store.addTask(null, "Kuitattava @tänään")
        val rows = TaskRows(app)
        rows.onDataSetChanged()
        assertEquals(phoneTasks().size, rows.count)
        val parent = android.widget.FrameLayout(app)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            // Android refuses here if the widget uses something that is not allowed on the home screen.
            assertNotNull(TasksWidget.views(app).apply(app, parent).findViewById<android.view.View>(R.id.widget_new))
            fun text(row: Int) = rows.getViewAt(row)!!.apply(app, parent).findViewById<android.widget.TextView>(R.id.task_text).text.toString()
            assertEquals("the most urgent first", listOf("Vanhin", "Kuitattava"), listOf(text(0), text(1)))
        }
        val id = open(store).first { it.text == "Kuitattava" }.id
        val finish = Intent(app, TaskActivity::class.java).putExtra(MainActivity.EXTRA_TASK, id).putExtra(TaskActivity.EXTRA_FINISH, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(finish)
        waitFor("the task to be finished on both") { store.board.task(id)!!.done && computer!!.tasks.board.task(id)?.done == true }
        app.startActivity(finish) // the row was still there: nothing is brought back
        Thread.sleep(2_000)
        assertTrue(store.board.task(id)!!.done)

        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_TASK).putExtra(MainActivity.EXTRA_TASK, open(store).first { it.text == "Voi" }.id)).use {
            waitForText("Voi")
        }
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_NEW_TASK)).use {
            waitForPicture("Lisää tehtävä listaan Tehtävät")
            screen.waitForIdle()
            screen.onNodeWithContentDescription("Lisää tehtävä listaan Tehtävät").assertIsFocused()
        }
    }

    @Test
    fun t16i_aTaskWithATimeRemindsAndIsFinishedFromTheReminder() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val store = NodeHolder.node!!.tasks
        val at = java.time.LocalDateTime.now().plusSeconds(75).withSecond(0).withNano(0)
        val task = store.addTask(null, "Muista tämä")!!
        store.schedule(task.id, at.toLocalDate(), at.toLocalTime(), null)
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        fun shown() = manager.activeNotifications.firstOrNull { it.tag == "task:${task.id}" }?.notification
        assertNull(shown())
        waitFor("the reminder", seconds = 150) { shown() != null }
        assertFalse("not before its time", java.time.LocalDateTime.now().isBefore(at))
        assertEquals("Muista tämä", shown()!!.extras.getString(android.app.Notification.EXTRA_TITLE))
        shown()!!.actions.single().actionIntent.send()
        waitFor("the task to be finished and the reminder to go") { store.board.task(task.id)!!.done && shown() == null }
    }

    @Test
    fun t17_unpairingStopsTheConnection() {
        NodeHolder.node!!.unpair()
        waitFor("the phone to be unpaired") { NodeHolder.node!!.linkState == LinkState.NOT_PAIRED }
        pcWrite("parituksen jälkeen.txt", "ei saa siirtyä")
        Thread.sleep(5_000)
        assertNull(phoneRead("parituksen jälkeen.txt"))
    }

    @Test
    fun t17b_eventsCanBeRemovedOneByOneAndAllAtOnce() {
        // After unpairing nothing new arrives that could slip in between. Two known lines go on top.
        NodeHolder.activity.add("Testirivi ensimmäinen")
        NodeHolder.activity.add("Testirivi toinen")
        val before = NodeHolder.activity.entries().size
        openApp(Tab.HOME).use {
            waitForTextWith("Testirivi toinen")
            // The newest line is the first one with a delete button.
            screen.onAllNodesWithContentDescription("Poista tapahtuma")[0].performScrollTo().performClick()
            waitFor("the line to be removed") { NodeHolder.activityLines().none { it.endsWith("Testirivi toinen") } }
            assertEquals(before - 1, NodeHolder.activity.entries().size)
            assertTrue(NodeHolder.activityLines().any { it.endsWith("Testirivi ensimmäinen") })
            screen.waitUntil(10_000) { screen.onAllNodesWithText("Testirivi toinen", substring = true).fetchSemanticsNodes().isEmpty() }

            screen.onNodeWithText("Tyhjennä tapahtumat").performScrollTo().performClick()
            waitFor("the list to be empty") { NodeHolder.activity.entries().isEmpty() }
            waitForText("Ei vielä tapahtumia.")
        }
    }
}
