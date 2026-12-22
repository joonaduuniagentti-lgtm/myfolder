package io.github.joonaduuniagentti.myfolder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import io.github.joonaduuniagentti.myfolder.core.tasks.Reminder
import io.github.joonaduuniagentti.myfolder.core.tasks.Reminders
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * Reminds of the tasks that have a time. The phone is asked to wake the app at the time of the
 * next one; then those whose time has come are told of, and the one after them is asked for.
 */
internal object TaskAlarms {
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "myfolder-reminders").apply { isDaemon = true } }

    @Volatile
    private var known: Reminders? = null

    private fun reminders(context: Context): Reminders =
        known ?: Reminders(NodeHolder.stateDir(context).resolve("tasks").resolve("muistutettu")).also { known = it }

    /** Tells of what is due now and asks for a wake-up for the next one. Called whenever the tasks have changed. */
    fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        worker.execute {
            try {
                remind(app)
            } catch (_: Exception) {
                // Tried again at the next change, and when the app is opened.
            } finally {
                done()
            }
        }
    }

    private fun remind(app: Context) {
        val board = NodeHolder.ensureStarted(app)?.tasks?.board ?: return
        val reminders = reminders(app)
        for (one in reminders.take(board)) show(app, one)
        // A finished or deleted task is not reminded of any more.
        val manager = app.getSystemService(NotificationManager::class.java)
        for (shown in manager.activeNotifications) {
            val id = shown.tag?.takeIf { it.startsWith(TAG) }?.removePrefix(TAG) ?: continue
            if (board.task(id)?.done != false) manager.cancel(shown.tag, NOTIFICATION_ID)
        }
        val alarms = app.getSystemService(AlarmManager::class.java)
        val wake = PendingIntent.getBroadcast(app, 21, Intent(app, TaskAlarmReceiver::class.java).setAction(TaskAlarmReceiver.ACTION_REMIND), PendingIntent.FLAG_IMMUTABLE)
        val next = reminders.next(board)
        if (next == null) {
            alarms.cancel(wake)
            return
        }
        val at = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake) // may be some minutes late
        }
    }

    private fun show(app: Context, reminder: Reminder) {
        NodeHolder.ensureChannel(app)
        // The address makes each task's intents its own; without it they would replace each other.
        val address = Uri.fromParts("myfolder-task", reminder.taskId, null)
        val open = PendingIntent.getActivity(
            app, 0,
            Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_TASK).setData(address).putExtra(MainActivity.EXTRA_TASK, reminder.taskId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val done = PendingIntent.getBroadcast(
            app, 0,
            Intent(app, TaskAlarmReceiver::class.java).setAction(TaskAlarmReceiver.ACTION_DONE).setData(address).putExtra(MainActivity.EXTRA_TASK, reminder.taskId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(app, NodeHolder.REMINDERS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle(reminder.text)
            .setContentText(reminder.detail)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Valmis", done).build())
            .build()
        app.getSystemService(NotificationManager::class.java).notify(TAG + reminder.taskId, NOTIFICATION_ID, notification)
    }

    fun dismiss(context: Context, taskId: String) = context.getSystemService(NotificationManager::class.java).cancel(TAG + taskId, NOTIFICATION_ID)

    private const val TAG = "task:"
    private const val NOTIFICATION_ID = 3
}

/** Woken by the phone when it is time to remind, and by the button "Valmis" of a reminder. */
class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        when (intent.action) {
            ACTION_REMIND, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> TaskAlarms.refresh(app) { pending.finish() }
            ACTION_DONE -> Thread({
                try {
                    intent.getStringExtra(MainActivity.EXTRA_TASK)?.let { TaskActivity.finishTask(app, it) }
                } catch (_: Exception) {
                } finally {
                    pending.finish()
                }
            }, "myfolder-ui").start()
            else -> pending.finish()
        }
    }

    companion object {
        const val ACTION_REMIND = "io.github.joonaduuniagentti.myfolder.REMIND"
        const val ACTION_DONE = "io.github.joonaduuniagentti.myfolder.TASK_DONE"
    }
}
