package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.notes.RichText
import java.io.IOException

/** A note of the old app, which had them among the lists. They become notes of MyFolder. */
class OldNote(val id: String, val title: String, val text: RichText)

/** What the file of the old "Tehtävät" app has in it: its own data file, or one made with "Vie tiedot tiedostoon". */
class OldTasks(val views: List<TaskView>, val lists: List<TaskList>, val tags: List<TaskTag>, val notes: List<OldNote>) {
    companion object {
        /** The tasks as a file of the old app's kind, which can also be brought back here. */
        fun export(board: Board): ByteArray {
            fun color(value: Int) = "#" + value.toString(16).padStart(6, '0')
            val lists = board.lists.map { list ->
                linkedMapOf(
                    "id" to list.id, "name" to list.name, "type" to "tasks", "note" to "", "color" to color(list.color), "showDone" to list.showDone,
                    "groupByTag" to list.groupByTag, "workspaceId" to list.viewId,
                    "tasks" to list.tasks.map { task ->
                        linkedMapOf(
                            "id" to task.id, "text" to task.text, "done" to task.done, "doneAt" to task.doneAt, "due" to task.due?.toString(),
                            "time" to task.time?.let(TasksStore::stored), "repeat" to task.repeat?.key, "pinned" to task.pinned, "tags" to task.tags, "created" to task.created,
                        )
                    },
                )
            }
            val all = linkedMapOf(
                "version" to 2L, "workspaces" to board.views.map { linkedMapOf("id" to it.id, "name" to it.name) },
                "tags" to board.tags.map { linkedMapOf("id" to it.id, "name" to it.name, "color" to color(it.color)) }, "lists" to lists,
            )
            return Json.write(all).toByteArray(Charsets.UTF_8)
        }

        /** Takes in what is in the old app's file [bytes], except what is here already. Returns what to tell the user. */
        fun take(bytes: ByteArray, tasks: TasksStore, notes: NotesStore): String {
            val found = read(bytes) ?: return "Tiedosto ei ole vanhan Tehtävät-sovelluksen tekemä. Mitään ei tuotu."
            val (lists, added) = tasks.take(found)
            var brought = 0
            var failed = false
            for (note in found.notes) {
                try {
                    if (notes.bring(note.id, note.title, note.text)) brought++
                } catch (_: IOException) {
                    failed = true
                }
            }
            val parts = ArrayList<String>()
            if (lists > 0) parts += if (lists == 1) "1 lista" else "$lists listaa"
            if (added > 0) parts += if (added == 1) "1 tehtävä" else "$added tehtävää"
            if (brought > 0) parts += if (brought == 1) "1 muistiinpano" else "$brought muistiinpanoa"
            val told = when (parts.size) {
                0 -> if (tasks.deletedOf(found) == 0) "Kaikki tiedot olivat jo täällä."
                else "Tiedot on tuotu aiemmin ja poistettu täältä. Voit palauttaa ne tämän sivun kohdasta Poistetut."
                1 -> "Tuotu ${parts[0]}."
                else -> "Tuotu ${parts.dropLast(1).joinToString()} ja ${parts.last()}."
            }
            return if (failed) "$told Muistioita ei voitu tuoda, koska jakokansio ei ole käytettävissä. Kokeile hetken päästä uudelleen." else told
        }

        /** Null if the file is not from that app. */
        fun read(bytes: ByteArray): OldTasks? {
            val top = try {
                Json.parse(String(bytes, Charsets.UTF_8)) as? Map<*, *>
            } catch (_: Json.ParseException) {
                null
            } ?: return null
            if (top["tehtavat"] != null) return null // MyFolder's own file
            val found = (top["lists"] as? List<*> ?: return null).filterIsInstance<Map<*, *>>()
            fun Map<*, *>.id() = (this["id"] as? String)?.takeIf { it.isNotEmpty() }
            fun Map<*, *>.name() = this["name"] as? String ?: ""
            fun Map<*, *>.color(index: Int): Int =
                (this["color"] as? String)?.takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }?.drop(1)?.toInt(16) ?: Board.COLORS[index % Board.COLORS.size]

            val views = (top["workspaces"] as? List<*> ?: emptyList<Any>()).filterIsInstance<Map<*, *>>()
                .mapNotNull { one -> one.id()?.let { TaskView(it, one.name().ifBlank { "Näkymä" }) } }
                .ifEmpty { Board.EMPTY.views }
            val tags = (top["tags"] as? List<*> ?: emptyList<Any>()).filterIsInstance<Map<*, *>>()
                .mapIndexedNotNull { index, one -> one.id()?.let { TaskTag(it, one.name(), one.color(index)) } }
            val lists = ArrayList<TaskList>()
            val notes = ArrayList<OldNote>()
            for ((index, one) in found.withIndex()) {
                val id = one.id() ?: continue
                if (one["type"] == "note") {
                    val text = fromHtml(one["note"] as? String ?: "")
                    if (!text.isBlank || one.name().isNotBlank()) notes += OldNote(id, one.name(), text)
                    continue
                }
                val tasks = (one["tasks"] as? List<*> ?: emptyList<Any>()).filterIsInstance<Map<*, *>>().mapNotNull { task ->
                    val text = task["text"] as? String ?: return@mapNotNull null
                    Task(
                        id = task.id() ?: return@mapNotNull null, listId = id, text = text, done = task["done"] == true, doneAt = (task["doneAt"] as? Number)?.toLong(),
                        due = TasksStore.day(task["due"]), time = TasksStore.clockTime(task["time"]), repeat = Repeat.of(task["repeat"] as? String),
                        pinned = task["pinned"] == true, tags = (task["tags"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
                        created = (task["created"] as? Number)?.toLong() ?: 0,
                    )
                }
                val view = (one["workspaceId"] as? String)?.takeIf { wanted -> views.any { it.id == wanted } } ?: views.first().id
                lists += TaskList(id, one.name(), one.color(index), view, one["showDone"] == true, one["groupByTag"] == true, tasks = tasks)
            }
            return OldTasks(views, lists, tags, notes)
        }

        private val entity = Regex("&(#x?[0-9a-fA-F]+|[a-z]+);")

        /** The old notes were HTML with bold, italic, underlining and lines, and nothing else. */
        fun fromHtml(html: String): RichText {
            val text = StringBuilder()
            val runs = ArrayList<Triple<Int, Int, Int>>()
            var bold = 0
            var italic = 0
            var breaks = false // the next thing starts a new line
            var written = false // there is something on the line that a block would end
            var at = 0
            fun begin() {
                if (breaks) text.append('\n')
                breaks = false
            }
            while (at < html.length) {
                if (html[at] == '<') {
                    val end = html.indexOf('>', at)
                    if (end < 0) break
                    val tag = html.substring(at + 1, end).trim().lowercase()
                    at = end + 1
                    when (tag.trimStart('/').takeWhile { it.isLetterOrDigit() }) {
                        "b", "strong" -> bold = (bold + if (tag.startsWith("/")) -1 else 1).coerceAtLeast(0)
                        "i", "em" -> italic = (italic + if (tag.startsWith("/")) -1 else 1).coerceAtLeast(0)
                        "br" -> {
                            begin()
                            breaks = true
                            written = false
                        }
                        "div", "p", "li" -> if (written) {
                            breaks = true
                            written = false
                        }
                    }
                } else {
                    val end = html.indexOf('<', at).let { if (it < 0) html.length else it }
                    val raw = html.substring(at, end)
                    at = end
                    if (raw.isBlank() && '\n' in raw) continue // only the layout of the file
                    begin()
                    val piece = entity.replace(raw) { decode(it.groupValues[1]) }.replace('\u00A0', ' ').replace("\r", "").replace('\n', ' ')
                    val style = (if (bold > 0) RichText.BOLD else 0) or (if (italic > 0) RichText.ITALIC else 0)
                    if (style != 0) runs += Triple(text.length, text.length + piece.length, style)
                    text.append(piece)
                    written = true
                }
            }
            var result = RichText.plain(text.toString().trimEnd('\n'))
            for ((start, end, style) in runs) {
                if (style and RichText.BOLD != 0) result = result.withStyle(start, end, RichText.BOLD, true)
                if (style and RichText.ITALIC != 0) result = result.withStyle(start, end, RichText.ITALIC, true)
            }
            return result
        }

        private fun decode(name: String): String = when (name) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else if (name.startsWith("#")) name.drop(1).toIntOrNull() else null
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else "&$name;"
            }
        }
    }
}
