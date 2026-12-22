package io.github.joonaduuniagentti.myfolder.core.sync

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest

/** What the disk says about one path right now. */
class DiskStat(val isFile: Boolean, val isDir: Boolean, val size: Long, val mtime: Long)

object FileOps {
    /** Attributes of [path] without following symbolic links, or null if nothing is there. */
    /**
     * Free space on the disk that holds [path], or [Long.MAX_VALUE] if it cannot be told.
     *
     * Asked through java.io.File on purpose: on Android, `Files.getFileStore` always throws a
     * SecurityException, which would make every incoming file fail on the phone.
     */
    fun usableSpace(path: Path): Long = try {
        val file = path.toFile()
        // A full disk reports 0 free, and so does a path that is not there. The total size tells
        // the two apart: only a real disk has one. A full disk must be reported as full.
        if (file.totalSpace > 0L) file.usableSpace.coerceAtLeast(0L) else Long.MAX_VALUE
    } catch (_: Exception) {
        Long.MAX_VALUE
    }

    /**
     * True if something exists at [path]. Unlike [stat], a path that cannot be examined is
     * not taken for a missing one: that case throws, so the caller stops instead of going on.
     */
    @Throws(IOException::class)
    fun exists(path: Path): Boolean = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        true
    } catch (_: NoSuchFileException) {
        false
    }

    fun stat(path: Path): DiskStat? = try {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        DiskStat(attributes.isRegularFile, attributes.isDirectory, attributes.size(), attributes.lastModifiedTime().toMillis())
    } catch (_: NoSuchFileException) {
        null
    } catch (_: IOException) {
        null
    }

    /** SHA-256 of a file as lowercase hex, read in a streaming fashion. */
    @Throws(IOException::class)
    fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileChannel.open(path, StandardOpenOption.READ).use { channel ->
            val buffer = ByteBuffer.allocate(1 shl 20)
            while (channel.read(buffer) >= 0) {
                buffer.flip()
                digest.update(buffer)
                buffer.clear()
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Runs [work], which looks at a file and then reads it. On the phone's shared storage a file
     * can be out of sight for a moment while a new version takes its place, even though the look
     * just before found it. The moment is short but not always over at once, so there is a pause
     * before each new try, about half a second in all. The storage may also say so only when the
     * file has been opened and is being read, and then the exception is not of a type of its own.
     */
    @Throws(IOException::class)
    fun <T> whenInSight(work: () -> T): T {
        var pause = 5L
        while (true) {
            try {
                return work()
            } catch (e: IOException) {
                if (e !is NoSuchFileException && e.message != "No such file or directory" || pause > 320) throw e
                Thread.sleep(pause)
                pause *= 2
            }
        }
    }

    /** Moves [source] over [target] in one step where the file system allows it. */
    @Throws(IOException::class)
    fun moveInto(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Renames [from] to [to]. A change of letter case only goes through a temporary name,
     * because file systems that ignore case treat it as "the same file" and do nothing.
     * Returns false if the rename could not be done.
     */
    fun rename(from: Path, to: Path): Boolean {
        try {
            val caseOnly = from.parent == to.parent &&
                from.fileName.toString().equals(to.fileName.toString(), ignoreCase = true)
            if (caseOnly) {
                val via = from.resolveSibling(from.fileName.toString() + Names.RENAME_SUFFIX)
                Files.move(from, via)
                try {
                    Files.move(via, to)
                } catch (e: IOException) {
                    Files.move(via, from)
                    throw e
                }
            } else {
                Files.createDirectories(to.parent)
                Files.move(from, to)
            }
            return true
        } catch (_: IOException) {
            return false
        }
    }

    /**
     * What is in the folder [dir]. Fails only with an IOException, also when the folder vanishes
     * while it is being read: Android and Java then throw something that is not one.
     */
    @Throws(IOException::class)
    fun list(dir: Path): List<Path> = try {
        Files.newDirectoryStream(dir).use { it.toList() }
    } catch (e: java.nio.file.DirectoryIteratorException) {
        throw e.cause ?: IOException(e)
    }

    /** Moves [source] to [target] unless something is there already. Returns false if there is. */
    @Throws(IOException::class)
    fun moveIfFree(source: Path, target: Path): Boolean = try {
        Files.move(source, target)
        true
    } catch (_: FileAlreadyExistsException) {
        false
    }

    /** Best effort: some file systems (Android shared storage on some devices) refuse this. */
    fun trySetMtime(path: Path, mtime: Long) {
        try {
            Files.setLastModifiedTime(path, FileTime.fromMillis(mtime))
        } catch (_: IOException) {
        } catch (_: UnsupportedOperationException) {
        }
    }

    /** [path] if nothing is there, else the first free "name (2).ext", "name (3).ext", ... */
    fun firstFree(path: Path): Path {
        if (stat(path) == null) return path
        val name = path.fileName.toString()
        for (number in 2..10_000) {
            val candidate = path.resolveSibling(Names.numbered(name, number))
            if (stat(candidate) == null) return candidate
        }
        throw IOException("no free name for $path")
    }

    /** Deletes a file or a whole directory tree. Used only inside MyFolder's own directory. */
    fun deleteTree(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        // Walks with a visitor so that one unreadable folder does not stop the rest.
        Files.walkFileTree(path, object : java.nio.file.SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                deleteOne(file)
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): java.nio.file.FileVisitResult {
                deleteOne(file)
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): java.nio.file.FileVisitResult {
                deleteOne(dir)
                return java.nio.file.FileVisitResult.CONTINUE
            }
        })
    }

    private fun deleteOne(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (_: IOException) {
            // Windows refuses to delete a read-only file. Clear the flag and try once more.
            try {
                Files.setAttribute(path, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS)
                Files.deleteIfExists(path)
            } catch (_: Exception) {
            }
        }
    }
}
