package io.github.joonaduuniagentti.myfolder.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.github.joonaduuniagentti.myfolder.core.CoreInfo
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictChoice
import io.github.joonaduuniagentti.myfolder.core.sync.ProblemKind
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import io.github.joonaduuniagentti.myfolder.core.tasks.OldTasks
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import io.github.joonaduuniagentti.myfolder.ui.AppActions
import io.github.joonaduuniagentti.myfolder.ui.AppState
import io.github.joonaduuniagentti.myfolder.ui.Hotkeys
import io.github.joonaduuniagentti.myfolder.ui.MyFolderApp
import io.github.joonaduuniagentti.myfolder.ui.Navigator
import io.github.joonaduuniagentti.myfolder.ui.QuickPanel
import io.github.joonaduuniagentti.myfolder.ui.QuickState
import io.github.joonaduuniagentti.myfolder.ui.Tab
import io.github.joonaduuniagentti.myfolder.ui.ThemeChoice
import io.github.joonaduuniagentti.myfolder.ui.Typefaces
import io.github.joonaduuniagentti.myfolder.ui.onKey
import io.github.joonaduuniagentti.myfolder.ui.spaceMinimizes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.datatransfer.DataFlavor
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Prefix of the text inside the pairing QR code; the phone app accepts only codes that start with it. */
const val QR_PREFIX = "MYFOLDER1:"

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--self-test") {
        exitProcess(SelfTest.run(args.getOrNull(1)?.let { Paths.get(it) }))
    }

    val controller = Controller()
    if (!controller.acquireInstanceLock()) {
        // A start in the background (at sign-in, or by the installer after an update) says nothing:
        // nobody asked for a window. A start from the Start menu asks the running app to show its window.
        if (!args.contains("--background") && !controller.askRunningAppToShowItself()) {
            JOptionPane.showMessageDialog(
                null, "MyFolder on jo käynnissä. Avaa se tehtäväpalkin oikean reunan kuvakkeesta, kellon vierestä.",
                "MyFolder", JOptionPane.INFORMATION_MESSAGE,
            )
        }
        exitProcess(0)
    }
    controller.start()
    val startHidden = args.contains("--background")

    // Whether the window is open, and a counter that brings it to the front each time it grows.
    // Kept outside the window code, because the icon and the requests from outside change them.
    val windowVisible = mutableStateOf(!startHidden)
    val raiseRequests = mutableStateOf(0)
    val nav = Navigator()
    val theme = mutableStateOf(ThemeChoice.of(controller.settings.theme))
    fun showWindow() {
        windowVisible.value = true
        raiseRequests.value++
    }
    // The open window itself, for the shortcut that brings it up and puts it away.
    val mainWindow = java.util.concurrent.atomic.AtomicReference<java.awt.Frame?>()
    fun toggleWindow() = javax.swing.SwingUtilities.invokeLater {
        val window = mainWindow.get()
        if (window != null && window.isActive && window.extendedState and java.awt.Frame.ICONIFIED == 0) {
            window.extendedState = window.extendedState or java.awt.Frame.ICONIFIED
        } else {
            showWindow()
        }
    }

    // The small window for a new task or note, over whatever program is in use.
    val quick = QuickState()
    val quickVisible = mutableStateOf(false)
    fun closeQuick() {
        quickVisible.value = false
        quick.close()
    }
    fun toggleQuick() = javax.swing.SwingUtilities.invokeLater {
        if (quickVisible.value) {
            closeQuick()
        } else {
            quick.open(controller.tasks)
            quickVisible.value = true
        }
    }
    val hotkeys = AppHotkeys({ controller.tasks?.prefs }, onShow = { toggleWindow() }, onQuick = { toggleQuick() })
    thread(name = "myfolder-hotkeys-start", isDaemon = true) { hotkeys.start() }

    // Whatever ends the app (the menu, signing out of Windows, an installer replacing the app),
    // the connection is closed and the index is saved first.
    Runtime.getRuntime().addShutdownHook(
        Thread({
            nav.storeAndWait()
            quick.storeAndWait()
            controller.stop()
        }, "myfolder-shutdown"),
    )

    /** Ends the app. What is being written in a note is stored first. */
    fun quit() {
        nav.storeAndWait()
        quick.storeAndWait()
        controller.stop()
        exitProcess(0)
    }

    controller.watchForQuitRequest(onShow = { showWindow() }) { quit() }

    // The task that was last reminded of, and when. A press on the reminder opens the window at that task.
    val reminded = java.util.concurrent.atomic.AtomicReference<Pair<String, Long>?>()

    // The icon in the notification area. A click opens the window; the right button opens the menu.
    val tray = AppTray(
        name = "MyFolder",
        draw = ::drawFolderIcon,
        onOpen = {
            reminded.getAndSet(null)?.let { (task, at) -> if (System.currentTimeMillis() - at < 10 * 60_000L) nav.showTask(task) }
            showWindow()
        },
        menu = listOf(
            "Avaa MyFolder" to { showWindow() },
            "Uusi tehtävä" to { toggleQuick() },
            "Uusi muistiinpano" to {
                nav.newNote()
                showWindow()
            },
            "Avaa jakokansio" to { openFolder(controller) },
            "Synkronoi nyt" to { controller.syncNow() },
            "Lopeta" to {
                // Stopping may wait for a file being read; the menu must not freeze meanwhile.
                thread(isDaemon = true) { quit() }
            },
        ),
    )

    // The notes have an icon of their own beside it: one click, and an empty note is ready for writing.
    AppTray(
        name = "Uusi muistiinpano",
        draw = ::drawNoteIcon,
        onOpen = {
            nav.newNote()
            showWindow()
        },
        menu = listOf(
            "Uusi muistiinpano" to {
                nav.newNote()
                showWindow()
            },
            "Näytä muistiinpanot" to {
                nav.show(Tab.NOTES)
                showWindow()
            },
        ),
    )

    application {
        // The app usually runs hidden. The icon's tooltip tells the state, and a notification
        // is shown when syncing has stopped for a reason the user has to deal with.
        LaunchedEffect(Unit) {
            var lastAlert: String? = null
            var lastConflicts = 0
            var lowSpaceShown = false
            while (true) {
                val snapshot = withContext(Dispatchers.IO) {
                    try {
                        controller.snapshot()
                    } catch (_: Exception) {
                        null
                    }
                }
                if (snapshot == null) {
                    delay(5_000)
                    continue
                }
                tray.tooltip("MyFolder – " + trayStatus(snapshot))
                // Free space that hovers around the limit must not raise the same warning again
                // and again: once shown, it is shown anew only after space has clearly been freed.
                val free = snapshot.storage?.freeBytes ?: -1
                if (free < 0 || free > 2L shl 30) lowSpaceShown = false
                if (snapshot.storage?.low == true && !lowSpaceShown) {
                    lowSpaceShown = true
                    tray.notify("Levytila on loppumassa. Avaa MyFolder.", warning = true)
                }
                // Conflicts are announced when there are more of them than before, not again each
                // time one of them is settled.
                val conflicts = snapshot.conflicts.size
                if (conflicts > lastConflicts) {
                    tray.notify(
                        "${Texts.files(conflicts)} muokattiin molemmissa laitteissa. Avaa MyFolder ja valitse, kumpi versio jää.",
                        warning = true,
                    )
                }
                lastConflicts = conflicts
                val alert = trayAlert(snapshot)
                if (alert != null && alert != lastAlert) tray.notify(alert, warning = true)
                lastAlert = alert
                delay(5_000)
            }
        }

        // What was asked from the right-click menu, and files arriving from the phone, are told
        // at once: the window is usually closed when they happen.
        LaunchedEffect(Unit) {
            while (true) {
                val notices = withContext(Dispatchers.IO) {
                    try {
                        controller.takeNotices() to controller.isConnected
                    } catch (_: Exception) {
                        null
                    }
                }
                if (notices != null) {
                    for (text in noticeTexts(notices.first, connected = notices.second)) tray.notify(text, warning = false)
                }
                delay(700)
            }
        }

        // The tasks whose time has come.
        LaunchedEffect(Unit) {
            while (true) {
                val due = withContext(Dispatchers.IO) {
                    try {
                        hotkeys.retry()
                        controller.takeReminders()
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                if (due.isNotEmpty()) {
                    reminded.set(due.last().taskId to System.currentTimeMillis())
                    // Windows shows one notification at a time, so several tasks go into the same one.
                    if (due.size == 1) tray.notify(due[0].detail.replaceFirstChar { it.uppercase() }, warning = false, title = due[0].text)
                    else tray.notify(due.joinToString("\n") { it.text }.take(240), warning = false, title = "${due.size} tehtävän aika on tullut")
                }
                delay(15_000)
            }
        }

        if (quickVisible.value) {
            val place = remember {
                // On the screen where the mouse is, a little above the middle.
                val screen = (java.awt.MouseInfo.getPointerInfo()?.device ?: java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice).defaultConfiguration.bounds
                WindowPosition.Absolute((screen.x + (screen.width - 560) / 2).dp, (screen.y + (screen.height - 400) / 3).dp)
            }
            val quickWindow = rememberWindowState(width = 560.dp, height = 400.dp, position = place)
            Window(
                onCloseRequest = { closeQuick() }, state = quickWindow, title = "MyFolder: uusi tehtävä", icon = AppIcon,
                undecorated = true, alwaysOnTop = true, resizable = false,
            ) {
                LaunchedEffect(Unit) {
                    window.toFront()
                    window.requestFocus()
                }
                val message = remember { mutableStateOf<String?>(null) }
                QuickPanel(
                    quick, remember { ComputerActions(controller, message, theme, hotkeys) }, theme.value, faces, onClose = { closeQuick() },
                    onOpenMain = {
                        closeQuick()
                        nav.show(if (quick.wroteNote) Tab.NOTES else Tab.TASKS)
                        showWindow()
                    },
                    movable = { head -> WindowDraggableArea { head() } },
                )
            }
        }

        if (windowVisible.value) {
            val windowState = rememberWindowState(width = 1080.dp, height = 760.dp, position = WindowPosition(Alignment.Center))
            Window(
                onCloseRequest = {
                    nav.leave()
                    windowVisible.value = false // keeps running in the notification area
                },
                title = "MyFolder",
                icon = AppIcon,
                state = windowState,
                onPreviewKeyEvent = { nav.onKey(it) },
                onKeyEvent = {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Spacebar && !it.isCtrlPressed && !it.isAltPressed && !it.isShiftPressed && nav.spaceMinimizes()) {
                        windowState.isMinimized = true
                        true
                    } else {
                        false
                    }
                },
            ) {
                androidx.compose.runtime.DisposableEffect(window) {
                    mainWindow.set(window)
                    onDispose { mainWindow.set(null) }
                }
                // Brought up when it is opened, and again whenever it is asked for while already open:
                // from the taskbar if it was minimised, and in front of other windows.
                LaunchedEffect(raiseRequests.value) {
                    windowState.isMinimized = false
                    window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
                    // Windows lets an app put itself in front only in some situations. Being on top
                    // for a moment brings the window up in the others too.
                    window.isAlwaysOnTop = true
                    window.toFront()
                    window.requestFocus()
                    window.isAlwaysOnTop = false
                }
                LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(420, 520) }
                MainScreen(controller, nav, theme, hotkeys)
            }
        }
    }
}

