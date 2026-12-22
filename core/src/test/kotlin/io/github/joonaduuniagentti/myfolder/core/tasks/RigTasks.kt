package io.github.joonaduuniagentti.myfolder.core.tasks

import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.Rig
import java.nio.file.Files

/**
 * The tasks of one device, joined to its sync engine as the app does it.
 *
 * Android tells the time of a file only to the second, and these engines do not wait for a file to
 * settle as the apps do. Two versions of the same length within a second would look like the same
 * file, so each version gets a time of its own.
 */
internal fun Rig.Node.openTasks(clock: () -> Long = System::currentTimeMillis, written: () -> Unit = {}): TasksStore {
    val data = state.resolve("tasks")
    val store = TasksStore(
        root, data, usable = { engine.isFolderReady() },
        written = {
            stamp("${Names.TASKS_DIR}/${String(Files.readAllBytes(data.resolve("laite"))).trim()}.json")
            written()
            engine.requestScan()
        },
        clock = clock,
    )
    onFileWritten = { if (it.parent == store.folder) store.arrived(it) }
    return store
}
