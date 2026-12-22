package io.github.joonaduuniagentti.myfolder.core.tasks

/** A value and when it was set. */
internal class Field(val value: Any?, val time: Long) {
    /** The later change wins. At the same moment both devices pick the same one of the two. */
    fun beats(other: Field?): Boolean =
        other == null || time > other.time || time == other.time && Json.write(value) > Json.write(other.value)
}

/**
 * A list, a task, a view or a tag as it is stored: named fields, each with its own time. Two
 * versions are joined field by field, so finishing a task on one device and moving it to
 * another day on the other both hold. Nothing is ever removed, only marked as deleted: the
 * other device would otherwise bring it back.
 */
internal class Record(val id: String, val kind: String, val fields: Map<String, Field>) {
    operator fun get(name: String): Any? = fields[name]?.value

    val newest: Long get() = fields.values.maxOfOrNull { it.time } ?: 0

    val isDeleted: Boolean get() = this[DELETED] == true

    fun with(changes: Map<String, Any?>, time: Long): Record = Record(id, kind, fields + changes.mapValues { Field(it.value, time) })

    fun join(other: Record): Record {
        val newer = other.fields.filter { (name, theirs) -> theirs.beats(fields[name]) }
        return if (newer.isEmpty()) this else Record(id, kind, fields + newer)
    }

    /** True if [other] has everything this has. */
    fun isIn(other: Record?): Boolean = other != null && fields.none { (name, mine) -> mine.beats(other.fields[name]) }

    /** What is left of something deleted before [limit]: only that it is deleted, so that no device brings it back. */
    fun stripped(limit: Long): Record =
        if (fields.size > 1 && isDeleted && fields.getValue(DELETED).time < limit) Record(id, kind, mapOf(DELETED to fields.getValue(DELETED))) else this

    companion object {
        const val LIST = "list"
        const val TASK = "task"
        const val VIEW = "view"
        const val TAG = "tag"

        const val DELETED = "deleted"
        const val NAME = "name"
        const val COLOR = "color"
        const val ORDER = "order"
        const val VIEW_ID = "view"
        const val SHOW_DONE = "showDone"
        const val GROUP = "groupByTag"
        const val LIST_ID = "list"
        const val TEXT = "text"
        const val DONE = "done"
        const val DONE_AT = "doneAt"
        const val DUE = "due"
        const val TIME = "time"
        const val REPEAT = "repeat"
        const val PINNED = "pinned"
        const val TAGS = "tags"
        const val CREATED = "created"

        /** In a finished repeating task: the id of the next one that was made then. */
        const val NEXT = "next"
    }
}

/** The file of the tasks: one record on each line, so that it can be looked at. */
internal object TaskFile {
    private const val VERSION = 1L

    fun write(records: Collection<Record>, device: String): ByteArray {
        val out = StringBuilder(records.size * 200 + 100)
        out.append("{\"tehtavat\":").append(VERSION).append(",\"laite\":").append(Json.write(device)).append(",\"tiedot\":[\n")
        for ((index, record) in records.sortedBy { it.id }.withIndex()) {
            if (index > 0) out.append(",\n")
            val body = LinkedHashMap<String, Any?>()
            for (name in record.fields.keys.sorted()) record.fields.getValue(name).let { body[name] = listOf(it.value, it.time) }
            Json.write(linkedMapOf("id" to record.id, "laji" to record.kind, "kentat" to body), out)
        }
        return out.append("\n]}\n").toString().toByteArray(Charsets.UTF_8)
    }

    /** Null if this is not such a file. Fields and kinds this version does not know are kept as they are. */
    fun read(bytes: ByteArray): List<Record>? {
        val top = try {
            Json.parse(String(bytes, Charsets.UTF_8)) as? Map<*, *>
        } catch (_: Json.ParseException) {
            null
        } ?: return null
        if (top["tehtavat"] !is Long) return null
        val records = ArrayList<Record>()
        for (one in top["tiedot"] as? List<*> ?: return null) {
            val map = one as? Map<*, *> ?: continue
            val id = map["id"] as? String ?: continue
            val kind = map["laji"] as? String ?: continue
            val fields = LinkedHashMap<String, Field>()
            for ((name, pair) in map["kentat"] as? Map<*, *> ?: continue) {
                val (value, time) = (pair as? List<*>)?.takeIf { it.size == 2 } ?: continue
                fields[name as String] = Field(value, (time as? Number)?.toLong() ?: continue)
            }
            if (id.isNotEmpty() && fields.isNotEmpty()) records += Record(id, kind, fields)
        }
        return records
    }
}
