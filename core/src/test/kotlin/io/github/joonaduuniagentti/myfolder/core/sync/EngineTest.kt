package io.github.joonaduuniagentti.myfolder.core.sync

import java.nio.file.Files
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngineTest {
    private fun rig(test: Rig.() -> Unit) = Rig().use { it.test() }

    @Test
    fun newFilesTravelBothWays() = rig {
        a.write("from-pc.txt", "hello from the computer")
        b.write("photos/from-phone.jpg", "hello from the phone")
        connect()
        settle()
        assertEquals("hello from the computer", b.read("from-pc.txt"))
        assertEquals("hello from the phone", a.read("photos/from-phone.jpg"))
    }

    @Test
    fun fileAddedWhileConnectedArrives() = rig {
        connect()
        settle()
        b.write("later.txt", "added later")
        settle()
        assertEquals("added later", a.read("later.txt"))
    }

    @Test
    fun emptyFileAndEmptyDirectorySync() = rig {
        a.write("empty.txt", "")
        a.mkdir("empty-dir/inner")
        connect()
        settle()
        assertEquals("", b.read("empty.txt"))
        assertTrue(Files.isDirectory(b.file("empty-dir/inner")))
    }

    @Test
    fun editReplacesFileAndOldVersionGoesToTrash() = rig {
        a.write("doc.txt", "version 1")
        connect()
        settle()
        a.write("doc.txt", "version 2 is longer")
        settle()
        assertEquals("version 2 is longer", b.read("doc.txt"))
        assertEquals(listOf("version 1"), b.trash())
        assertTrue(a.trash().isEmpty(), "the editing device has nothing to keep")
    }

    @Test
    fun deletionMovesTheOtherCopyToTrash() = rig {
        a.write("gone.txt", "to be deleted")
        a.write("stays.txt", "stays")
        connect()
        settle()
        b.delete("gone.txt")
        settle()
        assertFalse(a.exists("gone.txt"))
        assertEquals("stays", a.read("stays.txt"))
        assertEquals(listOf("to be deleted"), a.trash())
    }

    @Test
    fun renameIsNotADeletionOfContent() = rig {
        a.write("old-name.txt", "same content")
        connect()
        settle()
        a.move("old-name.txt", "sub/new-name.txt")
        settle()
        assertFalse(b.exists("old-name.txt"))
        assertEquals("same content", b.read("sub/new-name.txt"))
        assertTrue(b.trash().isEmpty(), "a renamed file must not linger in the trash")
    }

    @Test
    fun directoryDeletionRemovesItOnTheOtherSide() = rig {
        a.write("album/1.jpg", "one")
        a.write("album/deep/2.jpg", "two")
        connect()
        settle()
        b.delete("album")
        settle()
        assertFalse(a.exists("album"))
        assertEquals(setOf("one", "two"), a.trash().toSet())
    }

    @Test
    fun directoryDeletionKeepsNewLocalFiles() = rig {
        a.write("album/1.jpg", "one")
        connect()
        settle()
        disconnect()
        b.delete("album")
        a.write("album/new.jpg", "added meanwhile")
        connect()
        settle()
        assertEquals("added meanwhile", b.read("album/new.jpg"))
        assertEquals("added meanwhile", a.read("album/new.jpg"))
        assertFalse(a.exists("album/1.jpg"))
    }

    @Test
    fun fileAddedToADirectoryTheOtherSideDeletedBringsTheDirectoryBack() = rig {
        a.mkdir("album")
        connect()
        settle()
        disconnect()
        b.delete("album")
        b.engine.scan()
        a.write("album/new.jpg", "added on A")
        a.engine.scan()
        a.delete("album/new.jpg") // and removed again before the devices meet
        connect()
        settle()
        assertEquals(a.tree(), b.tree())
    }

    @Test
    fun editsOnBothSidesKeepBothVersions() = rig {
        a.write("notes.txt", "original")
        connect()
        settle()
        disconnect()
        a.write("notes.txt", "edited on the computer")
        b.write("notes.txt", "edited on the phone, later")
        connect()
        settle()
        // The later edit keeps the name; the earlier one is kept as a conflict copy on both devices.
        assertEquals("edited on the phone, later", a.read("notes.txt"))
        val copies = a.tree().filterKeys { it.contains("ristiriita") }
        assertEquals(1, copies.size, "exactly one conflict copy: ${a.tree().keys}")
        assertEquals("edited on the computer", copies.values.single())
        assertTrue(copies.keys.single().endsWith("tietokone).txt"), copies.keys.single())
        assertEquals(a.tree(), b.tree())
    }

    @Test
    fun sameEditOnBothSidesIsNotAConflict() = rig {
        a.write("same.txt", "v1")
        connect()
        settle()
        disconnect()
        a.write("same.txt", "identical edit")
        b.write("same.txt", "identical edit")
        connect()
        settle()
        assertEquals(setOf("same.txt"), a.tree().keys)
        assertTrue(a.trash().isEmpty() && b.trash().isEmpty())
    }

    @Test
    fun editBeatsDeletion() = rig {
        a.write("report.txt", "v1")
        connect()
        settle()
        disconnect()
        a.delete("report.txt")
        b.write("report.txt", "v2, edited while the other side deleted")
        connect()
        settle()
        assertEquals("v2, edited while the other side deleted", a.read("report.txt"))
        assertEquals("v2, edited while the other side deleted", b.read("report.txt"))
    }

    @Test
    fun firstSyncMergesTwoExistingFolders() = rig {
        a.write("only-a.txt", "a")
        b.write("only-b.txt", "b")
        a.write("both-same.txt", "same on both")
        b.write("both-same.txt", "same on both")
        a.write("both-differ.txt", "computer version")
        b.write("both-differ.txt", "phone version, later")
        connect()
        settle()
        val tree = a.tree()
        assertEquals("a", tree["only-a.txt"])
        assertEquals("b", tree["only-b.txt"])
        assertEquals("same on both", tree["both-same.txt"])
        assertEquals("phone version, later", tree["both-differ.txt"])
        assertTrue(tree.values.contains("computer version"), "the other version must survive as a copy")
        assertEquals(5, tree.size)
        assertTrue(a.trash().isEmpty() && b.trash().isEmpty(), "merging deletes nothing")
    }

    @Test
    fun lostIndexNeverCausesDeletion() = rig {
        a.write("keep.txt", "precious")
        a.write("deleted-on-a.txt", "deleted on A while B was away")
        connect()
        settle()
        disconnect()
        a.delete("deleted-on-a.txt")
        a.engine.scan()
        b.restart(loseIndex = true) // B's app data is wiped; its files remain
        connect()
        settle()
        assertEquals("precious", a.read("keep.txt"))
        assertEquals("precious", b.read("keep.txt"))
        // B no longer knows it once agreed to this file, so the file comes back instead of being deleted.
        assertEquals("deleted on A while B was away", a.read("deleted-on-a.txt"))
        assertTrue(b.trash().isEmpty())
    }

    @Test
    fun renamedOrMissingFolderIsNotReadAsEverythingDeleted() = rig {
        a.write("holiday.jpg", "holiday photo")
        a.write("docs/report.txt", "important report")
        connect()
        settle()
        disconnect()
        // With the app closed, the user renames the shared folder on A. On the next start the
        // app finds no folder (or, below, an empty new one) where its index says there are files.
        a.engine.close()
        val moved = a.root.resolveSibling("shared-renamed")
        Files.move(a.root, moved)
        a.restart()
        assertNotNull(a.engine.folderProblem())
        assertFalse(Files.exists(a.root), "the app must not recreate the folder on its own")
        // The app shows the problem at once, before any connection or scan.
        assertEquals(ProblemKind.FOLDER_MISSING, a.engine.problems().single().kind)
        assertEquals(1, a.engine.status().problemCount)

        Files.createDirectories(a.root) // the user makes a new, empty folder with the old name
        connect()
        a.engine.scan()
        b.engine.scan()
        Thread.sleep(500)
        assertEquals(ProblemKind.FOLDER_MISSING, a.engine.problems().single().kind)
        assertEquals("holiday photo", b.read("holiday.jpg"))
        assertEquals("important report", b.read("docs/report.txt"))
        assertTrue(b.trash().isEmpty(), "nothing may be deleted on the other device")
        disconnect()

        // The user confirms the new folder: it is merged like a first sync, and the files come back.
        a.engine.adoptFolder()
        connect()
        settle()
        assertEquals("holiday photo", a.read("holiday.jpg"))
        assertEquals("important report", a.read("docs/report.txt"))
        assertTrue(b.trash().isEmpty())
    }

    @Test
    fun sendingFilesCountsAsActivityOnTheSendingSide() = rig {
        a.write("video.bin", "x".repeat(200_000))
        connect()
        settle()
        assertEquals("x".repeat(200_000), b.read("video.bin"))
        // A phone that is only sending must still know that it is busy (to stay awake).
        assertTrue(a.engine.status().sending)
        assertTrue(a.engine.status().transferring)
        assertFalse(b.engine.status().sending)
    }

    @Test
    fun trashingAFileUnderANameThatWasAFileEarlierTheSameDay() = rig {
        a.write("foo", "foo was a file")
        connect()
        settle()
        a.delete("foo")
        settle()
        a.write("foo/bar.txt", "now foo is a folder")
        settle()
        a.delete("foo/bar.txt")
        settle() // B has to trash foo/bar.txt although its trash already holds a file named foo
        assertFalse(Files.exists(b.root.resolve("foo/bar.txt")))
        assertEquals(setOf("foo was a file", "now foo is a folder"), b.trash().toSet())
    }

    @Test
    fun aFileInTheWayOfAFolderIsReportedWithoutDownloading() = rig {
        a.write("a", "a is a file here")
        b.write("a/video.bin", "v".repeat(50_000))
        connect()
        a.engine.scan()
        b.engine.scan()
        waitUntil("the conflict to be reported") { a.engine.problems().any { it.kind == ProblemKind.TYPE_CONFLICT } }
        Thread.sleep(300) // time for a download that must not happen
        assertTrue(a.engine.problems().any { it.kind == ProblemKind.TYPE_CONFLICT })
        // Nothing was fetched for a file that could never be put in place.
        val tmp = a.root.resolve(".myfolder/tmp")
        assertTrue(!Files.exists(tmp) || Files.list(tmp).use { it.count() } == 0L)
        assertEquals("a is a file here", a.read("a"))
    }

    @Test
    fun missingRecordOfTheFolderDoesNotMakeAnyFolderAcceptable() = rig {
        a.write("t.txt", "keep me")
        connect()
        settle()
        disconnect()
        a.engine.close()
        // The app's own note of which folder it uses is lost, and another folder is in place.
        Files.delete(a.state.resolve("folder-id"))
        Files.move(a.root, a.root.resolveSibling("moved-away"))
        Files.createDirectories(a.root)
        a.restart()
        assertNotNull(a.engine.folderProblem())
        connect()
        a.engine.scan()
        b.engine.scan()
        Thread.sleep(500)
        assertEquals("keep me", b.read("t.txt"))
        assertTrue(b.trash().isEmpty())
    }

    @Test
    fun anEmptySharedFolderIsNotSilentlyReplacedByAnotherFolder() = rig {
        connect()
        settle() // both folders exist, are marked, and are empty
        disconnect()
        a.engine.close()
        Files.move(a.root, a.root.resolveSibling("moved-away"))
        Files.createDirectories(a.root)
        Files.write(a.root.resolve("unexpected.txt"), "from some other folder".toByteArray())
        a.restart()
        assertNotNull(a.engine.folderProblem())
        connect()
        a.engine.scan()
        b.engine.scan()
        Thread.sleep(500)
        assertNull(b.read("unexpected.txt"))
    }

    @Test
    fun folderSwappedDuringASessionReceivesNothing() = rig {
        a.write("t.txt", "one")
        connect()
        settle()
        // While both apps run and are connected, A's folder is moved away and another put in its place.
        Files.move(a.root, a.root.resolveSibling("moved-away"))
        Files.createDirectories(a.root)
        b.write("extra.txt", "sent after the swap")
        b.engine.scan()
        Thread.sleep(1_500)
        assertFalse(Files.exists(a.root.resolve("extra.txt")), "a file was written into a folder that is not the shared folder")
        assertFalse(Files.exists(a.root.resolve(".myfolder")), "the replacement folder must stay untouched")
        assertNotNull(a.engine.folderProblem())
        assertEquals("one", b.read("t.txt"))
        assertTrue(b.trash().isEmpty())
    }

    @Test
    fun cleanupLeavesAForeignFolderAlone() = rig {
        a.write("t.txt", "one")
        connect()
        settle()
        disconnect()
        a.engine.close()
        Files.move(a.root, a.root.resolveSibling("moved-away"))
        // In its place: another MyFolder folder, with old temporary and trashed files of its own.
        val old = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 90L * 24 * 3600 * 1000)
        val tmp = a.root.resolve(".myfolder/tmp/other.part")
        val trashed = a.root.resolve(".myfolder/trash/2020-01-01/old.txt")
        for (file in listOf(tmp, trashed)) {
            Files.createDirectories(file.parent)
            Files.write(file, "not ours to delete".toByteArray())
            Files.setLastModifiedTime(file, old)
        }
        a.restart()
        Thread.sleep(500) // the cleanup runs when the engine starts
        assertNotNull(a.engine.folderProblem())
        assertTrue(Files.exists(tmp))
        assertTrue(Files.exists(trashed))
    }

    @Test
    fun sameVersionWithDifferentContentKeepsBothContents() = rig {
        a.write("t.txt", "first")
        connect()
        settle()
        disconnect()
        a.engine.close()
        val journal = a.state.resolve("index.journal")
        val saved = Files.readAllBytes(journal)
        a.restart()
        a.write("t.txt", "second")
        connect()
        settle()
        assertEquals("second", b.read("t.txt"))
        disconnect()
        // A's index is put back from an older copy; its next edit reuses a version number B has seen.
        a.engine.close()
        Files.write(journal, saved)
        a.restart()
        a.write("t.txt", "third")
        connect()
        settle()
        assertEquals(a.read("t.txt"), b.read("t.txt"))
        val everything = a.tree().values.toSet()
        assertTrue("second" in everything && "third" in everything, "both contents must survive: $everything")
        assertEquals(a.tree(), b.tree())
    }

    @Test
    fun hiddenFolderOfAnOldSharedFolderIsNotSynced() = rig {
        a.write("old/photo.jpg", "a normal file")
        a.write("old/.myfolder/trash/2026-01-01/deleted.txt", "old rubbish")
        a.write("old/.myfolder/folder-id", "0123456789abcdef")
        connect()
        a.engine.scan()
        val deadline = System.currentTimeMillis() + 10_000
        while (b.read("old/photo.jpg") == null && System.currentTimeMillis() < deadline) Thread.sleep(50)
        Thread.sleep(500) // time for anything else that would be sent
        assertEquals("a normal file", b.read("old/photo.jpg"))
        assertFalse(Files.exists(b.root.resolve("old/.myfolder")))
    }

    @Test
    fun deletedFolderWithAHiddenFolderInsideStaysDeleted() = rig {
        a.write("old/photo.jpg", "a normal file")
        connect()
        settle()
        // B's copy of the folder holds an old shared folder's hidden data, which is never synced.
        Files.createDirectories(b.root.resolve("old/.myfolder/trash"))
        Files.write(b.root.resolve("old/.myfolder/folder-id"), "0123456789abcdef".toByteArray())
        a.delete("old")
        settle()
        Thread.sleep(500)
        a.engine.scan()
        b.engine.scan()
        Thread.sleep(500)
        assertFalse(b.exists("old"), "the folder must go to the trash on B")
        assertFalse(a.exists("old"), "the folder must not come back on A")
    }

    @Test
    fun adoptingAFolderDuringASessionStartsACleanExchange() = rig {
        a.write("one.txt", "one")
        a.write("two.txt", "two")
        connect()
        settle()
        Files.move(a.root, a.root.resolveSibling("moved-away"))
        a.engine.scan()
        assertNotNull(a.engine.folderProblem())
        a.engine.adoptFolder() // the user accepts a new, empty folder while still connected
        assertNull(a.engine.folderProblem())
        disconnect()
        connect()
        settle()
        assertEquals("one", a.read("one.txt"))
        assertEquals("two", a.read("two.txt"))
        assertTrue(b.trash().isEmpty())
        assertFalse(a.engine.status().checking)
    }

    @Test
    fun folderCheckForTheShareTarget() {
        val base = Files.createTempDirectory("myfolder-check")
        val root = Files.createDirectories(base.resolve("shared"))
        val state = Files.createDirectories(base.resolve("state"))
        assertTrue(FolderCheck.matches(root, state)) // first use: nothing chosen yet
        Files.write(state.resolve("index.journal"), ByteArray(4))
        assertFalse(FolderCheck.matches(root, state), "an index without a record of its folder accepts no folder")
        Files.write(state.resolve("folder-id"), "0123456789abcdef".toByteArray())
        assertFalse(FolderCheck.matches(root, state))
        Files.createDirectories(root.resolve(".myfolder"))
        Files.write(root.resolve(".myfolder/folder-id"), "0123456789abcdef".toByteArray())
        assertTrue(FolderCheck.matches(root, state))
        FileOps.deleteTree(base)
    }

    @Test
    fun trashCanBeListedAndItemsDeletedOneByOne() = rig {
        a.write("video.bin", "v".repeat(5_000))
        a.write("Kuvat/kuva.jpg", "kuva")
        a.write("muistio.txt", "muistio")
        connect()
        settle()
        assertEquals(TrashStats(0, 0), b.engine.trashStats())
        a.delete("video.bin")
        a.delete("Kuvat/kuva.jpg")
        settle()
        val items = b.engine.trashItems()
        assertEquals(setOf("video.bin", "Kuvat/kuva.jpg"), items.map { it.originalPath }.toSet())
        assertEquals(5_000L, items.single { it.name == "video.bin" }.size)
        assertEquals(TrashStats(2, 5_004), b.engine.trashStats())

        assertEquals(1, b.engine.deleteFromTrash(listOf(items.single { it.name == "video.bin" }.id)))
        assertEquals(listOf("Kuvat/kuva.jpg"), b.engine.trashItems().map { it.originalPath })
        assertEquals(TrashStats(1, 4), b.engine.trashStats())
        // Deleting from the trash is local housekeeping: the folders themselves do not change.
        settle()
        assertEquals("muistio", a.read("muistio.txt"))
        assertEquals("muistio", b.read("muistio.txt"))
        assertFalse(a.exists("video.bin"))

        b.engine.emptyTrash()
        assertTrue(b.engine.trashItems().isEmpty())
        assertEquals(TrashStats(0, 0), b.engine.trashStats())
        assertTrue(b.trash().isEmpty())
    }

    @Test
    fun fileRestoredFromTheTrashComesBackOnBothDevices() = rig {
        a.write("Asiakirjat/raportti.txt", "tärkeä raportti")
        connect()
        settle()
        a.delete("Asiakirjat/raportti.txt")
        settle()
        assertNull(b.read("Asiakirjat/raportti.txt"))
        val item = b.engine.trashItems().single()
        assertEquals("Asiakirjat/raportti.txt", b.engine.restoreFromTrash(item.id))
        settle()
        assertEquals("tärkeä raportti", b.read("Asiakirjat/raportti.txt"))
        assertEquals("tärkeä raportti", a.read("Asiakirjat/raportti.txt"))
        assertTrue(b.engine.trashItems().isEmpty())
    }

    @Test
    fun restoringNextToAFileWithTheSameNameKeepsBoth() = rig {
        a.write("lista.txt", "vanha")
        connect()
        settle()
        a.delete("lista.txt")
        settle()
        a.write("lista.txt", "uusi")
        settle()
        val restored = b.engine.restoreFromTrash(b.engine.trashItems().single { it.name == "lista.txt" }.id)
        assertEquals("lista (2).txt", restored)
        settle()
        assertEquals("uusi", a.read("lista.txt"))
        assertEquals("vanha", a.read("lista (2).txt"))
    }

    @Test
    fun trashIdsCannotReachOutsideTheTrash() = rig {
        a.write("oikea.txt", "ei saa kadota")
        connect()
        settle()
        for (id in listOf("../../oikea.txt", "../tmp/x", "2026-01-01/../../../oikea.txt", "", "/", ".")) {
            assertEquals(0, b.engine.deleteFromTrash(listOf(id)), id)
            assertFailsWith<java.io.IOException> { b.engine.restoreFromTrash(id) }
        }
        assertEquals("ei saa kadota", b.read("oikea.txt"))
        assertEquals("2,5 Gt", Format.size(2_684_354_560))
        assertEquals("340 Mt", Format.size(340L shl 20))
        assertEquals("12 kt", Format.size(12_300))
    }

    @Test
    fun trashSizeLimitDeletesTheOldestFirstAndSurvivesARestart() = rig {
        a.write("one.bin", "1".repeat(4_000))
        a.write("two.bin", "2".repeat(4_000))
        a.write("keep.txt", "keep")
        connect()
        settle()
        b.engine.setTrashPolicy(TrashPolicy(days = 7, maxBytes = 5_000))
        a.delete("one.bin")
        settle()
        assertEquals(TrashStats(1, 4_000), b.engine.trashStats()) // fits the limit
        a.delete("two.bin")
        settle()
        b.engine.scan()
        // Both together are over the limit: one of them had to go, and the trash fits again.
        assertEquals(TrashStats(1, 4_000), b.engine.trashStats())
        assertEquals("keep", b.read("keep.txt"))

        disconnect()
        b.restart()
        assertEquals(TrashPolicy(7, 5_000), b.engine.trashPolicy())
        // Lowering the limit tidies up at once; 0 would mean "no limit".
        b.engine.setTrashPolicy(TrashPolicy(days = 7, maxBytes = 1_000))
        assertEquals(TrashStats(0, 0), b.engine.trashStats())
        assertEquals(TrashPolicy(30, 0), a.engine.trashPolicy()) // the other device has its own setting
    }

    @Test
    fun storageSummaryCountsFolderTrashAndUnfinishedTransfers() = rig {
        a.write("one.bin", "1".repeat(3_000))
        a.write("Kuvat/two.bin", "2".repeat(2_000))
        connect()
        settle()
        var info = b.engine.storage()
        assertEquals(2, info.sharedFiles)
        assertEquals(5_000L, info.sharedBytes)
        assertEquals(TrashStats(0, 0), info.trash)
        assertEquals(0, info.unfinishedFiles)
        assertTrue(info.freeBytes > 0)

        a.delete("one.bin")
        settle()
        // A transfer that was cut off, and a share-menu copy that is still being written.
        val cut = b.tempFile("0f".repeat(32) + ".part")
        Files.createDirectories(cut.parent)
        Files.write(cut, ByteArray(700))
        val importing = b.tempFile("share-123.part")
        Files.write(importing, ByteArray(50))
        Files.setLastModifiedTime(importing, java.nio.file.attribute.FileTime.fromMillis(b.engine.config.clock()))

        info = b.engine.storage()
        assertEquals(1, info.sharedFiles)
        assertEquals(2_000L, info.sharedBytes)
        assertEquals(TrashStats(1, 3_000), info.trash)
        // The share-menu copy in progress is not an unfinished transfer.
        assertEquals(1, info.unfinishedFiles)
        assertEquals(700L, info.unfinishedBytes)

        assertTrue(b.engine.deleteUnfinished())
        assertFalse(Files.exists(cut))
        assertTrue(Files.exists(importing), "a share-menu copy in progress must be left alone")
        assertEquals("2".repeat(2_000), b.read("Kuvat/two.bin"))
    }

    /** Both devices edit the same file while apart; B's edit is the later one and keeps the name. */
    private fun Rig.makeConflict(path: String = "Tyot/raportti.txt") {
        a.write(path, "alku")
        connect()
        settle()
        disconnect()
        a.write(path, "A:n versio")
        b.write(path, "B:n versio")
        connect()
        settle()
        assertEquals("B:n versio", a.read(path))
    }

    @Test
    fun conflictsAreListedOnBothDevicesAndTheCopyCanBeChosen() = rig {
        makeConflict()
        val onA = a.engine.conflicts().single()
        val onB = b.engine.conflicts().single()
        assertEquals(onA, onB)
        assertEquals("Tyot/raportti.txt", onA.originalPath)
        assertTrue(onA.originalExists)
        assertEquals("tietokone", onA.copyDevice)
        assertEquals("A:n versio", a.read(onA.copyPath))

        b.engine.resolveConflict(onB.copyPath, ConflictChoice.KEEP_COPY)
        settle()
        assertEquals("A:n versio", a.read("Tyot/raportti.txt"))
        assertEquals("A:n versio", b.read("Tyot/raportti.txt"))
        assertFalse(a.exists(onA.copyPath))
        assertTrue(a.engine.conflicts().isEmpty() && b.engine.conflicts().isEmpty())
        assertTrue(b.trash().contains("B:n versio")) // the version that lost is in the trash, not gone
    }

    @Test
    fun aConflictCanBeSettledByKeepingTheFileOrBoth() = rig {
        makeConflict("a.txt")
        a.engine.resolveConflict(a.engine.conflicts().single().copyPath, ConflictChoice.KEEP_ORIGINAL)
        settle()
        assertEquals("B:n versio", b.read("a.txt"))
        assertEquals(setOf("a.txt"), b.tree().keys)
        assertTrue(a.engine.conflicts().isEmpty())

        disconnect()
        a.write("a.txt", "A taas")
        b.write("a.txt", "B taas")
        connect()
        settle()
        b.engine.resolveConflict(b.engine.conflicts().single().copyPath, ConflictChoice.KEEP_BOTH)
        settle()
        assertEquals(mapOf("a.txt" to "B taas", "a (2).txt" to "A taas"), a.tree())
        assertEquals(a.tree(), b.tree())
        assertTrue(b.engine.conflicts().isEmpty())
        assertFailsWith<java.io.IOException> { b.engine.resolveConflict("a.txt", ConflictChoice.KEEP_COPY) }
    }

    private fun massRig(block: Rig.() -> Unit) = Rig(massDeleteMinFiles = 5).use(block)

    @Test
    fun aLargeDeletionWaitsUntilTheUserConfirmsIt() = massRig {
        for (i in 1..8) a.write("Kuvat/kuva$i.jpg", "kuva $i")
        a.write("muistio.txt", "muistio")
        connect()
        settle()
        for (i in 1..8) a.delete("Kuvat/kuva$i.jpg")
        a.engine.scan()
        Thread.sleep(300)
        val held = assertNotNull(a.engine.massDeletion())
        assertEquals(8, held.files)
        assertTrue(a.engine.problems().any { it.kind == ProblemKind.MASS_DELETE })
        assertEquals("kuva 1", b.read("Kuvat/kuva1.jpg")) // nothing was deleted on the other device

        // Other changes still go through while the deletion waits.
        a.write("uusi.txt", "uusi")
        a.engine.scan()
        waitUntil("the new file arrives") { b.exists("uusi.txt") }
        assertNotNull(a.engine.massDeletion())

        a.engine.confirmMassDeletion()
        settle()
        assertNull(a.engine.massDeletion())
        assertFalse(b.exists("Kuvat/kuva1.jpg"))
        assertEquals(8, b.trash().size) // and even then they are in the trash, not gone
        assertEquals("muistio", b.read("muistio.txt"))
    }

    @Test
    fun aLargeDeletionCanBeUndoneFromTheOtherDevice() = massRig {
        for (i in 1..8) a.write("Kuvat/kuva$i.jpg", "kuva $i")
        a.write("muistio.txt", "muistio")
        connect()
        settle()
        FileOps.deleteTree(a.file("Kuvat")) // the whole folder vanished, for example moved away by mistake
        a.engine.scan()
        assertEquals(8, assertNotNull(a.engine.massDeletion()).files)

        a.engine.restoreMassDeletion() // ends the connection; the apps reconnect by themselves
        disconnect()
        assertNull(a.engine.massDeletion())
        connect()
        waitUntil("the files are back") { (1..8).all { a.exists("Kuvat/kuva$it.jpg") } }
        settle()
        assertNull(a.engine.massDeletion())
        assertEquals("kuva 5", a.read("Kuvat/kuva5.jpg"))
        assertEquals("kuva 5", b.read("Kuvat/kuva5.jpg"))
        assertTrue(b.trash().isEmpty())
        assertTrue(a.engine.problems().isEmpty(), a.engine.problems().toString())
    }

    /**
     * The connection that ends when the files are asked back knows only a part of what the other
     * device has. A plan made from it at that very moment once recorded the files as deleted.
     */
    @Test
    fun undoingALargeDeletionNeverDeletesFromTheOtherDevice() {
        repeat(6) {
            massRig {
                for (i in 1..8) a.write("Kuvat/kuva$i.jpg", "kuva $i")
                a.write("muistio.txt", "muistio")
                connect()
                settle()
                FileOps.deleteTree(a.file("Kuvat"))
                a.engine.scan()
                b.engine.requestScan() // keeps the connection busy
                a.engine.restoreMassDeletion()
                a.engine.scan()
                assertTrue(a.engine.entries().none { it.deleted }, "recorded as deleted although they were asked back")
                disconnect()
                connect()
                waitUntil("the files are back") { (1..8).all { i -> a.exists("Kuvat/kuva$i.jpg") } }
            }
        }
    }

    @Test
    fun undoingALargeDeletionAlsoWorksWhenTheOtherDeviceConnectsLater() = massRig {
        for (i in 1..6) a.write("kuva$i.jpg", "kuva $i")
        connect()
        settle()
        disconnect()
        for (i in 1..6) a.delete("kuva$i.jpg")
        a.engine.scan()
        assertNotNull(a.engine.massDeletion())
        a.engine.restoreMassDeletion()
        a.restart() // the decision is remembered over a restart
        a.engine.scan()
        assertNull(a.engine.massDeletion())
        connect()
        waitUntil("the files are back") { (1..6).all { a.exists("kuva$it.jpg") } }
        settle()
        assertEquals("kuva 3", b.read("kuva3.jpg"))
    }

    @Test
    fun aLargeDeletionThatArrivesInPiecesIsStoppedOnceThePiecesAddUp() = massRig {
        for (i in 1..12) a.write("kuva$i.jpg", "kuva $i")
        connect()
        settle()
        for (i in 1..3) a.delete("kuva$i.jpg") // a scan happens to run this early in the deletion
        a.engine.scan()
        assertNull(a.engine.massDeletion())
        for (i in 4..6) a.delete("kuva$i.jpg")
        a.engine.scan()
        assertEquals(3, assertNotNull(a.engine.massDeletion()).files)
        // The first piece went through before the size was known; the rest is held back.
        waitUntil("the first piece to be deleted on the other device") { !b.exists("kuva1.jpg") && !b.exists("kuva3.jpg") }
        Thread.sleep(300)
        assertTrue(b.exists("kuva4.jpg") && b.exists("kuva12.jpg"))

        a.engine.confirmMassDeletion()
        settle()
        assertFalse(b.exists("kuva4.jpg"))
        // After the confirmation the count starts over: one more deletion is an ordinary one.
        a.delete("kuva7.jpg")
        a.engine.scan()
        assertNull(a.engine.massDeletion())
        settle()
        assertFalse(b.exists("kuva7.jpg"))
    }

    // ---- a held deletion stays held ----

    @Test
    fun aHeldDeletionStaysHeldWhenNewFilesAppear() = massRig {
        for (i in 1..20) a.write("f$i.txt", "f $i")
        connect()
        settle()
        for (i in 1..5) a.delete("f$i.txt")
        a.engine.scan()
        assertEquals(5, assertNotNull(a.engine.massDeletion()).files)
        // New files, here and from the other device, change the counts but not the decision.
        a.write("uusi-1.txt", "uusi")
        a.write("uusi-2.txt", "uusi")
        b.write("toiselta.txt", "toiselta")
        a.engine.scan()
        b.engine.scan()
        waitUntil("the new files to cross") { b.exists("uusi-2.txt") && a.exists("toiselta.txt") }
        a.engine.scan()
        Thread.sleep(300)
        assertEquals(5, assertNotNull(a.engine.massDeletion()).files)
        assertTrue((1..5).all { b.exists("f$it.txt") }, "nothing may be deleted on the other device without a decision")
    }

    @Test
    fun aHeldDeletionStaysHeldOverTimeAndARestart() = massRig {
        for (i in 1..12) a.write("kuva$i.jpg", "kuva $i")
        connect()
        settle()
        for (i in 1..3) a.delete("kuva$i.jpg")
        a.engine.scan()
        for (i in 4..6) a.delete("kuva$i.jpg")
        a.engine.scan()
        assertEquals(3, assertNotNull(a.engine.massDeletion()).files)
        waitUntil("the first piece to be deleted on the other device") { !b.exists("kuva3.jpg") }

        timeSkewMs += 11 * 60_000L // longer than the window in which pieces are added up
        a.engine.scan()
        Thread.sleep(300)
        assertEquals(3, assertNotNull(a.engine.massDeletion()).files)
        assertTrue(b.exists("kuva4.jpg") && b.exists("kuva6.jpg"))

        disconnect()
        a.restart()
        assertEquals(3, assertNotNull(a.engine.massDeletion(), "still waiting right after a restart").files)
        connect()
        a.engine.scan()
        Thread.sleep(500)
        assertEquals(3, assertNotNull(a.engine.massDeletion()).files)
        assertTrue(b.exists("kuva4.jpg") && b.exists("kuva6.jpg"))

        // Putting the files back by hand ends the wait without a decision.
        for (i in 4..6) a.write("kuva$i.jpg", "kuva $i")
        a.engine.scan()
        assertNull(a.engine.massDeletion())
    }

    @Test
    fun confirmingCoversOnlyTheDeletionThatWasShown() = massRig {
        for (i in 1..20) a.write("f$i.txt", "f $i")
        connect()
        settle()
        for (i in 1..5) a.delete("f$i.txt")
        a.engine.scan()
        assertEquals(5, assertNotNull(a.engine.massDeletion()).files)
        // More files vanish after the question was shown. The answer was not about them.
        for (i in 6..11) a.delete("f$i.txt")
        a.engine.confirmMassDeletion()
        a.engine.scan()
        waitUntil("the confirmed deletion to reach the other device") { (1..5).none { b.exists("f$it.txt") } }
        Thread.sleep(300)
        assertEquals(6, assertNotNull(a.engine.massDeletion()).files)
        assertTrue((6..11).all { b.exists("f$it.txt") })
    }

    @Test
    fun restoringFetchesTheOtherDevicesVersionEvenIfThisOneWasNewer() = massRig {
        for (i in 1..8) a.write("k$i.txt", "k $i")
        connect()
        settle()
        disconnect()
        a.write("k1.txt", "muokattu A:ssa") // an edit the other device never got
        a.engine.scan()
        b.write("k2.txt", "muokattu B:ssä")
        b.engine.scan()
        a.write("k2.txt", "muokattu myös A:ssa") // both edited this one
        a.engine.scan()
        for (i in 1..8) a.delete("k$i.txt")
        a.engine.scan()
        assertEquals(8, assertNotNull(a.engine.massDeletion()).files)
        a.engine.restoreMassDeletion()
        connect()
        waitUntil("all eight files to be back") { (1..8).all { a.exists("k$it.txt") } }
        settle()
        assertEquals("k 1", a.read("k1.txt")) // the version that still existed
        assertEquals("k 1", b.read("k1.txt"))
        assertEquals("muokattu B:ssä", a.read("k2.txt"))
        assertEquals("muokattu B:ssä", b.read("k2.txt"))
        assertTrue(b.trash().isEmpty(), "nothing may be deleted on the device that kept the files: ${b.trash()}")
        assertNull(a.engine.massDeletion())
        assertTrue(a.engine.problems().isEmpty(), a.engine.problems().toString())
    }

    @Test
    fun restoringTellsWhichFilesTheOtherDeviceDidNotHaveAndDoesNotAskAgain() = massRig {
        for (i in 1..3) a.write("vanha$i.txt", "vanha $i")
        connect()
        settle()
        disconnect()
        for (i in 1..6) a.write("uusi$i.txt", "uusi $i") // never reached the other device
        a.engine.scan()
        for (i in 1..3) a.delete("vanha$i.txt")
        for (i in 1..6) a.delete("uusi$i.txt")
        a.engine.scan()
        assertEquals(9, assertNotNull(a.engine.massDeletion()).files)
        a.engine.restoreMassDeletion()
        connect()
        waitUntil("the files the other device has to be back") { (1..3).all { a.exists("vanha$it.txt") } }
        settle()
        assertNull(a.engine.massDeletion(), "the files that cannot be brought back must not raise the question again")
        waitUntil("the six missing files to be reported") { events.count { it.startsWith("A NOT_RESTORED uusi") } == 6 }
        assertEquals(3, a.tree().size)
    }

    @Test
    fun theOtherDeviceHearsOfProblemsAndDoesNotCallItDone() = massRig {
        for (i in 1..8) a.write("f$i.txt", "f $i")
        connect()
        settle()
        waitUntil("both to be done") { b.engine.status().let { it.settled && it.peerSettled == true && it.peerProblems == 0 } }
        for (i in 1..8) a.delete("f$i.txt")
        a.engine.scan()
        assertNotNull(a.engine.massDeletion())
        waitUntil("the other device to hear of the problem") { b.engine.status().peerProblems > 0 }
        val text = Texts.sync(b.engine.status())
        assertTrue(text.contains("toisessa laitteessa on ongelmia"), text)
    }

    @Test
    fun whenBothSayDoneTheFoldersAreTheSame() = rig {
        // Watches the two statuses the whole time through a conflict: whenever both devices
        // say that everything is done on both, the folders must really have the same content.
        val violations = java.util.Collections.synchronizedList(ArrayList<String>())
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        a.write("yhteinen.txt", "alku")
        connect()
        settle()
        disconnect()
        a.write("yhteinen.txt", "A:n versio")
        b.write("yhteinen.txt", "B:n versio")
        val watcher = kotlin.concurrent.thread {
            while (!stop.get()) {
                val sa = a.engine.status()
                val sb = b.engine.status()
                if (sa.settled && sa.peerSettled == true && sb.settled && sb.peerSettled == true) {
                    val ta = a.tree()
                    val tb = b.tree()
                    // Looked at again after reading the folders: the claim must have held throughout.
                    val still = a.engine.status().let { it.settled && it.peerSettled == true } &&
                        b.engine.status().let { it.settled && it.peerSettled == true }
                    if (still && ta != tb) violations += "A=${ta.keys} B=${tb.keys}"
                }
                Thread.sleep(2)
            }
        }
        try {
            connect()
            settle()
            waitUntil("both to say done", 20_000) {
                a.engine.status().let { it.settled && it.peerSettled == true } && b.engine.status().let { it.settled && it.peerSettled == true }
            }
        } finally {
            stop.set(true)
            watcher.join()
        }
        assertTrue(violations.isEmpty(), "both said done while the folders differed: ${violations.take(3)}")
        assertEquals(a.tree(), b.tree())
        assertEquals(2, a.tree().size) // the file and the conflict copy
    }

    @Test
    fun keepingTheCopyWorksAlsoWhenBothVersionsHaveTheSameSizeAndTime() = rig {
        a.write("koodi.txt", "alku")
        connect()
        settle()
        disconnect()
        a.write("koodi.txt", "AAAA")
        b.write("koodi.txt", "BBBB")
        val sameTime = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L)
        Files.setLastModifiedTime(a.file("koodi.txt"), sameTime)
        Files.setLastModifiedTime(b.file("koodi.txt"), sameTime)
        connect()
        settle()
        val winner = a.read("koodi.txt")
        val loser = if (winner == "AAAA") "BBBB" else "AAAA"
        a.engine.resolveConflict(a.engine.conflicts().single().copyPath, ConflictChoice.KEEP_COPY)
        settle()
        assertEquals(loser, a.read("koodi.txt"))
        assertEquals(loser, b.read("koodi.txt"), "the choice must reach the other device")
        assertEquals(setOf("koodi.txt"), a.tree().keys)
        assertTrue(a.engine.conflicts().isEmpty() && b.engine.conflicts().isEmpty())
    }

    @Test
    fun aChoiceThatCannotBeCarriedOutChangesNothing() = rig {
        makeConflict("a.txt")
        val conflict = a.engine.conflicts().single()
        val before = a.tree()
        // The place where the copy is put aside first cannot be used: the choice fails at its first step.
        val tmp = a.file(".myfolder/tmp")
        FileOps.deleteTree(tmp)
        Files.write(tmp, ByteArray(1))
        assertFailsWith<java.io.IOException> { a.engine.resolveConflict(conflict.copyPath, ConflictChoice.KEEP_COPY) }
        assertEquals(before, a.tree())
        Files.delete(tmp)
        settle()
        assertEquals(before, b.tree())
        assertEquals(1, a.engine.conflicts().size)
        // And once it can be done, it is.
        a.engine.resolveConflict(conflict.copyPath, ConflictChoice.KEEP_COPY)
        settle()
        assertEquals("A:n versio", b.read("a.txt"))
    }

    @Test
    fun resolvingManyConflictsIsNotTakenForALargeDeletion() = massRig {
        val names = (1..6).map { "t$it.txt" }
        for (n in names) a.write(n, "alku")
        connect()
        settle()
        disconnect()
        for (n in names) {
            a.write(n, "A $n")
            b.write(n, "B $n")
        }
        connect()
        settle()
        assertEquals(6, a.engine.conflicts().size)
        for (c in a.engine.conflicts()) a.engine.resolveConflict(c.copyPath, ConflictChoice.KEEP_ORIGINAL)
        a.engine.scan()
        assertNull(a.engine.massDeletion())
        settle()
        assertEquals(names.toSet(), b.tree().keys)
    }

    @Test
    fun theTrashLimitRemovesWhatHasBeenThereLongestNotWhatComesFirstInTheAlphabet() = rig {
        a.write("zeta.bin", "z".repeat(4_000))
        a.write("alfa.bin", "a".repeat(4_000))
        connect()
        settle()
        b.engine.setTrashPolicy(TrashPolicy(days = 30, maxBytes = 5_000))
        a.delete("zeta.bin") // into the other device's trash first
        settle()
        timeSkewMs += 5 * 60_000L
        a.delete("alfa.bin") // and this one later
        settle()
        b.engine.scan()
        waitUntil("the trash to fit its limit") { b.engine.trashStats().files == 1 }
        assertEquals(listOf("alfa.bin"), b.engine.trashItems().map { it.name })
    }

    @Test
    fun theTrashLimitWaitsAMomentSoThatARenameCanReuseTheFile() {
        Rig(renameGraceMs = 60_000).use { r ->
            r.a.write("iso.bin", "i".repeat(8_000))
            r.connect()
            r.settle()
            r.b.engine.setTrashPolicy(TrashPolicy(days = 30, maxBytes = 1_000))
            r.a.delete("iso.bin")
            r.settle()
            r.b.engine.scan()
            // Larger than the limit, but only just trashed: still there for a rename to pick up.
            assertEquals(1, r.b.engine.trashItems().size)
            r.timeSkewMs += 61_000
            r.b.engine.scan()
            r.waitUntil("the limit to be applied once the moment has passed") { r.b.engine.trashItems().isEmpty() }
        }
    }

    @Test
    fun aFolderOfTheUsersOwnWithTheOldFallbackNameIsRestoredToItsPlace() = rig {
        a.write("_muut/2026-lasku.pdf", "lasku")
        connect()
        settle()
        a.delete("_muut/2026-lasku.pdf")
        settle()
        val item = b.engine.trashItems().single()
        assertEquals("_muut/2026-lasku.pdf", item.originalPath)
        assertEquals("2026-lasku.pdf", item.name)
        assertEquals("_muut/2026-lasku.pdf", b.engine.restoreFromTrash(item.id))
        assertEquals("lasku", b.read("_muut/2026-lasku.pdf"))
    }

    @Test
    fun speedIsMeasuredSeparatelyForEachDirection() = rig {
        connect()
        settle()
        val big = ByteArray(12 shl 20) { (it * 31).toByte() }
        a.writeBytes("a-iso.bin", big)
        b.writeBytes("b-iso.bin", big.reversedArray())
        val odd = java.util.Collections.synchronizedList(ArrayList<Long>())
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        val watcher = kotlin.concurrent.thread {
            while (!stop.get()) {
                for (engine in listOf(a.engine, b.engine)) {
                    val speed = engine.status().transfer?.bytesPerSecond ?: continue
                    if (speed < 0 || speed > 20L shl 30) odd += speed
                }
                Thread.sleep(5)
            }
        }
        try {
            settle(60_000)
        } finally {
            stop.set(true)
            watcher.join()
        }
        assertTrue(odd.isEmpty(), "impossible speeds: ${odd.take(5)}")
        assertTrue(a.exists("b-iso.bin") && b.exists("a-iso.bin"))
    }

    @Test
    fun theLastTimeInSyncIsRememberedOverARestart() = rig {
        a.write("a.txt", "a")
        connect()
        settle()
        waitUntil("the time to be noted") { a.engine.status().lastSyncedAt > 0 }
        val noted = a.engine.status().lastSyncedAt
        disconnect()
        a.restart()
        assertEquals(noted, a.engine.status().lastSyncedAt)
    }

    @Test
    fun renamingAFolderIsNotALargeDeletion() = massRig {
        for (i in 1..8) a.write("Vanha/kuva$i.jpg", "kuva $i")
        connect()
        settle()
        Files.move(a.file("Vanha"), a.file("Uusi"))
        a.engine.scan()
        assertNull(a.engine.massDeletion())
        settle()
        assertEquals("kuva 2", b.read("Uusi/kuva2.jpg"))
        assertFalse(b.exists("Vanha/kuva2.jpg"))
    }

    @Test
    fun eachDeviceKnowsWhenTheOtherIsDoneToo() = rig {
        a.write("one.txt", "one")
        connect()
        settle()
        waitUntil("both devices report the other as settled") {
            a.engine.status().peerSettled == true && b.engine.status().peerSettled == true
        }
        waitUntil("A itself counts as settled once the sending has ended") { a.engine.status().settled }
        // A new file on A: until B has fetched it, A must not claim that both are done.
        a.write("big.bin", "x".repeat(300_000))
        a.engine.scan()
        settle()
        waitUntil("settled again after the transfer") {
            a.engine.status().peerSettled == true && b.engine.status().peerSettled == true
        }
        assertEquals("x".repeat(300_000), b.read("big.bin"))
    }

    @Test
    fun anOlderAppThatSendsNoStateStillSyncs() {
        Rig(peerFeaturesSeenByA = 1, peerFeaturesSeenByB = 1).use { rig ->
            rig.a.write("one.txt", "one")
            rig.connect()
            rig.settle()
            assertEquals("one", rig.b.read("one.txt"))
            assertNull(rig.a.engine.status().peerSettled) // unknown, not "false"
            assertNull(rig.b.engine.status().peerSettled)
        }
    }

    @Test
    fun damagedIndexDoesNotReuseVersionNumbers() = rig {
        a.write("early.txt", "early")
        connect()
        settle()
        a.write("later.txt", "later v1")
        settle()
        disconnect()
        a.engine.close()
        // The index file loses its last records (a write failed half-way and the app was restarted).
        val journal = a.state.resolve("index.journal")
        val bytes = Files.readAllBytes(journal)
        Files.write(journal, bytes.copyOf(bytes.size - 30))
        a.restart()
        a.write("later.txt", "later v2, written after the damage")
        connect()
        settle()
        // Without care, A would hand out a version number B has already seen, and B would ignore the edit.
        assertEquals("later v2, written after the damage", b.read("later.txt"))
    }

    @Test
    fun restartKeepsTheIndexAndTransfersNothing() = rig {
        a.write("a.txt", "content a")
        b.write("b.txt", "content b")
        connect()
        settle()
        disconnect()
        val before = a.engine.entries().associate { it.path to it.version }
        a.restart()
        b.restart()
        connect()
        settle()
        assertEquals(before, a.engine.entries().associate { it.path to it.version })
        assertTrue(a.trash().isEmpty() && b.trash().isEmpty())
    }

    @Test
    fun changesMadeWhileDisconnectedArriveOnReconnect() = rig {
        connect()
        settle()
        disconnect()
        a.write("offline-a.txt", "written offline on A")
        b.write("dir/offline-b.txt", "written offline on B")
        connect()
        settle()
        assertEquals("written offline on A", b.read("offline-a.txt"))
        assertEquals("written offline on B", a.read("dir/offline-b.txt"))
    }

    @Test
    fun largeFileSpansManyChunks() = rig {
        val bytes = ByteArray(3 * 1024 * 1024 + 12345).also { Random(1).nextBytes(it) }
        a.writeBytes("big.bin", bytes)
        connect()
        settle(60_000)
        assertTrue(bytes.contentEquals(Files.readAllBytes(b.file("big.bin"))))
    }

    @Test
    fun interruptedDownloadContinuesFromThePartialFile() = rig {
        val bytes = ByteArray(2 * 1024 * 1024 + 777).also { Random(2).nextBytes(it) }
        a.writeBytes("big.bin", bytes)
        a.engine.scan()
        val hash = a.engine.entries().single { it.path == "big.bin" }.hash
        // A previous session got the first megabyte before the connection dropped.
        Files.createDirectories(b.tempFile("x").parent)
        Files.write(b.tempFile("$hash.part"), bytes.copyOf(1024 * 1024))
        connect()
        settle(60_000)
        assertTrue(bytes.contentEquals(Files.readAllBytes(b.file("big.bin"))))
    }

    @Test
    fun corruptPartialDownloadIsDetectedAndFetchedAgain() = rig {
        val bytes = ByteArray(1024 * 1024 + 99).also { Random(3).nextBytes(it) }
        a.writeBytes("big.bin", bytes)
        a.engine.scan()
        val hash = a.engine.entries().single { it.path == "big.bin" }.hash
        Files.createDirectories(b.tempFile("x").parent)
        Files.write(b.tempFile("$hash.part"), ByteArray(500_000) { 7 })
        connect()
        settle(60_000)
        assertTrue(bytes.contentEquals(Files.readAllBytes(b.file("big.bin"))))
    }

    @Test
    fun ignoredFilesStayOnTheirDevice() = rig {
        a.write("Thumbs.db", "windows thumbnail cache")
        a.write("~\$report.docx", "office lock file")
        a.write("video.mp4.crdownload", "half a download")
        a.write("real.txt", "real")
        b.write(".trashed-123-photo.jpg", "android media trash")
        connect()
        a.engine.scan()
        b.engine.scan()
        // Waited for, not timed: a loaded machine may need longer than any fixed pause.
        waitUntil("the real file to arrive") { b.read("real.txt") == "real" }
        Thread.sleep(300) // time for anything else that would wrongly be sent
        assertEquals(setOf(".trashed-123-photo.jpg", "real.txt"), b.tree().keys)
        assertEquals(4, a.tree().size)
    }

    @Test
    fun nameThatWindowsCannotStoreIsReportedAndSkipped() = Rig(windowsNamesOnA = true).use { rig ->
        // The test needs a real file with '?' in its name, which only non-Windows hosts can create.
        if (System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)) return@use
        try {
            rig.b.write("what?.txt", "question mark is fine on the phone")
        } catch (_: java.io.IOException) {
            return@use // Android's shared storage refuses such names as well (seen on the emulator)
        }
        rig.b.write("fine.txt", "fine")
        rig.connect()
        rig.a.engine.scan()
        rig.b.engine.scan()
        val deadline = System.currentTimeMillis() + 10_000
        while (rig.a.read("fine.txt") == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("fine", rig.a.read("fine.txt"))
        Thread.sleep(200)
        assertFalse(rig.a.exists("what?.txt"))
        // The phone, where the name can be fixed, reports it too instead of claiming all is well.
        val onPhone = assertNotNull(rig.b.engine.problems().singleOrNull(), rig.b.engine.problems().toString())
        assertEquals(ProblemKind.INVALID_NAME, onPhone.kind)
        assertEquals("what?.txt", onPhone.path)
        val problem = assertNotNull(rig.a.engine.problems().singleOrNull(), rig.a.engine.problems().toString())
        assertEquals(ProblemKind.INVALID_NAME, problem.kind)
        assertEquals("what?.txt", problem.path)
        assertEquals("question mark is fine on the phone", rig.b.read("what?.txt"))
    }

    @Test
    fun localEditMadeDuringSyncIsNotOverwritten() = rig {
        a.write("race.txt", "v1")
        connect()
        settle()
        // B edits, and before B's engine notices, A sends a newer version of the same file.
        b.write("race.txt", "edited on B, not yet scanned")
        a.write("race.txt", "edited on A, arrives first, later time")
        a.engine.scan()
        settle()
        val tree = a.tree()
        assertTrue(tree.values.contains("edited on B, not yet scanned"), "B's unscanned edit must survive: $tree")
        assertTrue(tree.values.contains("edited on A, arrives first, later time"))
        assertNull(b.trash().firstOrNull { it == "edited on B, not yet scanned" })
    }

    @Test
    fun caseOnlyRenameIsFollowed() = rig {
        a.write("Report.TXT", "content")
        connect()
        settle()
        a.move("Report.TXT", "tmp-name")
        a.move("tmp-name", "report.txt")
        settle()
        assertEquals(setOf("report.txt"), b.tree().keys)
        // The index must agree with the disk afterwards, or every later scan would see a "change".
        val versions = a.engine.entries().associate { it.path to it.version }
        a.engine.scan()
        b.engine.scan()
        settle()
        assertEquals(versions, a.engine.entries().associate { it.path to it.version })
        assertEquals(setOf("report.txt"), a.engine.entries().filter { !it.deleted }.map { it.path }.toSet())
        assertEquals(setOf("report.txt"), b.engine.entries().filter { !it.deleted }.map { it.path }.toSet())
    }

    @Test
    fun renamingAFoldersLetterCaseDoesNotTouchTheFilesInside() = rig {
        a.write("Docs/a.txt", "one")
        a.write("Docs/sub/b.txt", "two")
        connect()
        settle()
        val before = a.engine.entries().filter { !it.isDir }.associate { it.key to it.version }
        a.move("Docs", "docs-temporary")
        a.move("docs-temporary", "docs")
        settle()
        repeat(2) {
            a.engine.scan()
            b.engine.scan()
            settle()
        }
        assertEquals(setOf("docs", "docs/a.txt", "docs/sub", "docs/sub/b.txt"), b.tree().keys)
        assertEquals("one", b.read("docs/a.txt"))
        // Only the folder itself changed. The files in it were not read again, re-versioned or re-sent.
        assertEquals(before, a.engine.entries().filter { !it.isDir }.associate { it.key to it.version })
        assertEquals(before, b.engine.entries().filter { !it.isDir }.associate { it.key to it.version })
        assertTrue(b.trash().isEmpty())
    }

    @Test
    fun directoryCaseDifferencesDoNotCauseEndlessChanges() = rig {
        a.write("Docs/a.txt", "from A")
        b.write("docs/b.txt", "from B")
        connect()
        settle()
        val versions = a.engine.entries().associate { it.key to it.version }
        repeat(3) {
            a.engine.scan()
            b.engine.scan()
            settle()
        }
        assertEquals(versions, a.engine.entries().associate { it.key to it.version })
    }
}