/**
 * MyFolder's icon in the notification area of the taskbar. Made directly with Java's own tray
 * support, because Compose's tray icon opens the window only on a double click: here a single
 * click with the left button opens it, and the right button opens the menu.
 */
private class AppTray(
    name: String,
    draw: (Int) -> java.awt.image.BufferedImage,
    private val onOpen: () -> Unit,
    menu: List<Pair<String, () -> Unit>>,
) {
    private val icon: java.awt.TrayIcon? = try {
        if (!java.awt.SystemTray.isSupported()) {
            null
        } else {
            val tray = java.awt.SystemTray.getSystemTray()
            val popup = java.awt.PopupMenu()
            for ((label, action) in menu) {
                popup.add(java.awt.MenuItem(label).apply { addActionListener { action() } })
            }
            val size = tray.trayIconSize.let { maxOf(it.width, it.height, 16) }
            java.awt.TrayIcon(draw(size), name, popup).apply {
                isImageAutoSize = true
                addMouseListener(object : java.awt.event.MouseAdapter() {
                    override fun mouseClicked(e: java.awt.event.MouseEvent) {
                        if (e.button == java.awt.event.MouseEvent.BUTTON1) onOpen()
                    }
                })
                // A double click, and a click on one of the icon's notifications, also open the window.
                addActionListener { onOpen() }
                tray.add(this)
            }
        }
    } catch (_: Exception) {
        null // no notification area on this system: the app still runs, and its window can be opened from the Start menu
    }

    fun tooltip(text: String) {
        icon?.toolTip = text
    }

    fun notify(text: String, warning: Boolean, title: String = "MyFolder") {
        icon?.displayMessage(title, text, if (warning) java.awt.TrayIcon.MessageType.WARNING else java.awt.TrayIcon.MessageType.INFO)
    }
}

