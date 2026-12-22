package io.github.joonaduuniagentti.myfolder.core.tasks

import java.time.LocalDate
import java.time.LocalTime

/** One thing to do. */
data class Task(
    val id: String,
    val listId: String,
    val text: String,
    val done: Boolean = false,
    val doneAt: Long? = null,
    val due: LocalDate? = null,
    val time: LocalTime? = null,
    val repeat: Repeat? = null,
    val pinned: Boolean = false,
    /** Ids of [TaskTag]s. One that is not known (it may be on its way from the other device) is not shown. */
    val tags: List<String> = emptyList(),
    val created: Long = 0,
    val order: Double = 0.0,
)

/** A list of tasks, a column on the computer and a page on the phone. */
data class TaskList(
    val id: String,
    val name: String,
    /** As 0xRRGGBB. */
    val color: Int,
    val viewId: String,
    val showDone: Boolean = false,
    val groupByTag: Boolean = false,
    val order: Double = 0.0,
    /** In the order the user has put them. Finished ones are among the others. */
    val tasks: List<Task> = emptyList(),
) {
    val openCount: Int get() = tasks.count { !it.done }
}

/** A set of lists, for example "Koti" and "Työ". */
data class TaskView(val id: String, val name: String, val order: Double = 0.0)

data class TaskTag(val id: String, val name: String, val color: Int, val order: Double = 0.0)

/** Everything the screens show, at one moment. Immutable. */
class Board(val views: List<TaskView>, val lists: List<TaskList>, val tags: List<TaskTag>, val revision: Long) {
    private val tasks: Map<String, Task> by lazy { lists.flatMap { it.tasks }.associateBy { it.id } }
    private val tagMap: Map<String, TaskTag> by lazy { tags.associateBy { it.id } }

    fun task(id: String): Task? = tasks[id]

    fun list(id: String?): TaskList? = lists.firstOrNull { it.id == id }

    fun tag(id: String): TaskTag? = tagMap[id]

    fun tagsOf(task: Task): List<TaskTag> = task.tags.mapNotNull { tagMap[it] }

    fun view(id: String?): TaskView = views.firstOrNull { it.id == id } ?: views.first()

    /** The lists of a view. A list whose view has been deleted is shown in the first one, so that it is not out of sight. */
    fun listsOf(viewId: String): List<TaskList> {
        val known = views.mapTo(HashSet()) { it.id }
        val first = views.first().id
        return lists.filter { it.viewId == viewId || viewId == first && it.viewId !in known }
    }

    val isEmpty: Boolean get() = lists.isEmpty()

    companion object {
        const val DEFAULT_VIEW = "ws-default" // the same on every device, so that they do not each make one of their own
        val EMPTY = Board(listOf(TaskView(DEFAULT_VIEW, "Päänäkymä")), emptyList(), emptyList(), 0)

        /** The colours of lists and tags. */
        val COLORS = listOf(0x4F7CFF, 0x8B5CF6, 0xEC4899, 0xF43F5E, 0xF97316, 0xEAB308, 0x22C55E, 0x14B8A6, 0x64748B)
    }
}

/** Something that was deleted and can still be brought back: a task, or a list with everything that went with it. */
class DeletedGroup(val label: String, val at: Long, internal val ids: List<String>)
