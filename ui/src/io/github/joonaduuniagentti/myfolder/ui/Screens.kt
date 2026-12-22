package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.app.ActivityEntry
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.crypto.Pairing
import io.github.joonaduuniagentti.myfolder.core.send.SendState
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictChoice
import io.github.joonaduuniagentti.myfolder.core.sync.ConflictInfo
import io.github.joonaduuniagentti.myfolder.core.sync.Format
import io.github.joonaduuniagentti.myfolder.core.sync.ProblemKind
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import io.github.joonaduuniagentti.myfolder.core.sync.TrashItem
import io.github.joonaduuniagentti.myfolder.core.sync.TrashPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs something that touches files off the screen's thread. */
internal fun inBackground(work: () -> Unit) {
    Thread({ work() }, "myfolder-ui").apply { isDaemon = true }.start()
}

/** A page that scrolls as a whole. */
@Composable
internal fun Page(title: String, wide: Boolean, corner: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val side = if (wide) 32.dp else 20.dp
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = side)) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(top = if (wide) 26.dp else 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(title, Modifier.weight(1f), Look.type.title)
                corner?.invoke()
            }
            content()
        }
    }
}

// ---------------------------------------------------------------------- Tila

@Composable
internal fun HomeScreen(state: AppState, actions: AppActions, nav: Navigator, wide: Boolean) {
    var showPairing by remember { mutableStateOf(false) }
    // On a narrow screen there is no room for the settings among the places at the bottom.
    val settings: (@Composable () -> Unit)? = if (wide || state.permissions?.enough == false) null else ({ IconBtn(Icons.Settings, "Asetukset", color = Look.colors.text) { nav.show(Tab.SETTINGS) } })
    Page(if (wide) "Tila" else "MyFolder", wide, settings) {
        state.permissions?.let { PermissionPanels(it, actions) }
        if (state.permissions?.enough == false) return@Page
        LinkHero(state)
        // The note about waiting for the computer is out of date once the devices are connected.
        state.message?.takeUnless { state.connected && it.startsWith("Koodi luettu") }?.let { Txt(it, color = Look.colors.phone) }

        if (state.linkState == LinkState.NOT_PAIRED || state.pairingSecret != null || showPairing) {
            PairingPanel(state, actions, onClose = if (state.linkState == LinkState.NOT_PAIRED) null else ({ showPairing = false }))
        } else if (state.linkState == LinkState.REFUSED) {
            Buttons {
                Btn("Parita uudelleen", kind = ButtonKind.MAIN) { if (state.onPhone) showPairing = true else actions.beginPairing() }
            }
        } else if (!state.onPhone && state.paired) {
            Buttons { Btn("Synkronoi nyt", icon = Icons.Refresh) { actions.syncNow() } }
        }

        state.massDeletion?.let { held ->
            Alert("Suuri poisto odottaa vahvistusta", Look.colors.danger) {
                Txt(Texts.massDeletion(held))
                Buttons {
                    Btn("Hae tiedostot takaisin", kind = ButtonKind.MAIN) { inBackground { actions.restoreMassDeletion() } }
                    Btn("Vahvista poisto molemmista laitteista") { inBackground { actions.confirmMassDeletion() } }
                }
                Hint("Vahvistuksen jälkeenkin tiedostot ovat toisen laitteen roskakorissa.")
            }
        }
        if (state.conflicts.isNotEmpty()) {
            Alert("Ristiriidat") {
                Txt(
                    "${Texts.files(state.conflicts.size)} on muokattu molemmissa laitteissa yhtä aikaa. " +
                        "Kummankin versio on tallessa. Valitse, kumpi jää.",
                )
                Buttons { Btn("Näytä ristiriidat", kind = ButtonKind.MAIN) { nav.showConflicts = true } }
            }
        }
        ProblemPanel(state, actions)
        state.closedBySystemAt?.let { at ->
            Alert("Puhelin sulki MyFolderin taustalla") {
                Txt(
                    "Puhelin sulki MyFolderin ${Texts.dayAndClock(at, System.currentTimeMillis())}. Sen jälkeen mikään ei synkronoitunut " +
                        "ennen kuin avasit sovelluksen. Estä tämä sallimalla MyFolderin toimia taustalla ilman rajoituksia: avaa " +
                        "akkuasetukset ja valitse MyFolderille rajoittamaton käyttö (OnePlus: Akun käyttö > Salli taustatoiminta ja " +
                        "Salli automaattinen käynnistys).",
                )
                Buttons {
                    Btn("Avaa akkuasetukset", kind = ButtonKind.MAIN) { actions.openBatterySettings() }
                    Btn("Selvä") { actions.acknowledgeClosed() }
                }
            }
        }
        Panel { EventList(state.activity, actions) }
    }
}

