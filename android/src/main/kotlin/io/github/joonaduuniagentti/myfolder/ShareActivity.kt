package io.github.joonaduuniagentti.myfolder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.send.Courier
import io.github.joonaduuniagentti.myfolder.core.sync.Names
import io.github.joonaduuniagentti.myfolder.core.sync.FolderCheck
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * MyFolder's two entries in Android's share menu.
 *
 * "Jakokansio" copies what was shared into the shared folder, from where it syncs to the
 * computer like any other file and stays on both devices.
 *
 * "Lähetä tietokoneelle" (the same screen, started under the name [SEND_ALIAS]) sends the
 * file to the computer's folder for received files. Nothing is added to the shared folder;
 * the copy made for sending is deleted once the computer has the file.
 *
 * "Uusi muistiinpano" ([NOTE_ALIAS]) makes a note of the shared text or link.
 *
 * The original stays where it is: Android only lends a shared file for reading.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val toComputer = intent.component?.className == SEND_ALIAS
        val toNote = intent.component?.className == NOTE_ALIAS

        if (!NodeHolder.hasStorageAccess() || (toComputer && !NodeHolder.canRun(this))) {
            Toast.makeText(this, "Avaa MyFolder ja anna tarvittavat luvat ensin.", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        // Only files that another app lends through Android's own sharing are accepted. A plain
        // file path would be opened with MyFolder's rights, and MyFolder's own data is never shared.
        val uris = sharedUris().filter { uri ->
            uri.scheme == "content" && uri.authority?.contains(packageName, ignoreCase = true) != true
        }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (uris.isEmpty() && text.isNullOrBlank()) {
            Toast.makeText(this, "Ei mitään tallennettavaa.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: ""
        showProgress(
            when {
                toComputer -> "Valmistellaan lähetystä tietokoneelle…"
                toNote -> "Tallennetaan muistiinpanoksi…"
                else -> "Kopioidaan jakokansioon…"
            },
        )
        setFinishOnTouchOutside(false)
        val app = applicationContext
        // The activity stays open until the copy is done: the permission to read
        // the shared files is tied to it.
        thread(name = "myfolder-share") {
            val message = try {
                when {
                    toComputer -> sendToComputer(app, uris, text)
                    toNote -> saveAsNote(app, uris, subject, text)
                    else -> saveToFolder(app, uris, text)
                }
            } catch (e: Exception) {
                if (toNote) Texts.noteProblem(e) else "Ei onnistunut: ${e.message ?: e.javaClass.simpleName}"
            }
            // Started while this window is still open: Android lets an app start its background
            // service only while it has something on screen.
            SyncService.start(app)
            runOnUiThread {
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun saveToFolder(app: Context, uris: List<Uri>, text: String?): String {
        val saved = ShareImporter.save(app, uris, text)
        NodeHolder.node?.engine?.requestScan()
        return when {
            saved == ShareImporter.FOLDER_MISSING -> "Jakokansiota ei löydy. Avaa MyFolder."
            saved == 0 -> "Tallennus jakokansioon epäonnistui."
            saved == 1 -> "Lisätty jakokansioon."
            else -> "Lisätty jakokansioon: $saved tiedostoa."
        }
    }

    companion object {
        /** The name under which the share menu starts this screen for "Lähetä tietokoneelle". */
        const val SEND_ALIAS = "io.github.joonaduuniagentti.myfolder.SendActivity"

        /** The same for "Uusi muistiinpano". */
        const val NOTE_ALIAS = "io.github.joonaduuniagentti.myfolder.NoteActivity"

        /** A longer text than this belongs in a file, not in a note. */
        private const val MAX_NOTE_BYTES = 500_000

        /** Makes a note of shared text and returns what to tell the user. */
        fun saveAsNote(app: Context, uris: List<Uri>, subject: String, text: String?): String {
            val node = NodeHolder.ensureStarted(app) ?: return "MyFolder ei käynnisty. Avaa MyFolder ja katso, mitä se kertoo."
            val content = text?.takeIf { it.isNotBlank() } ?: uris.firstOrNull()?.let { uri ->
                app.contentResolver.openInputStream(uri)?.use { input ->
                    // Read by hand: a method that stops at a limit is missing from older phones.
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(1 shl 14)
                    while (out.size() <= MAX_NOTE_BYTES) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                    }
                    if (out.size() > MAX_NOTE_BYTES) return "Tiedosto on liian pitkä muistiinpanoksi. Valitse Jakokansio."
                    out.toString("UTF-8")
                }
            }
            if (content.isNullOrBlank()) return "Ei mitään tallennettavaa."
            node.notes.create(if (subject.length <= 200) subject.replace('\n', ' ').trim() else "", content.trim())
            return "Tallennettu muistiinpanoksi."
        }

        /** Queues what was shared for the computer and returns what to tell the user. */
        fun sendToComputer(app: Context, uris: List<Uri>, text: String?): String {
            val node = NodeHolder.ensureStarted(app) ?: return "MyFolder ei käynnisty. Avaa MyFolder ja katso, mitä se kertoo."
            if (!node.peers.isPaired) return "Tietokonetta ei ole vielä paritettu. Avaa MyFolder ja parita se ensin."
            val result = ShareImporter.send(app, node.courier, uris, text)
            if (result.sent == 0) {
                return "Lähetyksen valmistelu ei onnistunut. Onko puhelimen tallennustila täynnä?"
            }
            val what = if (result.sent == 1) result.firstName ?: "1 tiedosto" else "${result.sent} tiedostoa"
            val left = if (result.failed > 0) " Osaa ei voitu lukea (${result.failed})." else ""
            return if (node.linkState == LinkState.CONNECTED) {
                "Lähetetään tietokoneelle: $what.$left"
            } else {
                "Jonossa tietokoneelle: $what. Lähtee, kun tietokone on yhteydessä.$left"
            }
        }
    }

    @Suppress("DEPRECATION") // the typed variants need API 33; these work on every supported version
    private fun sharedUris(): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.filterNotNull() ?: emptyList()
        else -> emptyList()
    }

    private fun showProgress(label: String) {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(padding, padding, padding, padding)
        }
        layout.addView(ProgressBar(this))
        layout.addView(TextView(this).apply {
            text = label
            setPadding(0, padding / 2, 0, 0)
        })
        setContentView(layout)
    }
}

/** Writes shared files and text into the shared folder. */
object ShareImporter {
    /** Returned by [save] when there is no usable shared folder to save into. */
    const val FOLDER_MISSING = -1
    private const val MAX_NAME = 120

    /** Returns how many items were saved. */
    fun save(context: Context, uris: List<Uri>, text: String?): Int {
        val folder = NodeHolder.sharedFolder()
        // A missing shared folder is never recreated here: the app must first ask the user
        // whether the folder was moved (see the folder check in the sync engine).
        // The same holds when the app is not running: the folder's id is compared right here.
        if (!folder.isDirectory || NodeHolder.node?.engine?.folderProblem() != null ||
            !FolderCheck.matches(folder.toPath(), NodeHolder.stateDir(context))
        ) {
            return FOLDER_MISSING
        }
        val tmpDir = File(File(folder, Names.META_DIR), "tmp")
        if (!tmpDir.mkdirs() && !tmpDir.isDirectory) return 0
        var saved = 0
        val written = ArrayList<String>()

        for (uri in uris) {
            try {
                val name = Names.safeFileName(
                    displayName(context, uri) ?: "Jaettu tiedosto ${Names.stamp(System.currentTimeMillis())}", "Jaettu tiedosto", MAX_NAME,
                )
                // Written under a temporary name inside MyFolder's own directory and then moved,
                // so the sync never sees a half-copied file.
                val temp = File.createTempFile("share-", ".part", tmpDir)
                try {
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
                    input.use { source -> temp.outputStream().use { target -> source.copyTo(target, 1 shl 16) } }
                    val target = firstFree(folder, name)
                    if (!temp.renameTo(target)) throw IOException("cannot move into the shared folder")
                    written += target.path
                    saved++
                } finally {
                    temp.delete() // a no-op after a successful move; removes a half-written copy otherwise
                }
            } catch (_: Exception) {
                // Skip this item; the count tells the user if something was left out.
            }
        }

        if (uris.isEmpty() && !text.isNullOrBlank()) {
            try {
                // Named by date and time so that shared notes and links sort in the order they were saved.
                val target = firstFree(folder, "Jaettu teksti ${Names.stamp(System.currentTimeMillis())}.txt")
                val temp = File.createTempFile("share-", ".part", tmpDir)
                try {
                    temp.writeText(text)
                    if (temp.renameTo(target)) {
                        written += target.path
                        saved++
                    }
                } finally {
                    temp.delete() // gone already if it was moved into place; removed if anything failed
                }
            } catch (_: Exception) {
            }
        }

        if (written.isNotEmpty()) MediaScannerConnection.scanFile(context, written.toTypedArray(), null, null)
        return saved
    }

    private fun displayName(context: Context, uri: Uri): String? {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    /** How many items were queued for the computer, how many could not be read, and the first one's name. */
    class SendResult(val sent: Int, val failed: Int, val firstName: String?)

    /**
     * Queues shared files or text for the computer. Each file is copied into the app's own
     * storage (Android lends it only for a moment); the copy is deleted when the computer has it.
     */
    fun send(context: Context, courier: Courier, uris: List<Uri>, text: String?): SendResult {
        var sent = 0
        var failed = 0
        var first: String? = null
        for (uri in uris) {
            try {
                val name = Names.safeFileName(
                    displayName(context, uri) ?: "Jaettu tiedosto ${Names.stamp(System.currentTimeMillis())}", "Jaettu tiedosto", MAX_NAME,
                )
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
                input.use { courier.queueStream(name, lastModified(context, uri), it) }
                sent++
                if (first == null) first = name
            } catch (_: Exception) {
                failed++ // the count tells the user if something was left out
            }
        }
        if (uris.isEmpty() && !text.isNullOrBlank()) {
            try {
                val now = System.currentTimeMillis()
                val name = "Jaettu teksti ${Names.stamp(now)}.txt"
                courier.queueStream(name, now, text.byteInputStream())
                sent++
                first = name
            } catch (_: Exception) {
                failed++
            }
        }
        return SendResult(sent, failed, first)
    }

    /** When the shared file was last changed, in milliseconds, or 0 if its app does not tell. */
    private fun lastModified(context: Context, uri: Uri): Long {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return 0
                val exact = cursor.getColumnIndex("last_modified") // files and documents: milliseconds
                if (exact >= 0 && !cursor.isNull(exact)) return cursor.getLong(exact)
                val seconds = cursor.getColumnIndex("date_modified") // photos and other media: seconds
                if (seconds >= 0 && !cursor.isNull(seconds)) return cursor.getLong(seconds) * 1000
            }
        } catch (_: Exception) {
        }
        return 0
    }

    /** "photo.jpg", then "photo (2).jpg", "photo (3).jpg", ... */
    private fun firstFree(folder: File, name: String): File {
        var candidate = File(folder, name)
        var number = 2
        while (candidate.exists()) {
            candidate = File(folder, Names.numbered(name, number++))
        }
        return candidate
    }
}
