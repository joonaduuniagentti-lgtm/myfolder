package io.github.joonaduuniagentti.myfolder.core.sync

import io.github.joonaduuniagentti.myfolder.core.notes.NoteException
import io.github.joonaduuniagentti.myfolder.core.send.Outgoing
import io.github.joonaduuniagentti.myfolder.core.send.SendProblem
import io.github.joonaduuniagentti.myfolder.core.send.SendState
import io.github.joonaduuniagentti.myfolder.core.send.SendStatus
import java.time.Instant
import java.time.ZoneId

/**
 * The words both apps use for the same things, so that the phone and the computer
 * describe a state in the same way.
 */
object Texts {
    /** Why a note was not stored, in the user's language. */
    fun noteProblem(e: Exception): String = when ((e as? NoteException)?.reason) {
        NoteException.Reason.FOLDER_MISSING -> "Jakokansiota ei löydy. Katso kohta Tila."
        NoteException.Reason.TOO_LONG -> "Muistiinpano on liian pitkä tallennettavaksi. Jaa se kahdeksi."
        NoteException.Reason.LOCKED_ELSEWHERE -> "Muistiinpanon salasana muuttui toisella laitteella."
        NoteException.Reason.ERASED_ELSEWHERE -> "Muistiinpano poistettiin toisella laitteella."
        null -> "Tallennus ei onnistunut. Tarkista, että laitteessa on vapaata tilaa."
    }

    /** One line on what the sync is doing, for a connected or unconnected engine. */
    fun sync(status: EngineStatus): String = when {
        !status.connected -> "Tiedostoja kansiossa: ${status.fileCount}"
        status.checking && status.pending == 0 -> "Tarkistetaan uusia tiedostoja. Älä katkaise yhteyttä vielä."
        status.sending && status.pending == 0 -> "Lähetetään tiedostoja toiselle laitteelle. Älä katkaise yhteyttä vielä."
        status.syncing && status.pending == 0 -> "Synkronoidaan. Älä katkaise yhteyttä vielä."
        status.syncing -> "Synkronoidaan, jäljellä ${status.pending}. Älä katkaise yhteyttä vielä."
        status.problemCount > 0 -> "Synkronoitu muilta osin. Katso kohta Ongelmat."
        status.peerSettled == true && status.peerProblems > 0 ->
            "Tämä laite on valmis, mutta toisessa laitteessa on ongelmia. Avaa sen MyFolder ja katso kohta Ongelmat."
        status.peerSettled == true -> "Valmista molemmissa laitteissa. Yhteyden voi katkaista. Tiedostoja: ${status.fileCount}."
        status.peerSettled == false -> "Tämä laite on valmis. Toinen laite käsittelee vielä tiedostoja, älä katkaise yhteyttä vielä."
        else -> "Ajan tasalla. Tiedostoja: ${status.fileCount}."
    }

    /** The same in a few words, for a notification or a tooltip. */
    fun syncShort(status: EngineStatus): String {
        val transfer = status.transfer
        return when {
            !status.connected -> "Ei yhteyttä"
            transfer != null -> (if (transfer.sending) "Lähetetään " else "Vastaanotetaan ") + "${transfer.percent} %"
            status.checking || status.syncing -> "Synkronoidaan – älä katkaise yhteyttä"
            status.problemCount > 0 -> "Ongelmia – avaa MyFolder"
            status.peerSettled == true && status.peerProblems > 0 -> "Toisessa laitteessa on ongelmia"
            status.peerSettled == true -> "Valmista molemmissa laitteissa"
            status.peerSettled == false -> "Toinen laite käsittelee vielä"
            else -> "Yhdistetty, ajan tasalla"
        }
    }

    // ---- files sent one by one, outside the shared folder ----

    /**
     * One line on the whole. A file that is being sent, or waits its turn, comes before the
     * state of the shared folder: the connection must stay up until it has arrived.
     */
    fun status(sync: EngineStatus, sends: SendStatus): String = when {
        !sync.connected || !sends.busy -> sync(sync)
        sends.incoming > 0 -> "Vastaanotetaan toisen laitteen lähettämiä tiedostoja. Älä katkaise yhteyttä vielä."
        else -> {
            val left = sends.outgoing.count { it.state != SendState.FAILED }
            "Lähetetään toiselle laitteelle, jäljellä ${files(left)}. Älä katkaise yhteyttä vielä."
        }
    }