@Composable
private fun PermissionPanels(permissions: Permissions, actions: AppActions) {
    if (!permissions.storage) {
        Panel {
            Txt("Tiedostot", style = Look.type.section)
            Txt("MyFolder tarvitsee luvan käyttää tiedostoja, jotta se voi lukea ja kirjoittaa jakokansiota.")
            Buttons { Btn("Salli kaikkien tiedostojen käyttö", kind = ButtonKind.MAIN) { actions.askStorage() } }
        }
    }
    if (!permissions.localNetwork) {
        Panel {
            Txt("Lähiverkko", style = Look.type.section)
            Txt("MyFolder tarvitsee luvan lähiverkon laitteisiin, jotta tietokone saa yhteyden hotspotin yli.")
            Buttons { Btn("Salli lähiverkon käyttö", kind = ButtonKind.MAIN) { actions.askLocalNetwork() } }
        }
    }
    if (!permissions.notifications) {
        Panel {
            Txt("Ilmoitukset", style = Look.type.section)
            Txt("Ilmoituslupa näyttää synkronoinnin tilan ja ristiriidat. Ilman sitä sovellus toimii, mutta hiljaa.")
            Buttons { Btn("Salli ilmoitukset") { actions.askNotifications() } }
        }
    }
    if (!permissions.battery) {
        Panel {
            Txt("Akku", style = Look.type.section)
            Txt(
                "Ilman akun optimoinnin ohitusta puhelin voi sammuttaa MyFolderin taustalla, " +
                    "jolloin synkronointi alkaa vasta, kun avaat sovelluksen.",
            )
            Buttons { Btn("Älä optimoi akun käyttöä") { actions.askBattery() } }
            Hint(
                "OnePlus: jos synkronointi silti pysähtyy taustalla, avaa Asetukset > Akku > " +
                    "Sovellusten akunkäyttö > MyFolder ja salli taustatoiminta ja automaattinen käynnistys.",
            )
        }
    }
}

