package io.github.joonaduuniagentti.myfolder

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import io.github.joonaduuniagentti.myfolder.core.tasks.Board
import io.github.joonaduuniagentti.myfolder.core.tasks.Task
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskDates
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskList
import io.github.joonaduuniagentti.myfolder.core.tasks.Urgency
import java.time.LocalDateTime

/**
 * The open tasks on the phone's home screen: those with a day first, the most urgent on top. A
 * press on the circle finishes a task, a press on its text opens it, and the plus adds a new one.
 */
class TasksWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context))
        @Suppress("DEPRECATION")
        manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
    }

    companion object {
        /** Reads the tasks again into every widget. Cheap when there is none. Safe to call from any thread. */
        fun refresh(context: Context) {
            try {
                val app = context.applicationContext
                val manager = AppWidgetManager.getInstance(app) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(app, TasksWidget::class.java))
                @Suppress("DEPRECATION")
                if (ids.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
            } catch (_: Exception) {
                // the widget shows the change at its next round
            }
        }

        internal fun views(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_tasks)
            views.setOnClickPendingIntent(R.id.widget_new, open(context, 11, MainActivity.ACTION_NEW_TASK))
            views.setOnClickPendingIntent(R.id.widget_title, open(context, 12, MainActivity.ACTION_SHOW_TASKS))
            views.setRemoteAdapter(R.id.widget_list, Intent(context, TasksWidgetService::class.java))
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)
            // Each row adds the task's id and what was pressed. It names a screen of this app, so nothing else can be opened with it.
            val row = Intent(context, TaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            views.setPendingIntentTemplate(R.id.widget_list, PendingIntent.getActivity(context, 13, row, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            return views
        }

        private fun open(context: Context, code: Int, action: String): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}

class TasksWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = TaskRows(applicationContext)
}

/** The rows of the widget. Android calls this on a background thread. */
internal class TaskRows(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
    private var rows: List<Pair<Task, TaskList>> = emptyList()
    private var now: LocalDateTime = LocalDateTime.now()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        now = LocalDateTime.now()
        rows = try {
            NodeHolder.ensureStarted(context)?.tasks?.board?.let { open(it) }?.take(MAX_ROWS) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun onDestroy() {}

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews? {
        val (task, list) = rows.getOrNull(position) ?: return null
        return RemoteViews(context.packageName, R.layout.widget_task).apply {
            setTextViewText(R.id.task_text, task.text)
            setInt(R.id.task_ring, "setColorFilter", lighter(list.color))
            setContentDescription(R.id.task_ring, "Merkitse valmiiksi: ${task.text.take(80)}")
            val due = task.due
            setTextViewText(R.id.task_due, listOfNotNull(due?.let { TaskDates.show(it, task.time, now.toLocalDate()) }, list.name.ifBlank { null }).joinToString(", "))
            setTextColor(
                R.id.task_due,
                when (due?.let { TaskDates.urgency(it, task.time, now) }) {
                    Urgency.OVERDUE -> 0xFFFF7D8B.toInt()
                    Urgency.TODAY -> 0xFFFFBE5C.toInt()
                    else -> 0xFF9AA8CC.toInt()
                },
            )
            setViewVisibility(R.id.task_due, if (due == null && list.name.isBlank()) View.GONE else View.VISIBLE)
            setOnClickFillInIntent(R.id.task_ring, Intent().putExtra(MainActivity.EXTRA_TASK, task.id).putExtra(TaskActivity.EXTRA_FINISH, true))
            setOnClickFillInIntent(R.id.task, Intent().putExtra(MainActivity.EXTRA_TASK, task.id))
        }
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = rows.getOrNull(position)?.first?.id?.hashCode()?.toLong() ?: position.toLong()

    override fun hasStableIds(): Boolean = true

    companion object {
        private const val MAX_ROWS = 50

        /** The colour of a list mixed with white, as the app itself shows it on dark. */
        private fun lighter(color: Int): Int {
            fun part(shift: Int): Int = (color shr shift and 0xFF).let { it + (255 - it) * 22 / 100 } shl shift
            return 0xFF000000.toInt() or part(16) or part(8) or part(0)
        }

        /** What is open: first what has a day, by the day; then the rest in the order they have in the lists, pinned ones on top. */
        internal fun open(board: Board): List<Pair<Task, TaskList>> {
            val all = board.lists.flatMap { list -> list.tasks.filter { !it.done }.sortedByDescending { it.pinned }.map { it to list } }
            val (dated, others) = all.partition { it.first.due != null }
            return dated.sortedWith(compareBy({ it.first.due }, { it.first.time ?: java.time.LocalTime.MAX })) + others
        }
    }
}

/**
 * What a press on a row of the widget does. Android allows only one kind of target for all the
 * rows, so this one looks at what was pressed. It never shows anything itself.
 */
class TaskActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(MainActivity.EXTRA_TASK)
        if (id != null && savedInstanceState == null) {
            if (intent.getBooleanExtra(EXTRA_FINISH, false)) {
                val app = applicationContext
                Thread({ finishTask(app, id) }, "myfolder-ui").start()
            } else {
                startActivity(
                    Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_TASK).putExtra(MainActivity.EXTRA_TASK, id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_FINISH = "finish"

        /** Marks the task as done, unless it already is: a press on an old row of the widget must not bring it back. */
        internal fun finishTask(context: Context, id: String) {
            val store = NodeHolder.ensureStarted(context)?.tasks ?: return
            if (store.board.task(id)?.done == false) store.toggleDone(id)
            TaskAlarms.dismiss(context, id)
            store.flush()
            TasksWidget.refresh(context)
        }
    }
}
