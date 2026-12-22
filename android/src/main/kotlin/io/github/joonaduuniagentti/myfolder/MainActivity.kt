package io.github.joonaduuniagentti.myfolder

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.joonaduuniagentti.myfolder.core.CoreInfo
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.crypto.Pairing
import io.github.joonaduuniagentti.myfolder.core.net.PrivateNet
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.DestinationResult
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictChoice
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import io.github.joonaduuniagentti.myfolder.core.tasks.OldTasks
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import io.github.joonaduuniagentti.myfolder.ui.AppActions
import io.github.joonaduuniagentti.myfolder.ui.AppState
import io.github.joonaduuniagentti.myfolder.ui.MyFolderApp
import io.github.joonaduuniagentti.myfolder.ui.Navigator
import io.github.joonaduuniagentti.myfolder.ui.Permissions
import io.github.joonaduuniagentti.myfolder.ui.Tab
import io.github.joonaduuniagentti.myfolder.ui.ThemeChoice
import io.github.joonaduuniagentti.myfolder.ui.Typefaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Prefix of the text inside the pairing QR code shown by the computer. */
private const val QR_PREFIX = "MYFOLDER1:"

class MainActivity : ComponentActivity() {
    private var message by mutableStateOf<String?>(null)

    private var permissionAskedAt = 0L

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // After two refusals Android no longer shows the question and answers "no" at once.
        // The button would then seem dead, so the app's settings page is opened instead.
        if (!granted && System.currentTimeMillis() - permissionAskedAt < 600) openAppSettings()
        startIfReady()
    }

    private fun askPermission(permission: String) {
        permissionAskedAt = System.currentTimeMillis()
        permissionLauncher.launch(permission)
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            message = "Salli lupa sovelluksen asetuksista kohdasta Luvat."
        } catch (_: ActivityNotFoundException) {
        }
    }

    /** True while the window is on screen; the status is only polled then. */
    private var onScreen by mutableStateOf(false)

    override fun onStart() {
        super.onStart()
        onScreen = true
    }

    override fun onStop() {
        onScreen = false
        if (!isChangingConfigurations) AppUi.nav.leave() // turning the phone is not leaving
        super.onStop()
    }

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents != null) pairWith(contents)
    }

    /** Files chosen in the app itself for sending to the computer. */
    private val filesLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val app = applicationContext
            message = "Valmistellaan lähetystä…"
            // The files are read on a background thread while this screen, which was lent them, stays open.
            Thread({
                message = try {
                    ShareActivity.sendToComputer(app, uris, null)
                } catch (e: Exception) {
                    "Ei onnistunut: ${e.message ?: e.javaClass.simpleName}"
                }
            }, "myfolder-ui").start()
        }
    }

    /** The file of the old "Tehtävät" app, chosen for importing. */
    private var importDone: (String) -> Unit = {}
    private val oldTasksLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val done = importDone
            Thread({
                val outcome = try {
                    val node = NodeHolder.node
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (node == null) "MyFolder ei ole vielä käynnissä."
                    else if (bytes == null) "Tiedostoa ei voitu lukea."
                    else OldTasks.take(bytes, node.tasks, node.notes)
                } catch (e: Exception) {
                    "Tiedostoa ei voitu lukea: ${e.message ?: e.javaClass.simpleName}"
                }
                done(outcome)
            }, "myfolder-ui").start()
        }
    }

    /** The place chosen for a file of the tasks. */
    private var exportDone: (String) -> Unit = {}
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val done = exportDone
            val board = NodeHolder.node?.tasks?.board
            Thread({
                done(
                    try {
                        if (board == null) {
                            "MyFolder ei ole vielä käynnissä."
                        } else {
                            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(OldTasks.export(board)) }
                            "Tallennettu."
                        }
                    } catch (e: Exception) {
                        "Tallennus ei onnistunut: ${e.message ?: e.javaClass.simpleName}"
                    },
                )
            }, "myfolder-ui").start()
        }
    }

    /** A folder chosen for the files that the computer sends. */
    private val inboxLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val folder = folderOfTree(uri)
            if (folder == null) {
                message = "Valitse kansio puhelimen sisäisestä tallennustilasta."
            } else {
                Thread({ message = setInbox(folder) }, "myfolder-ui").start()
            }
        }
    }

    /** The folder behind what Android's folder picker returned, if it is on the phone's own storage. */
    private fun folderOfTree(uri: Uri): java.io.File? = try {
        val id = android.provider.DocumentsContract.getTreeDocumentId(uri) // for example "primary:Download/Tietokoneelta"
        if (uri.authority == "com.android.externalstorage.documents" && id.startsWith("primary:")) {
            java.io.File(android.os.Environment.getExternalStorageDirectory(), id.removePrefix("primary:"))
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

    private fun setInbox(folder: java.io.File): String = when (NodeHolder.node?.courier?.setDestination(folder.toPath())) {
        DestinationResult.OK -> "Tietokoneelta lähetetyt tiedostot tallennetaan nyt kansioon ${NodeHolder.folderLabel(folder)}."
        DestinationResult.INSIDE_SHARED_FOLDER ->
            "Kansio ei voi olla jakokansio eikä sen sisällä: tiedostot synkronoituisivat heti takaisin tietokoneelle. Valitse toinen kansio."
        DestinationResult.NOT_WRITABLE -> "Tähän kansioon ei voi tallentaa. Valitse toinen kansio."
        null -> "MyFolder ei ole vielä käynnissä."
    }

    /** Shows [folder] in the phone's own file app. */
    private fun openFolder(folder: java.io.File) {
        val root = android.os.Environment.getExternalStorageDirectory().path
        val inside = folder.path.removePrefix(root).trim('/')
        try {
            val uri = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$inside")
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR))
            return
        } catch (_: Exception) {
        }
        try {
            startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (_: Exception) {
            message = "Kansio on ${NodeHolder.folderLabel(folder)}. Avaa se puhelimen Tiedostot-sovelluksella."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUi.load(applicationContext)
        if (savedInstanceState == null) follow(intent)
        val actions = PhoneActions()
        setContent {
            val theme = AppUi.theme
            val dark = theme == ThemeChoice.DARK || (theme == ThemeChoice.SYSTEM && isSystemInDarkTheme())
            // The clock and the battery on the phone's own bar must stand out from the background.
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(style, style)
            }
            // The text of a note with a password stays out of the pictures of open apps.
            val secret = AppUi.nav.note?.isLocked == true
            LaunchedEffect(secret) { hideFromRecents(secret) }
            val visible = onScreen
            var state by remember { mutableStateOf<AppState?>(null) }
            LaunchedEffect(visible) {
                while (visible) { // no polling while the app is in the background
                    // One failed read must not stop the screen from updating for good.
                    state = try {
                        withContext(Dispatchers.IO) { readState(applicationContext) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val reason = e.message ?: e.javaClass.simpleName
                        // Even if nothing has ever been read, the user must see why.
                        state?.copy(readError = reason) ?: AppState(onPhone = true, version = CoreInfo.version, running = false, error = reason)
                    }
                    delay(700)
                }
            }
            MyFolderApp(state?.copy(message = message), actions, AppUi.nav, theme, AppUi.faces, visible)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(!hide)
        } else if (hide) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Goes where the widget, the icon's shortcut or a notification asks. */
    private fun follow(intent: Intent?) {
        // Opened again from the list of recent apps: what the widget once asked for has been done.
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (intent?.action) {
            ACTION_NEW_NOTE -> AppUi.nav.newNote()
            ACTION_OPEN_NOTE -> intent.getStringExtra(EXTRA_NOTE)?.let { AppUi.nav.openNote(it) }
            ACTION_SHOW_NOTES -> AppUi.nav.show(Tab.NOTES)
            ACTION_NEW_TASK -> AppUi.nav.newTask()
            ACTION_OPEN_TASK -> intent.getStringExtra(EXTRA_TASK)?.let { AppUi.nav.showTask(it) }
            ACTION_SHOW_TASKS -> AppUi.nav.show(Tab.TASKS)
        }
    }

    /** What the buttons do on the phone. */
    private inner class PhoneActions : AppActions() {
        private val engine get() = NodeHolder.node?.engine
        private val courier get() = NodeHolder.node?.courier

        override fun askStorage() = askStorageAccess()
        override fun askLocalNetwork() = askPermission(NodeHolder.LOCAL_NETWORK_PERMISSION)
        override fun askNotifications() {
            if (Build.VERSION.SDK_INT >= 33) askPermission(Manifest.permission.POST_NOTIFICATIONS)
        }
        override fun askBattery() = askBatteryExemption()
        override fun openBatterySettings() = this@MainActivity.openBatterySettings()
        override fun acknowledgeClosed() = NodeHolder.acknowledgeClosedBySystem(applicationContext)

        override fun scanCode() = this@MainActivity.scanCode()
        override fun pairWith(code: String) = this@MainActivity.pairWith(code)
        override fun unpair() {
            NodeHolder.node?.unpair()
            message = null
        }

        override fun syncNow() {
            engine?.requestScan()
        }
        override fun adoptFolder() = NodeHolder.adoptFolder()
        override fun restoreMassDeletion() {
            engine?.restoreMassDeletion()
        }
        override fun confirmMassDeletion() {
            engine?.confirmMassDeletion()
        }
        override fun conflicts() = fileConflicts()
        override fun resolveConflict(copyPath: String, choice: ConflictChoice): Boolean {
            engine?.resolveConflict(copyPath, choice)
            return true
        }

        override fun deleteUnfinished() = engine?.deleteUnfinished() == true
        override fun trashItems() = engine?.trashItems() ?: emptyList()
        override fun trashPolicy() = engine?.trashPolicy()
        override fun setTrashPolicy(policy: TrashPolicy): Boolean {
            engine?.setTrashPolicy(policy)
            return engine != null
        }
        override fun emptyTrash() = engine?.emptyTrash() == true
        override fun deleteFromTrash(id: String) = (engine?.deleteFromTrash(listOf(id)) ?: 0) > 0
        override fun restoreFromTrash(id: String): Boolean {
            engine?.restoreFromTrash(id)
            return engine != null
        }

        override fun pickFiles() {
            try {
                filesLauncher.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                message = "Puhelimessa ei ole tiedostojen valitsinta. Käytä jakovalikkoa: Lähetä tietokoneelle."
            }
        }
        override fun retrySend(id: String) {
            courier?.retry(id)
        }
        override fun cancelSend(id: String) {
            courier?.cancel(id)
        }
        override fun openInbox() = openFolder(courier?.destination()?.toFile() ?: NodeHolder.defaultInbox())
        override fun pickInbox() {
            try {
                inboxLauncher.launch(null)
            } catch (_: ActivityNotFoundException) {
                message = "Puhelimessa ei ole kansion valitsinta."
            }
        }
        override fun resetInbox() {
            Thread({ message = setInbox(NodeHolder.defaultInbox()) }, "myfolder-ui").start()
        }

        override fun removeEvent(id: Long) = NodeHolder.activity.remove(id)
        override fun clearEvents() = NodeHolder.activity.clear()
        override fun setTheme(choice: ThemeChoice) = AppUi.choose(applicationContext, choice)
        override fun notes(): NotesStore? = NodeHolder.node?.notes
        override fun tasks(): TasksStore? = NodeHolder.node?.tasks

        override fun importOldTasks(choose: Boolean, onDone: (String) -> Unit) {
            importDone = onDone
            try {
                oldTasksLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
            } catch (_: ActivityNotFoundException) {
                onDone("Puhelimessa ei ole tiedostojen valitsinta.")
            }
        }

        override fun exportTasks(onDone: (String) -> Unit) {
            exportDone = onDone
            try {
                exportLauncher.launch("MyFolder-tehtavat-${java.time.LocalDate.now()}.json")
            } catch (_: ActivityNotFoundException) {
                onDone("Puhelimessa ei ole tiedostojen valitsinta.")
            }
        }

        @Composable
        override fun OnBack(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)
    }

    override fun onResume() {
        super.onResume()
        startIfReady()
        NodeHolder.node?.engine?.requestScan()
        NodeHolder.arrivalsSeen(this)
    }

    /** Starts the background service as soon as the required permissions are in place. */
    private fun startIfReady() {
        if (NodeHolder.canRun(this)) {
            SyncService.start(this)
            NodeHolder.startAsync(this)
        }
    }

    private fun askStorageAccess() {
        val packageUri = Uri.parse("package:$packageName")
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun askBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /** Where the phone's own limits on background work are set for this app. */
    private fun openBatterySettings() {
        val power = getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(packageName)) {
            askBatteryExemption()
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun scanCode() {
        val options = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Osoita kamera tietokoneen näyttämään koodiin")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
        scanLauncher.launch(options)
    }

    /** Opens pairing with a code that was scanned or typed. */
    private fun pairWith(input: String) {
        val secret = input.trim().removePrefix(QR_PREFIX)
        val node = NodeHolder.node
        message = when {
            node == null -> "MyFolder ei ole vielä käynnissä. Anna ensin tarvittavat luvat."
            !Pairing.isValidSecret(secret) -> "Koodi ei kelpaa. Tarkista, että luit tietokoneen MyFolderin näyttämän koodin."
            else -> {
                node.beginPairing(secret)
                AppUi.nav.show(Tab.HOME) // where the state and this message are seen
                "Koodi luettu. Odotetaan tietokonetta. Varmista, että se on tämän puhelimen hotspotissa."
            }
        }
    }

    companion object {
        const val ACTION_NEW_NOTE = "io.github.joonaduuniagentti.myfolder.NEW_NOTE"
        const val ACTION_OPEN_NOTE = "io.github.joonaduuniagentti.myfolder.OPEN_NOTE"
        const val ACTION_SHOW_NOTES = "io.github.joonaduuniagentti.myfolder.SHOW_NOTES"
        const val EXTRA_NOTE = "note"
        const val ACTION_NEW_TASK = "io.github.joonaduuniagentti.myfolder.NEW_TASK"
        const val ACTION_OPEN_TASK = "io.github.joonaduuniagentti.myfolder.OPEN_TASK"
        const val ACTION_SHOW_TASKS = "io.github.joonaduuniagentti.myfolder.SHOW_TASKS"
        const val EXTRA_TASK = "task"
    }
}

/** Two versions of one file. Notes are left out: they show their versions in their own list. Tasks are joined by themselves. */
private fun fileConflicts() = NodeHolder.node?.engine?.conflicts()?.filterNot { Names.isOwn(it.copyPath) } ?: emptyList()

private fun readState(context: Context): AppState {
    val node = NodeHolder.node
    val power = context.getSystemService(PowerManager::class.java)
    return AppState(
        onPhone = true,
        version = CoreInfo.version,
        permissions = Permissions(
            storage = NodeHolder.hasStorageAccess(),
            localNetwork = NodeHolder.hasLocalNetworkAccess(context),
            notifications = Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            battery = power.isIgnoringBatteryOptimizations(context.packageName),
        ),
        running = node != null,
        error = NodeHolder.error,
        linkState = node?.linkState ?: LinkState.NOT_PAIRED,
        linkDetail = node?.linkDetail ?: "",
        peerName = node?.peers?.name,
        status = node?.engine?.status(),
        problems = node?.engine?.problems() ?: emptyList(),
        activity = NodeHolder.activity.entries(),
        addresses = PrivateNet.localAddresses().map { it.address },
        storage = node?.engine?.storage(),
        trashPolicy = node?.engine?.trashPolicy(),
        conflicts = fileConflicts(),
        massDeletion = node?.engine?.massDeletion(),
        // Only once the devices are paired: before that there is nothing the closing could have interrupted.
        closedBySystemAt = if (node?.peers?.isPaired == true) NodeHolder.closedBySystemAt(context) else null,
        sends = NodeHolder.sendStatus(),
        inbox = NodeHolder.folderLabel(node?.courier?.destination()?.toFile() ?: NodeHolder.defaultInbox()),
        inboxIsDefault = node?.courier?.destination()?.let { it == NodeHolder.defaultInbox().toPath().toAbsolutePath().normalize() } ?: true,
        folder = NodeHolder.folderLabel(NodeHolder.sharedFolder()),
    )
}

/** What the screens keep for as long as the app runs, also when the phone is turned. */
object AppUi {
    private const val KEY_THEME = "theme"
    val nav = Navigator()
    var theme by mutableStateOf(ThemeChoice.DARK)
        private set
    val faces = Typefaces(
        display = FontFamily(Font(R.font.unbounded_medium, FontWeight.Medium)),
        text = FontFamily(Font(R.font.sora_regular, FontWeight.Normal), Font(R.font.sora_semibold, FontWeight.SemiBold)),
    )

    private fun prefs(context: Context) = context.getSharedPreferences("myfolder", Context.MODE_PRIVATE)

    fun load(context: Context) {
        theme = ThemeChoice.of(prefs(context).getString(KEY_THEME, null))
    }

    fun choose(context: Context, choice: ThemeChoice) {
        theme = choice
        prefs(context).edit().putString(KEY_THEME, choice.key).apply()
    }
}
