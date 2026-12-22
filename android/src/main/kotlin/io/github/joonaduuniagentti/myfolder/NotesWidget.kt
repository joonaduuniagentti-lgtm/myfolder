package io.github.joonaduuniagentti.myfolder

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import io.github.joonaduuniagentti.myfolder.core.notes.NoteInfo

/**
 * The notes on the phone's home screen: the latest ones, each opening with a press, and a
 * button that starts a new one. A locked note shows only its title.
 */
class NotesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context))
        @Suppress("DEPRECATION")
        manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
    }

    companion object {
        /** Reads the notes again into every widget. Cheap when there is none. Safe to call from any thread. */
        fun refresh(context: Context) {
            try {
                val app = context.applicationContext
                val manager = AppWidgetManager.getInstance(app) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(app, NotesWidget::class.java))
                @Suppress("DEPRECATION")
                if (ids.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
            } catch (_: Exception) {
                // the widget shows the change at its next round
            }
        }

        internal fun views(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_notes)
            views.setOnClickPendingIntent(R.id.widget_new, open(context, 1, MainActivity.ACTION_NEW_NOTE, PendingIntent.FLAG_IMMUTABLE))
            views.setOnClickPendingIntent(R.id.widget_title, open(context, 2, MainActivity.ACTION_SHOW_NOTES, PendingIntent.FLAG_IMMUTABLE))
            views.setRemoteAdapter(R.id.widget_list, Intent(context, NotesWidgetService::class.java))
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)
            // Each row adds the note's id to this one. It names this app's own screen, so nothing else can be opened with it.
            views.setPendingIntentTemplate(R.id.widget_list, open(context, 3, MainActivity.ACTION_OPEN_NOTE, PendingIntent.FLAG_MUTABLE))
            return views
        }

        private fun open(context: Context, code: Int, action: String, flag: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, code, intent, flag or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}

class NotesWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = NotesRows(applicationContext)
}

/** The rows of the widget. Android calls this on a background thread. */
internal class NotesRows(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
    private var notes: List<NoteInfo> = emptyList()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        notes = try {
            NodeHolder.notes().list().take(MAX_ROWS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun onDestroy() {}

    override fun getCount(): Int = notes.size

    override fun getViewAt(position: Int): RemoteViews? {
        val note = notes.getOrNull(position) ?: return null
        return RemoteViews(context.packageName, R.layout.widget_note).apply {
            setTextViewText(R.id.note_title, note.title)
            setTextViewText(R.id.note_text, note.preview)
            setViewVisibility(R.id.note_text, if (note.preview.isBlank()) View.GONE else View.VISIBLE)
            setViewVisibility(R.id.note_lock, if (note.locked) View.VISIBLE else View.GONE)
            setOnClickFillInIntent(R.id.note, Intent().putExtra(MainActivity.EXTRA_NOTE, note.id))
        }
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = notes.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()

    override fun hasStableIds(): Boolean = true

    private companion object {
        const val MAX_ROWS = 30
    }
}
