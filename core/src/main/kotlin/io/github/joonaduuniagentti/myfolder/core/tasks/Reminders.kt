package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.crypto.AtomicFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** A task whose time has come. */
class Reminder(val taskId: String, val text: String, val detail: String)

/** Knows which tasks to remind of and which it already has, on this device. */
class Reminders(private val file: Path, private val now: () -> LocalDateTime = LocalDateTime::now) {
    private val told = LinkedHashMap<String, LocalDateTime>()

    init {
        try {
            if (Files.exists(file)) {
                for (line in String(Files.readAllBytes(file), Charsets.UTF_8).lines()) {
                    val (at, key) = line.split('\t', limit = 2).takeIf { it.size == 2 } ?: continue
                    told[key] = LocalDateTime.parse(at)
                }
            }
        } catch (_: IOException) {
        } catch (_: java.time.DateTimeException) {
        }
    }

    private fun key(task: Task) = "${task.id}|${task.due}|${task.time}"

    /**
     * The tasks whose time has come and that have not been told of. A time that passed while
     * the app was not running is told of later, but not after half a day.
     */
    @Synchronized
    fun take(board: Board): List<Reminder> {
        val now = now()
        val found = ArrayList<Reminder>()
        for (list in board.lists) {
            for (task in list.tasks) {
                val at = at(task) ?: continue
                if (at > now || ChronoUnit.HOURS.between(at, now) >= 12 || key(task) in told) continue
                told[key(task)] = now
                found += Reminder(
                    task.id, task.text.lineSequence().first().take(120),
                    "${list.name.ifBlank { "Tehtävät" }}, ${TaskDates.show(task.due!!, now.toLocalDate()).lowercase()} klo ${TaskDates.show(task.time!!)}",
                )
            }
        }
        val old = told.filterValues { ChronoUnit.DAYS.between(it, now) >= 7 }.keys.toList()
        old.forEach { told.remove(it) }
        if (found.isNotEmpty() || old.isNotEmpty()) save()
        return found
    }

    private fun at(task: Task): LocalDateTime? = if (task.done || task.due == null || task.time == null) null else task.due.atTime(task.time)

    /** When the next task that has not been told of is due, or null if there is none. */
    @Synchronized
    fun next(board: Board): LocalDateTime? {
        val now = now()
        return board.lists.asSequence().flatMap { it.tasks }.filter { key(it) !in told }.mapNotNull { at(it) }.filter { it > now }.minOrNull()
    }

    private fun save() {
        try {
            AtomicFile.write(file, told.entries.joinToString("\n") { "${it.value}\t${it.key}" }.toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
        }
    }
}