    /** The same in a few words, for a notification or a tooltip. */
    fun statusShort(sync: EngineStatus, sends: SendStatus): String {
        val transfer = sends.transfer
        return when {
            !sync.connected || !sends.busy -> syncShort(sync)
            transfer != null -> (if (transfer.sending) "Lähetetään " else "Vastaanotetaan ") + "${transfer.percent} %"
            else -> "Tiedostoja siirretään – älä katkaise yhteyttä"
        }
    }

    /** "video.mp4 (2,5 Gt): lähetetään 45 %". */
    fun outgoing(item: Outgoing, connected: Boolean, peerTooOld: Boolean): String {
        val state = when (item.state) {
            SendState.PREPARING -> "valmistellaan"
            SendState.WAITING -> when {
                peerTooOld -> "odottaa, kunnes toisen laitteen MyFolder on päivitetty"
                !connected -> "odottaa yhteyttä"
                else -> "jonossa"
            }
            SendState.SENDING -> "lähetetään ${if (item.size <= 0) 0 else (item.doneBytes * 100 / item.size).coerceIn(0, 100)} %"
            SendState.FAILED -> sendProblem(item.problem)
        }
        return "${item.name} (${Format.size(item.size)}): $state"
    }

    fun sendProblem(problem: SendProblem): String = when (problem) {
        SendProblem.NONE -> ""
        SendProblem.NO_SPACE -> "toisessa laitteessa ei ole tarpeeksi tilaa, yritetään uudelleen"
        SendProblem.NO_FOLDER -> "toisen laitteen vastaanottokansioon ei voi tallentaa, tarkista kansio sen MyFolderista"
        SendProblem.DAMAGED -> "tiedosto ei tullut ehjänä perille"
        SendProblem.SOURCE_GONE -> "tiedostoa ei enää löydy"
        SendProblem.UNREADABLE -> "tiedostoa ei voitu lukea"
        SendProblem.FAILED -> "lähetys ei onnistunut, yritetään uudelleen"
    }

    fun fileArrived(name: String, folder: String): String = "Vastaanotettu toiselta laitteelta: $name (kansioon $folder)"

    fun fileDelivered(name: String): String = "Lähetetty toiselle laitteelle: $name"

    /** Shown when the other device is connected but cannot take sent files yet. */
    const val PEER_TOO_OLD = "Toisen laitteen MyFolder on vanhempaa versiota eikä osaa vielä vastaanottaa lähetettyjä tiedostoja. Päivitä se."

    /** "Vastaanotetaan: video.mp4 · 45 % (1,1 Gt / 2,5 Gt) · 12 Mt/s · noin 2 min jäljellä". */
    fun transfer(progress: TransferProgress): String {
        val parts = ArrayList<String>()
        parts += (if (progress.sending) "Lähetetään: " else "Vastaanotetaan: ") + progress.path.substringAfterLast('/')
        parts += "${progress.percent} % (${Format.size(progress.doneBytes)} / ${Format.size(progress.totalBytes)})"
        if (progress.bytesPerSecond > 0) {
            parts += Format.size(progress.bytesPerSecond) + "/s"
            parts += timeLeft(progress.secondsLeft)
        }
        return parts.joinToString(" · ")
    }

    fun timeLeft(seconds: Long): String = when {
        seconds < 0 -> "aikaa ei voi vielä arvioida"
        seconds < 10 -> "muutama sekunti jäljellä"
        seconds < 90 -> "noin ${(seconds + 5) / 10 * 10} s jäljellä"
        seconds < 90 * 60 -> "noin ${(seconds + 30) / 60} min jäljellä"
        else -> "noin ${(seconds + 1800) / 3600} h jäljellä"
    }

    /** "Viimeksi ajan tasalla tänään klo 14.32", or null if the folders have never been in sync. */
    fun lastSynced(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (at <= 0) return null
        return "Viimeksi ajan tasalla ${dayAndClock(at, now, zone)}."
    }