@Composable
private fun PairingPanel(state: AppState, actions: AppActions, onClose: (() -> Unit)?) {
    Panel {
        if (state.onPhone) {
            var code by remember { mutableStateOf("") }
            Txt("Parita tietokone", style = Look.type.section)
            Txt("1. Kytke puhelimen hotspot päälle ja yhdistä tietokone siihen.")
            Txt("2. Avaa tietokoneella MyFolder ja valitse Parita puhelin.")
            Txt("3. Lue tietokoneen näyttämä koodi tai kirjoita se alle.")
            Buttons { Btn("Lue QR-koodi", kind = ButtonKind.MAIN, icon = Icons.Qr) { actions.scanCode() } }
            Field(code, { code = it }, "Koodi käsin")
            Buttons {
                Btn("Parita koodilla", enabled = code.isNotBlank()) {
                    actions.pairWith(code)
                    code = ""
                }
                if (onClose != null) Btn("Sulje", onClick = onClose)
            }
        } else {
            val secret = state.pairingSecret
            if (secret != null) {
                Txt("Parita puhelin", style = Look.type.section)
                Txt("1. Yhdistä tämä tietokone puhelimen hotspotiin.")
                Txt("2. Avaa puhelimessa MyFolder. Jos laitteet on jo paritettu, valitse Asetukset ja Parita uudelleen.")
                Txt("3. Lue tämä koodi puhelimella tai kirjoita se käsin.")
                actions.PairingCode(secret)
                Txt(Pairing.formatSecret(secret), style = Look.type.strong)
                Hint("Koodi on voimassa viisi minuuttia.")
                Buttons { Btn("Peruuta") { actions.cancelPairing() } }
            } else {
                // Without the shared folder nothing can be synced, and the pairing would only wait.
                val folderMissing = state.problems.any { it.kind == ProblemKind.FOLDER_MISSING }
                Txt("Aloita paritus tästä ja lue koodi puhelimen MyFolderilla.")
                if (folderMissing) Txt("Parittaminen onnistuu vasta, kun jakokansio on paikallaan.", color = Look.colors.danger)
                Buttons { Btn("Parita puhelin", kind = ButtonKind.MAIN, icon = Icons.Phone, enabled = !folderMissing) { actions.beginPairing() } }
            }
        }
    }
}

@Composable
private fun ProblemPanel(state: AppState, actions: AppActions) {
    val problems = state.problems.filter { it.kind != ProblemKind.MASS_DELETE }
    if (problems.isEmpty()) return
    Alert("Ongelmat", Look.colors.danger) {
        for (problem in problems.take(30)) {
            Txt("${problem.path.ifEmpty { "Jakokansio" }}: ${problemText(problem.kind, state.onPhone)}")
            if (problem.kind == ProblemKind.TRANSFER_FAILED || problem.kind == ProblemKind.INTERNAL) Hint("Tekninen syy: ${problem.detail}")
        }
        if (problems.size > 30) Hint("ja ${problems.size - 30} muuta")
        if (problems.any { it.kind == ProblemKind.FOLDER_MISSING }) {
            Hint(
                "Jakokansiota ei löydy, tai sen paikalla on eri kansio. Mitään ei synkronoida eikä poisteta " +
                    "ennen kuin palautat kansion paikalleen tai otat nykyisen kansion käyttöön. " +
                    "Käyttöönotossa kansiot yhdistetään: mitään ei poisteta kummastakaan laitteesta.",
            )
            Buttons { Btn("Ota nykyinen kansio käyttöön") { inBackground { actions.adoptFolder() } } }
        }
    }
}

private fun problemText(kind: ProblemKind, onPhone: Boolean): String = when (kind) {
    ProblemKind.UNREADABLE -> if (onPhone) "tiedostoa ei voi lukea" else "tiedostoa ei voi lukea (onko se auki toisessa ohjelmassa?)"
    ProblemKind.INVALID_NAME -> if (onPhone) "nimi ei kelpaa Windowsissa, nimeä tiedosto uudelleen" else "nimi ei kelpaa Windowsissa, nimeä tiedosto uudelleen puhelimessa"
    ProblemKind.NAME_COLLISION -> "kaksi nimeä eroaa vain kirjainkoon osalta"
    ProblemKind.TYPE_CONFLICT -> "toisessa laitteessa tiedosto, toisessa kansio"
    ProblemKind.NO_SPACE -> "tallennustila ei riitä"
    ProblemKind.TRANSFER_FAILED -> "siirto epäonnistui, yritetään uudelleen"
    ProblemKind.FOLDER_MISSING -> "kansio puuttuu tai se on vaihtunut"
    ProblemKind.MASS_DELETE -> "suuri poisto odottaa vahvistustasi"
    ProblemKind.INTERNAL -> "sisäinen virhe, yritetään uudelleen (onko tallennustila täynnä?)"
}

/**
 * The list under Tapahtumat. Lines can be removed one at a time or all at once; a removed line
 * disappears at once, without waiting for the next read of the app's state.
 */
