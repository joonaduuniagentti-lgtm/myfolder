package io.github.joonaduuniagentti.myfolder.core.app

import io.github.joonaduuniagentti.myfolder.core.sync.Names
import java.time.ZoneId

/** One line in the list of recent events. [id] tells lines apart even when two read the same. */
data class ActivityEntry(val id: Long, val line: String)

/**
 * The list of recent events that both apps show under Tapahtumat, newest first. The user can
 * remove single lines or empty the list. It is kept only while the app runs.
 */
class ActivityLog(private val max: Int = 100, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    private val entries = ArrayDeque<ActivityEntry>()
    private var nextId = 1L

    /** Adds [text] at the top, with the time of day in front: "14:32:05  Vastaanotettu: kuva.jpg". */
    fun add(text: String, now: Long = System.currentTimeMillis()) {
        val line = Names.stamp(now, zone()).substring(11).replace('.', ':') + "  " + text
        synchronized(entries) {
            entries.addFirst(ActivityEntry(nextId++, line))
            while (entries.size > max) entries.removeLast()
        }
    }

    fun entries(): List<ActivityEntry> = synchronized(entries) { entries.toList() }

    fun lines(): List<String> = entries().map { it.line }

    /** Removes the line [id]. A line that is already gone is no error. */
    fun remove(id: Long) {
        synchronized(entries) { entries.removeAll { it.id == id } }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}
