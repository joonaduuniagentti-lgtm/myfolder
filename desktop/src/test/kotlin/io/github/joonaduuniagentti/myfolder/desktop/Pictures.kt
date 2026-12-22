package io.github.joonaduuniagentti.myfolder.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import io.github.joonaduuniagentti.myfolder.core.app.ActivityLog
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.notes.NoteContent
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.send.Outgoing
import io.github.joonaduuniagentti.myfolder.core.send.SendProblem
import io.github.joonaduuniagentti.myfolder.core.send.SendState
import io.github.joonaduuniagentti.myfolder.core.send.SendStatus
import io.github.joonaduuniagentti.myfolder.core.sync.EngineStatus
import io.github.joonaduuniagentti.myfolder.core.sync.StorageInfo
import io.github.joonaduuniagentti.myfolder.core.sync.TransferProgress
import io.github.joonaduuniagentti.myfolder.core.sync.TrashItem
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import io.github.joonaduuniagentti.myfolder.core.sync.TrashStats
import io.github.joonaduuniagentti.myfolder.core.tasks.Board
import io.github.joonaduuniagentti.myfolder.core.tasks.Repeat
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import io.github.joonaduuniagentti.myfolder.ui.AppActions
import io.github.joonaduuniagentti.myfolder.ui.AppState
import io.github.joonaduuniagentti.myfolder.ui.MyFolderApp
import io.github.joonaduuniagentti.myfolder.ui.Navigator
import io.github.joonaduuniagentti.myfolder.ui.OpenNote
import io.github.joonaduuniagentti.myfolder.ui.Permissions
import io.github.joonaduuniagentti.myfolder.ui.QuickPanel
import io.github.joonaduuniagentti.myfolder.ui.QuickState
import io.github.joonaduuniagentti.myfolder.ui.Tab
import io.github.joonaduuniagentti.myfolder.ui.TaskMenu
import io.github.joonaduuniagentti.myfolder.ui.TasksUi
import io.github.joonaduuniagentti.myfolder.ui.ThemeChoice
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/**
 * Draws the screens of both apps into pictures, with made-up content and without a window, so
 * that the look can be checked while it is being made. Run by the pipeline ([kuvat]).
 */