@Composable
private fun EventList(entries: List<ActivityEntry>, actions: AppActions) {
    var hidden by remember { mutableStateOf(emptySet<Long>()) }
    val shown = entries.filter { it.id !in hidden }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt("Tapahtumat", Modifier.weight(1f), Look.type.section)
        if (shown.isNotEmpty()) {
            TextBtn("Tyhjennä tapahtumat") {
                actions.clearEvents()
                hidden = hidden + entries.map { it.id }
            }
        }
    }
    if (shown.isEmpty()) Hint("Ei vielä tapahtumia.")
    Column {
        for (entry in shown.take(40)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(entry.line, Modifier.weight(1f), Look.type.small)
                IconBtn(Icons.Close, "Poista tapahtuma", size = 16.dp) {
                    actions.removeEvent(entry.id)
                    hidden = hidden + entry.id
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- Siirrot

@Composable
internal fun TransferScreen(state: AppState, actions: AppActions, wide: Boolean) {
    val sends = state.sends
    Page("Siirrot", wide) {
        Panel {
            Txt("Lähetä ${state.otherTo}", style = Look.type.section)
            Txt(
                if (state.onPhone) "Tiedosto menee tietokoneen vastaanottokansioon eikä jää jakokansioon."
                else "Tiedosto menee puhelimeen eikä jää jakokansioon.",
            )
            Buttons { Btn("Valitse tiedostot", kind = ButtonKind.MAIN, icon = Icons.Send) { actions.pickFiles() } }
            Hint(
                if (state.onPhone) "Voit myös painaa Jaa missä tahansa sovelluksessa ja valita kohdan Lähetä tietokoneelle."
                else "Voit myös vetää tiedoston tähän ikkunaan tai napsauttaa sitä Resurssienhallinnassa hiiren kakkospainikkeella ja valita Lähetä puhelimeen.",
            )
            state.message?.let { Txt(it, color = Look.colors.phone) }
        }
        if (sends.outgoing.isNotEmpty()) {
            Panel {
                Txt("Lähtevät", style = Look.type.section)
                if (sends.peerTooOld) Txt(Texts.PEER_TOO_OLD, color = Look.colors.danger)
                for (item in sends.outgoing.take(30)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Txt(Texts.outgoing(item, state.connected, sends.peerTooOld))
                        Buttons {
                            if (item.state == SendState.FAILED) Btn("Yritä uudelleen") { inBackground { actions.retrySend(item.id) } }
                            Btn("Peruuta lähetys") { inBackground { actions.cancelSend(item.id) } }
                        }
                    }
                }
                if (sends.outgoing.size > 30) Hint("ja ${sends.outgoing.size - 30} muuta")
                if (!state.connected) Hint("Tiedostot lähtevät, kun laitteet ovat yhteydessä.")
            }
        }
        Panel {
            Txt("Vastaanottokansio", style = Look.type.section)
            Txt(if (state.onPhone) "Tietokoneelta lähetetyt tiedostot tallennetaan tänne:" else "Puhelimesta lähetetyt tiedostot tallennetaan tänne:")
            Txt(state.inbox, style = Look.type.strong)
            Buttons {
                Btn("Avaa kansio", icon = Icons.Folder) { actions.openInbox() }
                Btn("Vaihda kansio") { actions.pickInbox() }
                if (!state.inboxIsDefault && state.onPhone) Btn("Palauta oletuskansio (Download)") { actions.resetInbox() }
            }
        }
    }
}

// ---------------------------------------------------------------------- Asetukset

@Composable
internal fun SettingsScreen(state: AppState, actions: AppActions, nav: Navigator, theme: ThemeChoice, wide: Boolean) {
    Page("Asetukset", wide) {
        Panel {
            Txt("Ulkoasu", style = Look.type.section)
            Buttons { for (choice in ThemeChoice.entries) Choice(choice.label, theme == choice) { actions.setTheme(choice) } }
        }

        Panel {
            Txt("Jakokansio", style = Look.type.section)
            Txt(state.folder, style = Look.type.strong)
            Hint(
                if (state.onPhone) {
                    "Kaikki, mitä lisäät kansioon, synkronoituu tietokoneelle ja pysyy molemmissa laitteissa. Minkä tahansa sovelluksen " +
                        "jakovalikosta voit valita MyFolderin kohdan Jakokansio, jolloin tiedosto kopioidaan kansioon."
                } else {
                    "Kaikki, mitä lisäät kansioon, synkronoituu puhelimeen ja pysyy molemmissa laitteissa."
                },
            )
            if (!state.onPhone) {
                Buttons {
                    Btn("Avaa kansio", icon = Icons.Folder) { actions.openFolder() }
                    Btn("Vaihda kansio") { actions.changeFolder() }
                }
            }
        }

        StoragePanel(state, actions, nav)

        Panel {
            Txt("Tehtävät", style = Look.type.section)
            Hint(
                "Tägit, ympyrän paikka, " + (if (state.onPhone) "" else "pikanäppäimet, ") + "tietojen tuonti vanhasta Tehtävät-sovelluksesta ja poistettujen tehtävien palautus.",
            )
            Buttons { Btn("Tehtävien asetukset", icon = Icons.Done) { nav.showTaskSettings = true } }
        }

        Panel {
            Txt("Muistiinpanot", style = Look.type.section)
            Hint(
                "Muistiinpanot ovat tekstitiedostoina jakokansion piilotetussa kansiossa .muistiinpanot, joten ne synkronoituvat " +
                    "samalla kuin tiedostot. Niitä ei tarvitse etsiä sieltä, mutta ne saa auki muillakin ohjelmilla.",
            )
            if (!state.onPhone) Buttons { Btn("Avaa muistiinpanojen kansio", icon = Icons.Folder) { inBackground { actions.openNotesFolder() } } }
        }

        if (state.paired || state.linkState == LinkState.PAIRING) PairedPanel(state, actions, nav)

        if (!state.onPhone) {
            Panel {
                Txt("Tämä tietokone", style = Look.type.section)
                Toggle("Käynnistä MyFolder, kun kirjaudun Windowsiin", state.autostart) { on -> inBackground { actions.setAutostart(on) } }
                var address by remember(state.manualAddress) { mutableStateOf(state.manualAddress) }
                Field(address, { address = it }, "Puhelimen osoite (yleensä tyhjä)")
                Hint("Tietokone löytää puhelimen hotspotista itse. Osoitetta tarvitaan vain, jos se ei onnistu. Osoite näkyy puhelimen MyFolderin asetuksissa.")
                if (address.trim() != state.manualAddress) Buttons { Btn("Tallenna osoite", kind = ButtonKind.MAIN) { actions.setManualAddress(address) } }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (state.onPhone) Hint("Puhelimen osoitteet: " + state.addresses.joinToString().ifEmpty { "ei lähiverkkoa" })
            Hint("Versio ${state.version}")
        }
    }
}

@Composable
private fun PairedPanel(state: AppState, actions: AppActions, nav: Navigator) {
    var confirm by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var again by remember { mutableStateOf(false) }
    Panel {
        Txt("Paritus", style = Look.type.section)
        Txt((if (state.onPhone) "Tietokone: " else "Puhelin: ") + (state.peerName ?: "tuntematon"))
        if (confirm) {
            Txt("Poistetaanko paritus? Tiedostot säilyvät, mutta synkronointi loppuu, kunnes laitteet paritetaan uudelleen.")
            Buttons {
                Btn("Poista paritus", kind = ButtonKind.DANGER) {
                    actions.unpair()
                    confirm = false
                }
                Btn("Peruuta") { confirm = false }
            }
        } else if (again) {
            Txt("Valitse tietokoneen MyFolderissa Parita uudelleen ja lue sen näyttämä koodi.")
            Field(code, { code = it }, "Koodi käsin")
            Buttons {
                Btn("Lue QR-koodi", kind = ButtonKind.MAIN, icon = Icons.Qr) { actions.scanCode() }
                Btn("Parita koodilla", enabled = code.isNotBlank()) {
                    actions.pairWith(code)
                    code = ""
                    nav.show(Tab.HOME)
                }
                Btn("Peruuta") { again = false }
            }
        } else {
            Buttons {
                Btn("Parita uudelleen", enabled = state.problems.none { it.kind == ProblemKind.FOLDER_MISSING }) {
                    if (state.onPhone) {
                        again = true
                    } else {
                        actions.beginPairing()
                        nav.show(Tab.HOME)
                    }
                }
                Btn("Poista paritus") { confirm = true }
            }
        }
    }
}

@Composable
private fun StoragePanel(state: AppState, actions: AppActions, nav: Navigator) {
    var note by remember { mutableStateOf<String?>(null) }
    val storage = state.storage
    Panel {
        Txt("Tallennustila", style = Look.type.section)
        if (storage == null) {
            Hint("Luetaan…")
        } else {
            for (line in Texts.storage(storage)) Txt(line)
            Texts.lowSpace(storage)?.let { Txt(it, color = Look.colors.danger) }
        }
        Hint(
            "Kun tiedosto poistetaan tai korvataan toisella laitteella, tämän laitteen kopio siirtyy roskakoriin ja vie tilaa siellä. " +
                (state.trashPolicy?.let { Texts.trashPolicy(it) } ?: ""),
        )
        Buttons {
            Btn("Avaa roskakori", icon = Icons.Trash) { nav.showTrash = true }
            if (storage != null && storage.unfinishedFiles > 0) {
                Btn("Poista keskeneräiset siirrot") {
                    note = null
                    inBackground {
                        note = if (actions.deleteUnfinished()) "Keskeneräiset siirrot poistettu."
                        else "Siirto on juuri käynnissä. Yritä uudelleen, kun se on valmis."
                    }
                }
            }
        }
        if (storage != null && storage.unfinishedFiles > 0) {
            Hint("Keskeneräinen siirto jatkuu siitä, mihin se jäi, kun yhteys palaa. Jos poistat sen, tiedosto haetaan alusta.")
        }
        note?.let { Txt(it, color = Look.colors.phone) }
    }
}

// ---------------------------------------------------------------------- roskakori ja ristiriidat

/** yyyy-MM-dd as people write it in Finland. */
private fun finnishDay(day: String): String {
    val parts = day.split('-')
    return if (parts.size == 3) "${parts[2].trimStart('0')}.${parts[1].trimStart('0')}.${parts[0]}" else day
}

/** A page with a heading, a way back, and a list that scrolls under them. */
@Composable
internal fun ListPage(title: String, wide: Boolean, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val side = if (wide) 32.dp else 20.dp
    Column(
        Modifier.fillMaxSize().padding(horizontal = side).widthIn(max = 720.dp).padding(top = if (wide) 26.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClose).padding(end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Glyph(Icons.Back, Look.colors.muted, 18.dp)
            Txt("Takaisin", style = Look.type.strong, color = Look.colors.muted)
        }
        Txt(title, style = Look.type.title)
        content()
    }
}

/** The trash: what is in it and how much room it takes; delete everything or one file, or put a file back. */
@Composable
internal fun TrashScreen(actions: AppActions, onPhone: Boolean, wide: Boolean, onClose: () -> Unit) {
    actions.OnBack(true, onClose)
    val scope = rememberCoroutineScope()
    var content by remember { mutableStateOf<List<TrashItem>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var policy by remember { mutableStateOf<TrashPolicy?>(null) }
    var wanted by remember { mutableStateOf<TrashPolicy?>(null) }

    // The settings open in place of the file list, so they are one press away however many
    // files the trash holds, and the question about a stricter setting is always in view.
    var showSettings by remember { mutableStateOf(false) }

    fun act(done: String, failed: String, work: () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            note = withContext(Dispatchers.IO) {
                try {
                    if (work()) done else failed
                } catch (e: Exception) {
                    "Ei onnistunut: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            content = withContext(Dispatchers.IO) { actions.trashItems() }
            busy = false
        }
    }

    fun applyPolicy(next: TrashPolicy) {
        wanted = null
        act("Asetus tallennettu.", "Asetusta ei voitu tallentaa.") {
            actions.setTrashPolicy(next).also { policy = actions.trashPolicy() }
        }
    }

    /** A stricter setting can delete files at once, so it is confirmed first when the trash holds something. */
    fun choosePolicy(next: TrashPolicy) {
        val now = policy ?: return
        val stricter = next.days < now.days || (next.maxBytes > 0 && (now.maxBytes == 0L || next.maxBytes < now.maxBytes))
        if (stricter && !content.isNullOrEmpty()) wanted = next else applyPolicy(next)
    }

    LaunchedEffect(Unit) {
        content = withContext(Dispatchers.IO) { actions.trashItems() }
        policy = withContext(Dispatchers.IO) { actions.trashPolicy() }
    }

    val inUse = if (onPhone) "" else " Tiedosto voi olla auki toisessa ohjelmassa."
    ListPage("Roskakori", wide, onClose) {
        Buttons {
            Btn(if (showSettings) "Näytä tiedostot" else "Roskakorin asetukset", icon = if (showSettings) null else Icons.Settings) {
                showSettings = !showSettings
                wanted = null
            }
            if (!onPhone) Btn("Näytä kansiona", icon = Icons.Folder) { inBackground { actions.openTrashFolder() } }
        }
        val list = content
        when {
            list == null -> Hint("Luetaan…")
            list.isEmpty() -> Txt("Roskakori on tyhjä.")
            else -> {
                Txt("${Texts.files(list.size)}, yhteensä ${Format.size(list.sumOf { it.size })}.")
                if (confirmEmpty) {
                    Txt("Poistetaanko kaikki roskakorin tiedostot pysyvästi? Tätä ei voi perua.")
                    Buttons {
                        Btn("Poista kaikki", kind = ButtonKind.DANGER, enabled = !busy) {
                            confirmEmpty = false
                            act("Roskakori tyhjennetty.", "Osa tiedostoista jäi roskakoriin.$inUse") { actions.emptyTrash() }
                        }
                        Btn("Peruuta") { confirmEmpty = false }
                    }
                } else if (!showSettings) {
                    Buttons { Btn("Tyhjennä roskakori", icon = Icons.Trash, enabled = !busy) { confirmEmpty = true } }
                }
            }
        }
        note?.let { Txt(it, color = Look.colors.phone) }
        val current = policy
        if (showSettings) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (current == null) {
                    Hint("Luetaan…")
                } else {
                    Txt("Kuinka kauan poistetut tiedostot säilytetään")
                    Buttons {
                        for (days in Texts.retentionDays) {
                            Choice("$days pv", current.days == days, !busy) { choosePolicy(current.copy(days = days)) }
                        }
                    }
                    Txt("Kuinka paljon tilaa roskakori saa viedä")
                    Buttons {
                        for (limit in Texts.trashLimits) {
                            Choice(Texts.trashLimit(limit), current.maxBytes == limit, !busy) { choosePolicy(current.copy(maxBytes = limit)) }
                        }
                    }
                    Hint(Texts.trashPolicy(current))
                    wanted?.let { next ->
                        Txt("Tiukempi asetus voi poistaa roskakorista tiedostoja heti ja pysyvästi. Otetaanko se käyttöön?", color = Look.colors.danger)
                        Buttons {
                            Btn("Ota käyttöön", kind = ButtonKind.MAIN, enabled = !busy) { applyPolicy(next) }
                            Btn("Peruuta") { wanted = null }
                        }
                    }
                }
            }
        } else if (list != null) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(list, key = { it.id }) { item ->
                    Panel {
                        Txt(item.name, style = Look.type.strong)
                        val folder = item.originalPath.substringBeforeLast('/', "")
                        Hint(
                            "${Format.size(item.size)}, poistettu ${finnishDay(item.day)}, oli kansiossa " +
                                (if (folder.isEmpty()) "Jakokansio" else "Jakokansio/$folder"),
                        )
                        Buttons {
                            Btn("Palauta", enabled = !busy) {
                                act("Palautettu jakokansioon: ${item.name}", "Tiedostoa ei voitu palauttaa.") { actions.restoreFromTrash(item.id) }
                            }
                            Btn("Poista", enabled = !busy) {
                                act("Poistettu pysyvästi: ${item.name}", "Tiedostoa ei voitu poistaa.$inUse") { actions.deleteFromTrash(item.id) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The files that were changed on both devices at once, each with the choice of which version stays. */
@Composable
internal fun ConflictsScreen(actions: AppActions, wide: Boolean, visible: Boolean, onClose: () -> Unit) {
    actions.OnBack(true, onClose)
    val scope = rememberCoroutineScope()
    var content by remember { mutableStateOf<List<ConflictInfo>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun settle(info: ConflictInfo, choice: ConflictChoice, done: String) {
        if (busy) return
        busy = true
        scope.launch {
            note = withContext(Dispatchers.IO) {
                try {
                    actions.resolveConflict(info.copyPath, choice)
                    done
                } catch (e: Exception) {
                    "Ei onnistunut: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            // The choice is recorded at once, so the list is already right.
            content = withContext(Dispatchers.IO) { actions.conflicts() }
            busy = false
        }
    }

    LaunchedEffect(visible) {
        while (visible) { // not while the app is in the background
            if (!busy) content = withContext(Dispatchers.IO) { actions.conflicts() }
            delay(1500)
        }
    }

    ListPage("Ristiriidat", wide, onClose) {
        val list = content
        when {
            list == null -> Hint("Luetaan…")
            list.isEmpty() -> Txt("Ei ristiriitoja.")
            else -> Hint(
                "Näitä tiedostoja muokattiin molemmissa laitteissa ennen kuin muutokset ehtivät toiseen. " +
                    "Uudempi versio jäi tiedoston nimelle ja vanhempi tallennettiin kopioksi. " +
                    "Pois jäävä versio siirtyy roskakoriin, ja valinta viedään myös toiseen laitteeseen.",
            )
        }
        note?.let { Txt(it, color = Look.colors.phone) }
        if (!list.isNullOrEmpty()) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(list, key = { it.copyPath }) { info ->
                    Panel {
                        Txt(info.originalPath, style = Look.type.strong)
                        Hint(Texts.conflict(info))
                        Buttons {
                            if (info.originalExists) {
                                Btn("Pidä uudempi, poista kopio", enabled = !busy) {
                                    settle(info, ConflictChoice.KEEP_ORIGINAL, "Uudempi versio jäi, kopio siirrettiin roskakoriin.")
                                }
                                Btn("Ota kopio tilalle", enabled = !busy) {
                                    settle(info, ConflictChoice.KEEP_COPY, "Kopio otettiin tiedoston tilalle, toinen versio on roskakorissa.")
                                }
                                Btn("Pidä molemmat", enabled = !busy) {
                                    settle(info, ConflictChoice.KEEP_BOTH, "Molemmat jäivät tavallisina tiedostoina.")
                                }
                            } else {
                                Btn("Palauta kopio tiedostoksi", enabled = !busy) { settle(info, ConflictChoice.KEEP_COPY, "Kopio palautettiin tiedostoksi.") }
                                Btn("Poista kopio", enabled = !busy) { settle(info, ConflictChoice.KEEP_ORIGINAL, "Kopio siirrettiin roskakoriin.") }
                            }
                        }
                    }
                }
            }
        }
    }
}
