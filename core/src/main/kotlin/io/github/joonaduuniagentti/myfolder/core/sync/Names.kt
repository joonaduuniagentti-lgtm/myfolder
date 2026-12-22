package io.github.joonaduuniagentti.myfolder.core.sync

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Rules about file names: what is never synced, what Windows cannot store, how copies are named. */
object Names {
    /** MyFolder's own directory inside the shared folder (temporary files and the trash). Never synced. */
    const val META_DIR = ".myfolder"

    /** The hidden folder inside the shared folder where the notes are. Synced like any other folder. */
    const val NOTES_DIR = ".muistiinpanot"

    /** True for a file of the notes. The apps show notes as notes, not as files. */
    fun isNote(path: String): Boolean = path == NOTES_DIR || path.startsWith("$NOTES_DIR/")

    /** The hidden folder inside the shared folder where each device writes its tasks. */
    const val TASKS_DIR = ".tehtavat"

    /** True for the files that MyFolder itself makes and shows in its own way: the notes and the tasks. */
    fun isOwn(path: String): Boolean = isNote(path) || path == TASKS_DIR || path.startsWith("$TASKS_DIR/")

    /** Suffix of the short-lived name used while a file's letter case is being changed. */
    const val RENAME_SUFFIX = ".myfolder-rename"

    private val windowsReserved = setOf(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
    )
    private const val WINDOWS_FORBIDDEN = "<>:\"/\\|?*"

    private val stampFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", Locale.ROOT)

    /**
     * True for a path that is safe to resolve under the shared folder: relative,
     * no empty, "." or ".." parts, no backslash or NUL. Remote paths are checked
     * with this before anything touches the disk.
     */
    fun isValidRelPath(path: String): Boolean {
        if (path.isEmpty() || path.length > 4096) return false
        for (part in path.split('/')) {
            if (part.isEmpty() || part == "." || part == "..") return false
            if (part.any { it == '\\' || it == '\u0000' }) return false
        }
        return true
    }

    /** True if the path, or a directory above it, is never synced. */
    fun isIgnored(path: String): Boolean {
        // The hidden folder is skipped at every level: an old shared folder copied into the new
        // one brings its own trash and temporary files along, and those must not be synced.
        return path.split('/').any { isIgnoredName(it) }
    }

    fun isIgnoredName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower == META_DIR || lower == "thumbs.db" || lower == "desktop.ini" || lower == ".ds_store" ||
            lower.startsWith("~$") ||
            (lower.startsWith("~") && lower.endsWith(".tmp")) ||
            (lower.startsWith(".~lock.") && lower.endsWith("#")) ||
            lower.startsWith(".trashed-") || lower.startsWith(".pending-") ||
            lower.endsWith(".crdownload") || lower.endsWith(".part") || lower.endsWith(RENAME_SUFFIX)
    }

    /** Why Windows cannot store this path, or null if it can. */
    fun windowsProblem(path: String): String? {
        for (part in path.split('/')) {
            if (part.any { it in WINDOWS_FORBIDDEN || it.code < 32 }) return "forbidden character in \"$part\""
            if (part.endsWith(".") || part.endsWith(" ")) return "\"$part\" ends with a dot or a space"
            val stem = part.substringBefore('.').lowercase(Locale.ROOT)
            if (stem in windowsReserved) return "\"$part\" is a reserved name"
        }
        return null
    }

    /** "docs/report.docx" -> "docs/report (ristiriita 2026-12-20 15.30.45 puhelin).docx". */
    fun conflictPath(path: String, timeMs: Long, deviceLabel: String, zone: ZoneId = ZoneId.systemDefault()): String =
        withSuffix(path, " (ristiriita ${stamp(timeMs, zone)} ${cleanLabel(deviceLabel)})")

    /** What a conflict copy's name says: the file it is a copy of, and when and where it was made. */
    class ConflictName(val original: String, val time: String, val device: String)

    private val conflictPattern = Regex(
        """^(.*) \(ristiriita (\d{4}-\d\d-\d\d \d\d\.\d\d\.\d\d) ([^()/]+)\)(?: \(\d+\))?(\.[^./]*)?$""",
    )

    /** The reverse of [conflictPath], or null if [path] is not named like a conflict copy. */
    fun parseConflict(path: String): ConflictName? {
        if (!path.contains(" (ristiriita ")) return null // the quick answer for nearly every file
        val slash = path.lastIndexOf('/')
        val dir = if (slash >= 0) path.substring(0, slash + 1) else ""
        val match = conflictPattern.matchEntire(path.substring(slash + 1)) ?: return null
        val (stem, time, device, extension) = match.destructured
        if (stem.isEmpty()) return null
        return ConflictName(dir + stem + extension, time, device)
    }

    /**
     * A file name that both the phone and Windows can store, made from whatever [name] holds.
     * Anything that could point outside a folder (slashes, "..") is taken out, so a name that
     * came from another app or from the other device is safe to place into a folder.
     */
    fun safeFileName(name: String, fallback: String = "Tiedosto", maxLength: Int = 120): String {
        var cleaned = name.map { if (it in WINDOWS_FORBIDDEN || it.code < 32 || it.code == 127) '_' else it }.joinToString("")
            .trim().trimEnd('.', ' ').ifEmpty { fallback }
        if (cleaned.substringBefore('.').lowercase(Locale.ROOT) in windowsReserved) cleaned = "_$cleaned"
        if (cleaned.length <= maxLength) return cleaned
        // Too long: shorten the name but keep the extension, or the file loses its type.
        val dot = cleaned.lastIndexOf('.')
        val extension = if (dot > 0 && cleaned.length - dot <= 12) cleaned.substring(dot) else ""
        val stem = cleaned.substring(0, maxLength - extension.length).trimEnd('.', ' ')
        return stem.ifEmpty { fallback } + extension
    }

    /** "a/b.txt", 2 -> "a/b (2).txt". */
    fun numbered(path: String, number: Int): String = withSuffix(path, " ($number)")

    fun stamp(timeMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        stampFormat.format(Instant.ofEpochMilli(timeMs).atZone(zone))

    private fun withSuffix(path: String, suffix: String): String {
        val slash = path.lastIndexOf('/')
        val dir = if (slash >= 0) path.substring(0, slash + 1) else ""
        val name = path.substring(slash + 1)
        val dot = name.lastIndexOf('.')
        return if (dot > 0) dir + name.substring(0, dot) + suffix + name.substring(dot) else dir + name + suffix
    }

    private fun cleanLabel(label: String): String =
        label.filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }.trim().take(24).ifEmpty { "laite" }
}
