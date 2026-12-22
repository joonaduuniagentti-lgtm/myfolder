package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Which view is open and the like: what this device remembers for itself and does not tell the other one. */
class TaskPrefs internal constructor(private val file: Path, private val later: (() -> Unit) -> Unit) {
    private val values = LinkedHashMap<String, String>()

    init {
        try {
            if (Files.exists(file)) {
                for (line in String(AtomicFile.readWithRetries(file), Charsets.UTF_8).lines()) {
                    val at = line.indexOf('=')
                    if (at > 0) values[line.substring(0, at)] = line.substring(at + 1)
                }
            }
        } catch (_: IOException) {
            // Only habits: the defaults will do.
        }
    }

    @Synchronized
    operator fun get(name: String): String? = values[name]

    /** Remembers [value]; null forgets it. Stored in the background. */
    operator fun set(name: String, value: String?) {
        synchronized(this) {
            val clean = value?.replace('\n', ' ')
            if (values[name] == clean) return
            if (clean == null) values.remove(name) else values[name] = clean
        }
        later {
            try {
                AtomicFile.write(file, synchronized(this) { values.entries.joinToString("\n") { "${it.key}=${it.value}" } }.toByteArray(Charsets.UTF_8))
            } catch (_: IOException) {
            }
        }
    }

    companion object {
        const val VIEW = "nakyma"
        const val LIST = "lista"
        const val CALENDAR = "kalenteri"
        const val WEEK = "viikko"
        const val CIRCLE_RIGHT = "ympyra-oikealla"
        const val SPACE_MINIMIZES = "valilyonti-pienentaa"
        const val SHOW_HOTKEY = "pikanappain-avaa"
        const val QUICK_HOTKEY = "pikanappain-pika"
        const val QUICK_NOTE = "pika-muistiinpano"
        const val QUICK_LIST = "pika-lista"
        const val YES = "1"
    }
}