fun main(args: Array<String>) {
    val out = File(args[0]).apply { mkdirs() }
    val base = Files.createTempDirectory("pictures")
    var time = System.currentTimeMillis() - 3 * 24 * 3600_000L
    val store = NotesStore(base, clock = { time }, iterations = 1000)
    fun note(title: String, body: String, after: Long): String {
        time += after
        return store.newNote().also { it.sync(NoteContent(title, body)) }.id!!
    }
    note("", "Takuukuitti pesukoneesta on eteisen laatikossa", 3_600_000)
    val bank = store.newNote().also {
        it.sync(NoteContent("Verkkopankki", "salaista"))
        it.lock("x")
        it.close()
    }.id!!
    note("Remontin mitat", "Keittiö 312 × 248 cm\nIkkuna 120 cm, korkeus 95\nTaso 60 cm syvä", 20 * 3_600_000)
    note("Lahjaideat", "- Äiti: **kirja**\n- Isä: kahvimylly\n- Sanna: _yllätys_", 26 * 3_600_000)
    val main = note(
        "Mökkiviikonloppu",
        "# Mukaan\n- [x] Makuupussit\n- [x] Saunapuut\n- [ ] Kahvi ja maito\n- [ ] Otsalamppu, **varaparistot** mukaan, sillä viimeksi ne loppuivat kesken illan\n\n" +
            "## Ajo-ohje\nKäänny *kaupan* jälkeen oikealle. ~~Silta poikki~~ Silta on taas auki.\n\n1. Portti, koodi 4417\n2. Avain ladon seinällä\n\n- Naapuri: Pekka\n- Vene on rannassa",
        2 * 3_600_000,
    )
    store.setPinned(main, true)
    val gone = note("Vanha lista", "maito", 1000)
    store.delete(gone)
    time = System.currentTimeMillis()

    // The tasks, on a fixed day so that the pictures stay the same.
    val today = java.time.LocalDateTime.now().withHour(12).withMinute(40)
    val tasks = TasksStore(base, base.resolve("tasks-state"))
    val home = tasks.addList(Board.DEFAULT_VIEW, "Tänään")
    val week = tasks.addList(Board.DEFAULT_VIEW, "Tällä viikolla")
    val shop = tasks.addList(Board.DEFAULT_VIEW, "Ostokset")
    val car = tasks.addTag("Auto")!!
    val urgent = tasks.addTag("Kiireellinen")!!
    val store2 = tasks.addTag("Kauppa")!!
    fun day(n: Long) = today.toLocalDate().plusDays(n)
    tasks.addTask(home, "Soita vakuutusyhtiöön kolarin korvauksesta")!!.let { tasks.schedule(it.id, day(1), null, null) }
    tasks.addTask(home, "Hae lääkkeet apteekista", listOf(store2))
    tasks.addTask(home, "Vie paketti postiin")!!.let { tasks.schedule(it.id, day(-1), null, null) }
    val tyres = tasks.addTask(home, "Varaa aika renkaanvaihtoon", listOf(car, urgent))!!.id
    tasks.schedule(tyres, day(0), java.time.LocalTime.of(14, 0), null)
    tasks.togglePin(tyres)
    tasks.addTask(home, "Maksa sähkölasku")!!.let { tasks.toggleDone(it.id) }
    tasks.addTask(week, "Viikkokatsaus")!!.let { tasks.schedule(it.id, day(4), java.time.LocalTime.of(9, 0), Repeat.WEEKLY) }
    tasks.addTask(week, "Siivoa autotalli")!!.let { tasks.schedule(it.id, day(2), null, null) }
    tasks.addTask(week, "Varaa hammaslääkäri")!!.let { tasks.schedule(it.id, day(0), java.time.LocalTime.of(14, 15), null) }
    for (text in listOf("Lahjapaperia", "Lamppuja eteiseen")) tasks.addTask(shop, text, listOf(store2))
    tasks.addTask(shop, "Jäänestoaine", listOf(car))
    tasks.setGroupByTag(shop, true)
    tasks.renameView(Board.DEFAULT_VIEW, "Koti")
    tasks.addView()

    val events = ActivityLog()
    events.add("Vastaanotettu: Kuvat/2026/joulu.jpg")
    events.add("Lähetetty toiselle laitteelle: raportti.pdf")
    events.add("Poistettu (roskakoriin): vanha.docx")
    val quiet = EngineStatus(true, "KOTIKONE", false, false, false, false, 0, System.currentTimeMillis(), 128, 0, peerSettled = true)
    val busy = quiet.copy(syncing = true, transferring = true, pending = 2, transfer = TransferProgress("mökki.mp4", true, 1_180_000_000, 2_600_000_000, 12_400_000))
    val storage = StorageInfo(128, 3_900_000_000, TrashStats(3, 210_000_000), 1, 450_000_000, 61_000_000_000)
    val phone = AppState(
        onPhone = true, version = "0.6.0", permissions = Permissions(true, true, true, true), linkState = LinkState.CONNECTED,
        linkDetail = "KOTIKONE", peerName = "KOTIKONE", status = quiet, activity = events.entries(), addresses = listOf("192.168.43.1"),
        storage = storage, trashPolicy = TrashPolicy(30, 0), inbox = "Sisäinen tallennustila > Download", folder = "Sisäinen tallennustila > Jakokansio",
    )
    val computer = phone.copy(
        onPhone = false, permissions = null, linkDetail = "Puhelin", peerName = "Puhelin", inbox = "C:\\Users\\Maija\\Downloads",
        folder = "C:\\Users\\Maija\\Jakokansio", autostart = true,
        sends = SendStatus(
            listOf(Outgoing("1", "esitys.pptx", 24_000_000, SendState.WAITING, SendProblem.NONE, 0)), null, busy = false, incoming = 0, peerTooOld = false,
        ),
    )
    val actions = object : AppActions() {
        override fun notes() = store
        override fun tasks() = tasks
        override fun hasOldTasks() = true
        override fun trashPolicy() = TrashPolicy(30, 0)
        override fun trashItems() = listOf(
            TrashItem("a", "vanha.docx", "Työ/vanha.docx", "2026-12-20", 210_000_000), TrashItem("b", "kuva.jpg", "kuva.jpg", "2026-12-19", 4_000_000),
        )
    }

    fun shot(name: String, width: Int, height: Int, theme: ThemeChoice, state: AppState?, nav: Navigator, press: Offset? = null, dragFrom: Offset? = null, dragTo: Offset? = null) =
        picture(File(out, "$name.jpg"), width, height, press, dragFrom, dragTo) { MyFolderApp(state, actions, nav, theme, faces) }

    val dark = ThemeChoice.DARK
    val light = ThemeChoice.LIGHT
    fun at(tab: Tab, more: Navigator.() -> Unit = {}) = Navigator(tab).apply(more)
    shot("01-puhelin-tila", 400, 860, dark, phone, at(Tab.HOME))
    shot("02-puhelin-siirto", 400, 860, dark, phone.copy(status = busy), at(Tab.HOME))
    shot("03-puhelin-lista", 400, 860, dark, phone, at(Tab.NOTES))
    shot("04-puhelin-editori", 400, 860, dark, phone, at(Tab.NOTES) { openNote(main) })
    shot("05-puhelin-uusi", 400, 860, dark, phone, at(Tab.HOME) { newNote() })
    shot("06-puhelin-lukittu", 400, 860, dark, phone, at(Tab.NOTES) { openNote(bank) })
    shot("07-puhelin-siirrot", 400, 860, dark, phone, at(Tab.TRANSFER))
    shot("08-puhelin-asetukset", 400, 860, dark, phone, at(Tab.SETTINGS))
    shot("09-puhelin-vaalea", 400, 860, light, phone, at(Tab.NOTES))
    shot("10-puhelin-pariton", 400, 860, dark, phone.copy(linkState = LinkState.NOT_PAIRED, peerName = null, status = null, activity = emptyList()), at(Tab.HOME))
    shot("11-tietokone-muistiinpanot", 1080, 760, dark, computer, at(Tab.NOTES) { openNote(main) })
    shot("12-tietokone-tila", 1080, 760, dark, computer, at(Tab.HOME))
    shot("13-tietokone-vaalea", 1080, 760, light, computer, at(Tab.NOTES) { openNote(main) })
    shot("14-puhelin-roskakori", 400, 860, dark, phone, at(Tab.SETTINGS) { showTrash = true })
    // The question about a password: a press on the lock at the top.
    shot("15-puhelin-salasana", 400, 860, dark, phone, at(Tab.NOTES) { openNote(main) }, press = Offset(328f, 26f))
    // Changed on both devices: the other version has just opened.
    val both = store.open(main)!!
    val told = Navigator(Tab.NOTES).apply { opened(OpenNote(both)) }
    Files.copy(store.folder.resolve(main), store.folder.resolve(main.replace(".md", " (ristiriita 2026-12-21 10.00.00 puhelin).md")))
    NotesStore(base, iterations = 1000).open(main)!!.sync(NoteContent("Mökkiviikonloppu", "- [ ] Otsalamppu\n- [ ] Halkoja"))
    shot("16-puhelin-toinen-versio", 400, 860, dark, phone, told)
    shot("17-puhelin-lista-versiot", 400, 860, dark, phone, at(Tab.NOTES))
    // The folder is away, and a note has been closed.
    var there = true
    val away = NotesStore(base, usable = { there }, iterations = 1000)
    val left = Navigator(Tab.NOTES).apply { opened(OpenNote(away.newNote())) }
    left.note!!.onBody(TextFieldValue("Soita huoltoon ennen perjantaita"))
    there = false
    left.show(Tab.HOME)
    Thread.sleep(300)
    shot("18-puhelin-ei-tallennu", 400, 860, dark, phone, left)
    fun tasksAt(more: TasksUi.() -> Unit = {}) = Navigator(Tab.TASKS).apply {
        tasksOf(tasks).apply { showView(Board.DEFAULT_VIEW, tell = false) }.apply(more)
    }
    shot("20-puhelin-tehtavat", 400, 860, dark, phone, tasksAt())
    shot("21-puhelin-tehtavat-vaalea", 400, 860, light, phone, tasksAt())
    shot("22-puhelin-tehtava-muokkaus", 400, 860, dark, phone, tasksAt { startEdit(tyres) })
    shot("23-puhelin-tehtava-ajastus", 400, 860, dark, phone, tasksAt { menu = TaskMenu.Schedule(tyres, Rect.Zero) })
    shot("24-puhelin-lista-valikko", 400, 860, dark, phone, tasksAt { menu = TaskMenu.OfList(home, Rect.Zero) })
    shot("25-puhelin-kalenteri", 400, 860, dark, phone, tasksAt { showCalendar(true) })
    shot("26-puhelin-tehtava-asetukset", 400, 1500, dark, phone, tasksAt { showCalendar(false) }.apply { showTaskSettings = true })
    shot("27-tietokone-tehtavat", 1240, 760, dark, computer, tasksAt())
    shot("28-tietokone-tehtavat-vaalea", 1240, 760, light, computer, tasksAt())
    shot("29-tietokone-tehtava-ajastus", 1240, 760, dark, computer, tasksAt { menu = TaskMenu.Schedule(tyres, Rect(300f, 200f, 700f, 300f)) })
    shot("30-tietokone-lisays", 1240, 760, dark, computer, tasksAt { writeNew(week) })
    shot("31-tietokone-viikko", 1240, 760, dark, computer, tasksAt { showCalendar(true) })
    shot("32-tietokone-raahaus", 1240, 760, dark, computer, tasksAt { showCalendar(false) }, dragFrom = Offset(500f, 330f), dragTo = Offset(800f, 420f))
    shot("33-tietokone-ohje", 1240, 760, dark, computer, tasksAt { menu = TaskMenu.Help() })
    shot("34-tietokone-nakymat", 1240, 760, dark, computer, tasksAt { menu = TaskMenu.Views(Rect(400f, 30f, 560f, 90f)) })
    val empty = TasksStore(base, base.resolve("tasks-empty"))
    val start = object : AppActions() {
        override fun tasks() = empty
        override fun hasOldTasks() = true
    }
    picture(File(out, "35-tietokone-tehtavat-alku.jpg"), 1240, 760) { MyFolderApp(computer, start, Navigator(Tab.TASKS), dark, faces) }
    picture(File(out, "36-puhelin-tehtavat-alku.jpg"), 400, 860) { MyFolderApp(phone, start, Navigator(Tab.TASKS), dark, faces) }
    val quick = QuickState().apply { open(tasks) }
    picture(File(out, "37-pikaikkuna.jpg"), 560, 400) { QuickPanel(quick, actions, dark, faces, {}, {}) }
    val quickNote = QuickState().apply {
        open(tasks)
        writesNote = true
        notes.newNote()
    }
    picture(File(out, "38-pikaikkuna-muistiinpano.jpg"), 560, 400) { QuickPanel(quickNote, actions, dark, faces, {}, {}) }
    // On the pipeline the pictures can only be taken home inside the log.
    if (args.size > 1 && args[1] == "print" || System.getenv("PRINT_PICTURES") == "1") {
        for (file in out.listFiles()!!.sortedBy { it.name }) {
            println("PICTURE ${file.name} ${java.util.Base64.getEncoder().encodeToString(file.readBytes())}")
        }
    }
    exitProcess(0)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun picture(file: File, width: Int, height: Int, press: Offset? = null, dragFrom: Offset? = null, dragTo: Offset? = null, content: @Composable () -> Unit) {
    val scale = 1.5f
    val scene = ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale), content = content)
    try {
        // The screens read their content in the background, so they are drawn until they have settled.
        val start = System.nanoTime()
        var image = scene.render(0)
        repeat(25) {
            Thread.sleep(60)
            image = scene.render(System.nanoTime() - start)
            if (press != null && it == 12) {
                scene.sendPointerEvent(PointerEventType.Press, press * scale)
                scene.sendPointerEvent(PointerEventType.Release, press * scale)
            }
            // Something held by the mouse on its way: pressed, and not let go.
            if (dragFrom != null && dragTo != null && it == 12) {
                scene.sendPointerEvent(PointerEventType.Press, dragFrom * scale)
                for (n in 1..5) scene.sendPointerEvent(PointerEventType.Move, (dragFrom + (dragTo - dragFrom) * (n / 5f)) * scale)
            }
        }
        val drawn = image.toComposeImageBitmap().toAwtImage()
        val flat = BufferedImage(drawn.width, drawn.height, BufferedImage.TYPE_INT_RGB)
        flat.createGraphics().apply {
            drawImage(drawn, 0, 0, null)
            dispose()
        }
        ImageIO.write(flat, "jpg", file)
        println("drawn ${file.name}")
    } catch (e: Throwable) {
        println("FAILED ${file.name}: $e")
        e.printStackTrace()
    } finally {
        scene.close()
    }
}