    /** "tänään klo 14.32", "eilen klo 8.05" or "19.12.2026 klo 8.05". */
    fun dayAndClock(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val then = Instant.ofEpochMilli(at).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val clock = "klo ${then.hour}.${then.minute.toString().padStart(2, '0')}"
        val day = when (then.toLocalDate()) {
            today -> "tänään"
            today.minusDays(1) -> "eilen"
            else -> "${then.dayOfMonth}.${then.monthValue}.${then.year}"
        }
        return "$day $clock"
    }

    /** One line for the list of recent events. */
    fun activity(kind: ActivityKind, path: String): String = when (kind) {
        ActivityKind.RECEIVED -> "Vastaanotettu: $path"
        ActivityKind.SENT -> "Lähetetty: $path"
        ActivityKind.DELETED -> "Poistettu (roskakoriin): $path"
        ActivityKind.CONFLICT -> "Ristiriita, kopio tallennettu: $path"
        ActivityKind.NOT_RESTORED -> "Ei voitu hakea takaisin, toisessa laitteessa ei ollut tiedostoa: $path"
    }

    fun files(count: Int): String = if (count == 1) "1 tiedosto" else "$count tiedostoa"

    /** Where the storage goes, one line per item. */
    fun storage(info: StorageInfo): List<String> {
        val lines = ArrayList<String>()
        lines += "Jakokansio: ${files(info.sharedFiles)}, ${Format.size(info.sharedBytes)}"
        lines += if (info.trash.files == 0) "Roskakori: tyhjä" else "Roskakori: ${files(info.trash.files)}, ${Format.size(info.trash.bytes)}"
        if (info.unfinishedFiles > 0) {
            lines += "Keskeneräiset siirrot: ${files(info.unfinishedFiles)}, ${Format.size(info.unfinishedBytes)}"
        }
        if (info.freeBytes >= 0) lines += "Vapaata tilaa: ${Format.size(info.freeBytes)}"
        return lines
    }

    fun lowSpace(info: StorageInfo): String? {
        if (!info.low) return null
        val hint = if (info.trash.bytes > 0) " Roskakorin tyhjentäminen vapauttaa ${Format.size(info.trash.bytes)}." else ""
        return "Tila on loppumassa: vapaana on enää ${Format.size(info.freeBytes)}. Uusia tiedostoja ei pian voida vastaanottaa.$hint"
    }

    /** The choices offered for how long the trash keeps files. */
    val retentionDays = listOf(7, 14, 30, 90)

    /** The choices offered for how much the trash may hold; 0 is no limit. */
    val trashLimits = listOf(0L, 1L shl 30, 5L shl 30, 10L shl 30, 20L shl 30)

    fun trashLimit(bytes: Long): String = if (bytes <= 0) "Ei rajaa" else Format.size(bytes).replace(",0", "")

    fun trashPolicy(policy: TrashPolicy): String =
        "Tiedostot poistuvat roskakorista itsestään ${policy.days} päivän kuluttua." +
            if (policy.maxBytes > 0) " Jos roskakori kasvaa yli ${trashLimit(policy.maxBytes)}, vanhimmat poistetaan heti." else ""

    fun massDeletion(held: MassDeletion): String =
        "Jakokansiosta on poistunut tällä laitteella ${files(held.files)} kerralla " +
            "(esimerkiksi ${held.examples.take(3).joinToString { it.substringAfterLast('/') }}). " +
            "Poistoa ei ole vielä viety toiseen laitteeseen, eikä viedä ennen kuin päätät. Jos poisto oli tarkoitus, " +
            "vahvista se. Jos se oli vahinko, tiedostot voi hakea takaisin toisesta laitteesta."

    fun conflict(info: ConflictInfo): String {
        val day = info.copyTime.substringBefore(' ').split('-').let { p ->
            if (p.size == 3) "${p[2].trimStart('0')}.${p[1].trimStart('0')}.${p[0]}" else info.copyTime
        }
        val clock = info.copyTime.substringAfter(' ', "").take(5)
        return "Laitteen ${info.copyDevice} versio (muokattu $day klo $clock, ${Format.size(info.copySize)}) on tallessa kopiona." +
            if (info.originalExists) " Tiedostossa itsessään on toisen laitteen uudempi versio (${Format.size(info.originalSize)})."
            else " Itse tiedostoa ei enää ole."
    }
}
