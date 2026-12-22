package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.sync.Texts

/**
 * The phone and the computer, and what is between them. A solid beam means a connection;
 * lights travel along it only while files are really moving, and in the direction they move.
 */
@Composable
internal fun LinkHero(state: AppState) {
    val colors = Look.colors
    val status = state.status
    val sends = state.sends
    val transfer = sends.transfer ?: status?.transfer
    val connected = state.connected
    val broken = state.linkState == LinkState.REFUSED || state.error != null
    val moving = connected && (status?.transferring == true || sends.busy)
    // Out of this device, or into it?
    val outwards = transfer?.sending ?: (status?.sending == true || (sends.busy && sends.incoming == 0))
    val toRight = if (state.onPhone) outwards else !outwards
    val flow = flow(moving)

    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.panel).border(1.dp, colors.line, shape).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(Modifier.fillMaxWidth().height(104.dp)) {
            val middle = size.height / 2
            val phoneSize = Size(44.dp.toPx(), 82.dp.toPx())
            val screenSize = Size(94.dp.toPx(), 62.dp.toPx())
            val from = phoneSize.width + 14.dp.toPx()
            val to = size.width - screenSize.width - 24.dp.toPx()

            // ---- the beam ----
            val start = Offset(from, middle)
            val end = Offset(to, middle)
            val beam = Brush.horizontalGradient(listOf(colors.phone, colors.computer), startX = from, endX = to)
            if (connected) {
                if (colors.dark) {
                    drawLine(beam, start, end, 18.dp.toPx(), StrokeCap.Round, alpha = 0.10f)
                    drawLine(beam, start, end, 9.dp.toPx(), StrokeCap.Round, alpha = 0.18f)
                }
                drawLine(beam, start, end, 2.5.dp.toPx(), StrokeCap.Round)
                if (moving) {
                    for (n in 0 until 3) {
                        val part = (flow.value + n / 3f) % 1f
                        val along = if (toRight) part else 1f - part
                        val at = Offset(from + (to - from) * along, middle)
                        val color = lerp(colors.phone, colors.computer, along)
                        drawCircle(color, 10.dp.toPx(), at, alpha = 0.22f)
                        drawCircle(color, 4.5.dp.toPx(), at)
                    }
                }
            } else {
                val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 9.dp.toPx()))
                drawLine(if (broken) colors.danger else colors.muted, start, end, 2.dp.toPx(), StrokeCap.Round, dash, alpha = if (broken) 0.9f else 0.55f)
            }

            // ---- the devices; the one that is not there is drawn dim ----
            val phoneThere = state.onPhone || connected
            val computerThere = !state.onPhone || connected
            device(Offset(0f, middle - phoneSize.height / 2), phoneSize, 10.dp.toPx(), if (phoneThere) colors.phone else colors.muted, phoneThere)
            drawLine(
                if (phoneThere) colors.phone else colors.muted,
                Offset(phoneSize.width * 0.36f, middle + phoneSize.height * 0.38f), Offset(phoneSize.width * 0.64f, middle + phoneSize.height * 0.38f),
                2.dp.toPx(), StrokeCap.Round, alpha = if (phoneThere) 1f else 0.5f,
            )
            val screenAt = Offset(size.width - screenSize.width - 10.dp.toPx(), middle - screenSize.height / 2 - 5.dp.toPx())
            val computerColor = if (computerThere) colors.computer else colors.muted
            device(screenAt, screenSize, 8.dp.toPx(), computerColor, computerThere)
            drawLine(
                computerColor, Offset(screenAt.x - 9.dp.toPx(), screenAt.y + screenSize.height + 9.dp.toPx()),
                Offset(screenAt.x + screenSize.width + 9.dp.toPx(), screenAt.y + screenSize.height + 9.dp.toPx()),
                3.dp.toPx(), StrokeCap.Round, alpha = if (computerThere) 1f else 0.5f,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (state.onPhone) "Tämä puhelin" else state.peerName ?: "Puhelin", Modifier.weight(1f), Look.type.small, colors.muted, 1)
            Txt(if (state.onPhone) state.peerName ?: "Tietokone" else "Tämä tietokone", Modifier, Look.type.small, colors.muted, 1)
        }
        Gap(4.dp)
        Txt(headline(state), style = Look.type.headline)
        if (state.error != null) Txt("Virhe: ${state.error}", color = colors.danger)
        Txt(linkText(state), color = colors.muted, style = Look.type.small)
        status?.let {
            Txt(Texts.status(it, sends))
            if (transfer != null) {
                Bar(if (transfer.totalBytes > 0) transfer.doneBytes.toFloat() / transfer.totalBytes else 0f, Modifier.padding(top = 6.dp))
                Hint(Texts.transfer(transfer))
            }
            if (!it.settled || it.peerSettled != true) {
                Texts.lastSynced(it.lastSyncedAt, System.currentTimeMillis())?.let { text -> Hint(text) }
            }
        }
        state.readError?.let { Hint("Tila ei päivity juuri nyt: $it", color = colors.danger) }
    }
}

/** Runs from 0 to 1 over and over while something moves; otherwise nothing is animated at all. */
@Composable
private fun flow(moving: Boolean): State<Float> {
    if (!moving) return remember { mutableFloatStateOf(0f) }
    return rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(2_400, easing = LinearEasing), RepeatMode.Restart))
}

private fun DrawScope.device(at: Offset, size: Size, corner: Float, color: androidx.compose.ui.graphics.Color, there: Boolean) {
    val round = CornerRadius(corner)
    drawRoundRect(color, at, size, round, alpha = if (there) 0.13f else 0.05f)
    drawRoundRect(color, at, size, round, style = Stroke(2.dp.toPx()), alpha = if (there) 1f else 0.5f)
}

private fun headline(state: AppState): String = when {
    state.error != null -> "Jokin on pielessä"
    !state.running -> "Käynnistyy"
    state.linkState == LinkState.NOT_PAIRED -> "Ei paritettu"
    state.linkState == LinkState.PAIRING -> "Paritus käynnissä"
    state.linkState == LinkState.WAITING -> if (state.onPhone) "Odottaa tietokonetta" else "Odottaa puhelinta"
    state.linkState == LinkState.CONNECTED -> "Yhteys päällä"
    else -> "Yhteys hylättiin"
}

private fun linkText(state: AppState): String = when {
    !state.running -> "Hetki vielä."
    state.linkState == LinkState.NOT_PAIRED -> "Laitteet tutustutetaan toisiinsa kerran. Sen jälkeen ne löytävät toisensa itse."
    state.linkState == LinkState.PAIRING -> if (state.onPhone) "Odotetaan tietokonetta." else "Odotetaan, että puhelin lukee koodin."
    state.linkState == LinkState.WAITING ->
        if (state.onPhone) "Kytke hotspot päälle ja yhdistä tietokone siihen."
        else "Yhdistä tietokone puhelimen hotspotiin ja pidä MyFolder päällä puhelimessa."
    state.linkState == LinkState.CONNECTED -> "Yhdistetty: ${state.linkDetail}"
    state.onPhone -> "Parita laitteet uudelleen."
    else -> "Puhelin ei hyväksynyt yhteyttä (${state.linkDetail}). Parita laitteet uudelleen."
}