private fun drawnIcon(size: Int, paint: (java.awt.Graphics2D, Float) -> Unit): java.awt.image.BufferedImage {
    val image = java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE)
        paint(g, size.toFloat())
    } finally {
        g.dispose()
    }
    return image
}

private fun round(s: Float, x: Float, y: Float, w: Float, h: Float, r: Float) =
    java.awt.geom.RoundRectangle2D.Float(x * s, y * s, w * s, h * s, r * s * 2, r * s * 2)

/** The same white folder on blue as the window's icon, drawn at the size the notification area uses. */
private fun drawFolderIcon(size: Int) = drawnIcon(size) { g, s ->
    g.color = java.awt.Color(0x25, 0x63, 0xEB)
    g.fill(round(s, 0f, 0f, 1f, 1f, 0.22f))
    g.color = java.awt.Color.WHITE
    g.fill(round(s, 0.20f, 0.26f, 0.30f, 0.20f, 0.05f))
    g.fill(round(s, 0.20f, 0.36f, 0.60f, 0.40f, 0.05f))
}

/** A sheet with lines of writing and a plus, in the phone's green so that it is not taken for the folder. */
private fun drawNoteIcon(size: Int) = drawnIcon(size) { g, s ->
    g.color = java.awt.Color(0x12, 0xB5, 0x98)
    g.fill(round(s, 0f, 0f, 1f, 1f, 0.22f))
    g.color = java.awt.Color.WHITE
    g.stroke = java.awt.BasicStroke(s * 0.09f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = g.draw(java.awt.geom.Line2D.Float(x1 * s, y1 * s, x2 * s, y2 * s))
    line(0.22f, 0.28f, 0.78f, 0.28f)
    line(0.22f, 0.50f, 0.50f, 0.50f)
    line(0.22f, 0.72f, 0.42f, 0.72f)
    line(0.72f, 0.48f, 0.72f, 0.82f)
    line(0.55f, 0.65f, 0.89f, 0.65f)
}

private fun openFolder(controller: Controller) {
    try {
        Desktop.getDesktop().open(controller.settings.folder.toFile())
    } catch (_: Exception) {
    }
}

/** Opens the trash. It is created only inside an existing shared folder, never together with one. */
private fun openTrash(controller: Controller) {
    try {
        if (!controller.folderIsVerified()) return // nothing is created in a missing or foreign folder
        val trash = controller.trashFolder
        java.nio.file.Files.createDirectories(trash)
        Desktop.getDesktop().open(trash.toFile())
    } catch (_: Exception) {
    }
}

internal val faces: Typefaces by lazy {
    fun face(name: String, weight: FontWeight) =
        Font(name, Controller::class.java.getResourceAsStream("/font/$name.ttf")!!.use { it.readBytes() }, weight)
    Typefaces(
        display = FontFamily(face("unbounded_medium", FontWeight.Medium)),
        text = FontFamily(face("sora_regular", FontWeight.Normal), face("sora_semibold", FontWeight.SemiBold)),
    )
}

@Composable
private fun MainScreen(controller: Controller, nav: Navigator, theme: MutableState<ThemeChoice>, hotkeys: Hotkeys) {
    val message = remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<AppState?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            // One failed read must not stop the window from updating for good.
            state = withContext(Dispatchers.IO) {
                try {
                    appState(controller.snapshot())
                } catch (e: Exception) {
                    val reason = e.message ?: e.javaClass.simpleName
                    // Even if nothing has ever been read, the user must see why.
                    state?.copy(readError = reason) ?: AppState(onPhone = false, version = CoreInfo.version, running = false, error = reason)
                }
            }
            delay(500)
        }
    }
    val actions = remember { ComputerActions(controller, message, theme, hotkeys) }
    Box(
        Modifier.fillMaxSize().acceptDroppedFiles { files ->
            message.value = sendAndDescribe(controller, files)
            nav.show(Tab.TRANSFER)
        },
    ) {
        MyFolderApp(state?.copy(message = message.value), actions, nav, theme.value, faces)
    }
}

internal fun appState(snapshot: Snapshot) = AppState(
    onPhone = false,
    version = CoreInfo.version,
    error = snapshot.error,
    linkState = snapshot.linkState,
    linkDetail = snapshot.linkDetail,
    peerName = snapshot.peerName,
    status = snapshot.status,
    problems = snapshot.problems,
    activity = snapshot.activity,
    storage = snapshot.storage,
    trashPolicy = snapshot.trashPolicy,
    conflicts = snapshot.conflicts,
    massDeletion = snapshot.massDeletion,
    sends = snapshot.sends,
    inbox = snapshot.inbox,
    folder = snapshot.folder,
    pairingSecret = snapshot.pairingSecret,
    autostart = snapshot.autostart,
    manualAddress = snapshot.manualAddress,
)

/** What the buttons do on the computer. */
private class ComputerActions(
    private val controller: Controller,
    private val message: MutableState<String?>,
    private val theme: MutableState<ThemeChoice>,
    private val hotkeys: Hotkeys,
) : AppActions() {
    private fun warn(text: String) = javax.swing.SwingUtilities.invokeLater {
        JOptionPane.showMessageDialog(null, text, "MyFolder", JOptionPane.WARNING_MESSAGE)
    }

    private fun chooseFolder(title: String, start: String): Path? {
        val chooser = JFileChooser(start)
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.dialogTitle = title
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile.toPath() else null
    }

    override fun beginPairing() = controller.beginPairing()
    override fun cancelPairing() = controller.cancelPairing()
    override fun unpair() = controller.unpair()
    override fun syncNow() = controller.syncNow()
    override fun openFolder() = openFolder(controller)

    override fun changeFolder() {
        val chosen = chooseFolder("Valitse jakokansio", controller.settings.folder.toString()) ?: return
        val objection = controller.folderObjection(chosen)
        if (objection != null) return warn(objection)
        if (controller.isCurrentFolder(chosen)) return
        val confirmed = !controller.hasContent(chosen) || JOptionPane.showConfirmDialog(
            null,
            "Kansiossa on jo tiedostoja. Ne yhdistetään puhelimen jakokansioon:\n" +
                "tämän kansion tiedostot kopioidaan puhelimeen ja puhelimen tiedostot tähän kansioon.\n\n" +
                "Otetaanko kansio käyttöön?",
            "MyFolder", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE,
        ) == JOptionPane.YES_OPTION
        if (confirmed) thread(isDaemon = true) { controller.changeFolder(chosen)?.let { warn(it) } }
    }

    override fun adoptFolder() {
        controller.adoptFolder()?.let { warn(it) }
    }

    override fun restoreMassDeletion() = controller.restoreMassDeletion()
    override fun confirmMassDeletion() = controller.confirmMassDeletion()
    override fun conflicts() = controller.conflicts()
    override fun resolveConflict(copyPath: String, choice: ConflictChoice): Boolean {
        controller.resolveConflict(copyPath, choice)
        return true
    }

    override fun deleteUnfinished() = controller.deleteUnfinished()
    override fun trashItems() = controller.trashItems()
    override fun trashPolicy() = controller.trashPolicy()
    override fun setTrashPolicy(policy: TrashPolicy): Boolean {
        controller.setTrashPolicy(policy)
        return true
    }
    override fun emptyTrash() = controller.emptyTrash()
    override fun deleteFromTrash(id: String) = controller.deleteFromTrash(id)
    override fun restoreFromTrash(id: String): Boolean {
        controller.restoreFromTrash(id)
        return true
    }
    override fun openTrashFolder() = openTrash(controller)

    override fun pickFiles() {
        val chooser = JFileChooser()
        chooser.fileSelectionMode = JFileChooser.FILES_ONLY
        chooser.isMultiSelectionEnabled = true
        chooser.dialogTitle = "Valitse puhelimeen lähetettävät tiedostot"
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return
        val files = chooser.selectedFiles.map { it.toPath() }
        thread(isDaemon = true) { message.value = sendAndDescribe(controller, files) }
    }

    override fun retrySend(id: String) = controller.retrySend(id)
    override fun cancelSend(id: String) = controller.cancelSend(id)

    override fun openInbox() {
        thread(isDaemon = true) {
            try {
                Files.createDirectories(controller.inbox)
                Desktop.getDesktop().open(controller.inbox.toFile())
            } catch (_: Exception) {
            }
        }
    }

    override fun pickInbox() {
        val chosen = chooseFolder("Valitse kansio puhelimesta lähetetyille tiedostoille", controller.inbox.toString()) ?: return
        thread(isDaemon = true) { controller.setInbox(chosen)?.let { warn(it) } }
    }

    override fun removeEvent(id: Long) = controller.removeActivity(id)
    override fun clearEvents() = controller.clearActivity()
    override fun setAutostart(on: Boolean) {
        controller.setAutostart(on)
    }
    override fun setManualAddress(address: String) = controller.setManualAddress(address)
    override fun setTheme(choice: ThemeChoice) {
        theme.value = choice
        thread(isDaemon = true) { controller.setTheme(choice.key) }
    }

    override fun notes(): NotesStore? = controller.notes
    override fun tasks(): TasksStore? = controller.tasks
    override fun hotkeys(): Hotkeys = hotkeys
    override fun hasOldTasks(): Boolean = controller.hasOldTasks()

    override fun importOldTasks(choose: Boolean, onDone: (String) -> Unit) {
        var chosen: Path? = null
        if (choose) {
            val chooser = JFileChooser()
            chooser.dialogTitle = "Valitse vanhasta Tehtävät-sovelluksesta viety tiedosto"
            chooser.fileFilter = javax.swing.filechooser.FileNameExtensionFilter("Tehtävät-sovelluksen tiedosto (*.json)", "json")
            if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return
            chosen = chooser.selectedFile.toPath()
        }
        thread(isDaemon = true) { onDone(controller.importOldTasks(chosen)) }
    }

    override fun exportTasks(onDone: (String) -> Unit) {
        val board = controller.tasks?.board ?: return onDone("MyFolder ei ole vielä käynnissä.")
        val chooser = JFileChooser()
        chooser.dialogTitle = "Tallenna tehtävät tiedostoon"
        chooser.selectedFile = java.io.File("MyFolder-tehtavat-${java.time.LocalDate.now()}.json")
        if (chooser.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile.toPath().let { if (it.fileName.toString().endsWith(".json")) it else it.resolveSibling("${it.fileName}.json") }
        if (Files.exists(file) && JOptionPane.showConfirmDialog(null, "Tiedosto ${file.fileName} on jo olemassa. Korvataanko se?", "MyFolder", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return
        thread(isDaemon = true) {
            onDone(
                try {
                    Files.write(file, OldTasks.export(board))
                    "Tallennettu: $file"
                } catch (e: java.io.IOException) {
                    "Tallennus ei onnistunut: ${e.message ?: e.javaClass.simpleName}"
                },
            )
        }
    }

    override fun openNotesFolder() {
        try {
            if (!controller.folderIsVerified()) return // nothing is created in a missing or foreign folder
            val folder = controller.notes?.folder ?: return
            Files.createDirectories(folder)
            Desktop.getDesktop().open(folder.toFile())
        } catch (_: Exception) {
        }
    }

    @Composable
    override fun PairingCode(secret: String) = QrCode(QR_PREFIX + secret, Modifier.size(240.dp))
}

/** Queues [files] for the phone and says in one line what became of them. */
private fun sendAndDescribe(controller: Controller, files: List<java.nio.file.Path>): String {
    val outcome = controller.sendFiles(files)
    val parts = ArrayList<String>()
    if (outcome.queued.isNotEmpty()) parts += "Lisätty lähetysjonoon: ${nameOrCount(outcome.queued)}."
    if (outcome.refused.isNotEmpty()) parts += "Ei voitu lisätä: ${nameOrCount(outcome.refused)}. Vain tiedostoja voi lähettää, ei kansioita."
    return parts.joinToString(" ")
}

private fun nameOrCount(names: List<String>): String = if (names.size == 1) names[0] else Texts.files(names.size)

/** One notification per kind of event, however many files it was about. */
private fun noticeTexts(notices: List<Notice>, connected: Boolean): List<String> {
    val texts = ArrayList<String>()
    fun names(kind: Notice.Kind) = notices.filter { it.kind == kind }.map { it.name }
    names(Notice.Kind.QUEUED).takeIf { it.isNotEmpty() }?.let {
        texts += if (connected) "Lähetetään puhelimeen: ${nameOrCount(it)}"
        else "Jonossa puhelimeen: ${nameOrCount(it)}. Lähtee, kun puhelin on yhteydessä."
    }
    names(Notice.Kind.REFUSED).takeIf { it.isNotEmpty() }?.let {
        texts += "Ei voitu lähettää: ${nameOrCount(it)}. Vain tiedostoja voi lähettää, ei kansioita."
    }
    names(Notice.Kind.DELIVERED).takeIf { it.isNotEmpty() }?.let { texts += "Perillä puhelimessa: ${nameOrCount(it)}" }
    names(Notice.Kind.ARRIVED).takeIf { it.isNotEmpty() }?.let { texts += "Vastaanotettu puhelimesta: ${nameOrCount(it)}" }
    return texts
}

/** Files dragged from Windows and dropped anywhere on the window are handed to [onFiles]. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Modifier.acceptDroppedFiles(onFiles: (List<java.nio.file.Path>) -> Unit): Modifier {
    val target = remember {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = try {
                    val data = event.awtTransferable
                    if (!data.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
                    (data.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<java.io.File>().map { it.toPath() }
                } catch (_: Exception) {
                    return false
                }
                if (files.isEmpty()) return false
                thread(isDaemon = true) { onFiles(files) }
                return true
            }
        }
    }
    return this.dragAndDropTarget(shouldStartDragAndDrop = { true }, target = target)
}

private fun trayStatus(snapshot: Snapshot): String = when {
    snapshot.error != null -> "virhe"
    snapshot.problems.any { it.kind == ProblemKind.FOLDER_MISSING } -> "jakokansio puuttuu"
    snapshot.problems.any { it.kind == ProblemKind.UNREADABLE && it.path.isEmpty() } -> "jakokansiota ei voi lukea"
    snapshot.linkState == LinkState.NOT_PAIRED -> "ei paritettu"
    snapshot.linkState == LinkState.PAIRING -> "paritus käynnissä"
    snapshot.linkState == LinkState.REFUSED -> "puhelin ei hyväksy yhteyttä"
    snapshot.linkState == LinkState.WAITING -> "odottaa puhelinta"
    snapshot.massDeletion != null -> "suuri poisto odottaa vahvistusta"
    snapshot.status != null -> Texts.statusShort(snapshot.status, snapshot.sends).replaceFirstChar { it.lowercase() }
    else -> "ajan tasalla"
}

/** Something the user has to act on, or null. */
private fun trayAlert(snapshot: Snapshot): String? = when {
    snapshot.problems.any { it.kind == ProblemKind.FOLDER_MISSING } ->
        "Jakokansiota ei löydy. Synkronointi on pysähdyksissä. Avaa MyFolder."
    snapshot.problems.any { it.kind == ProblemKind.UNREADABLE && it.path.isEmpty() } ->
        "Jakokansiota ei voi lukea. Synkronointi on pysähdyksissä."
    snapshot.linkState == LinkState.REFUSED -> "Puhelin ei hyväksy yhteyttä. Avaa MyFolder."
    snapshot.massDeletion != null ->
        "Jakokansiosta poistui paljon tiedostoja kerralla. Poisto odottaa vahvistustasi. Avaa MyFolder."
    snapshot.problems.any { it.kind == ProblemKind.NO_SPACE } -> "Levytila ei riitä synkronointiin."
    else -> null
}

@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0) }
    Canvas(modifier.background(Color.White)) {
        val cell = minOf(size.width / matrix.width, size.height / matrix.height)
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix.get(x, y)) {
                    drawRect(Color.Black, topLeft = Offset(x * cell, y * cell), size = Size(cell + 0.5f, cell + 0.5f))
                }
            }
        }
    }
}

/** The app icon, drawn in code: a white folder on blue. */
private object AppIcon : Painter() {
    override val intrinsicSize: Size = Size(256f, 256f)

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        drawRoundRect(color = Color(0xFF2563EB), cornerRadius = CornerRadius(w * 0.22f, h * 0.22f))
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(w * 0.20f, h * 0.26f),
            size = Size(w * 0.30f, h * 0.20f),
            cornerRadius = CornerRadius(w * 0.05f, h * 0.05f),
        )
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(w * 0.20f, h * 0.36f),
            size = Size(w * 0.60f, h * 0.40f),
            cornerRadius = CornerRadius(w * 0.05f, h * 0.05f),
        )
    }
}
