package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Look.type.body,
    color: Color = Look.colors.text,
    maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(text, modifier, style.copy(color = color), overflow = TextOverflow.Ellipsis, maxLines = maxLines)
}

/** Explaining text under the thing it explains. */
@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Look.colors.muted) = Txt(text, modifier, Look.type.small, color)

@Composable
fun Glyph(icon: ImageVector, color: Color = Look.colors.text, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Image(icon, contentDescription = null, modifier = modifier.size(size), colorFilter = ColorFilter.tint(color))
}

enum class ButtonKind { MAIN, QUIET, DANGER }

@Composable
fun Btn(
    label: String,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.QUIET,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = Look.colors
    val back = when (kind) {
        ButtonKind.MAIN -> colors.computer
        ButtonKind.QUIET -> colors.raised
        ButtonKind.DANGER -> colors.danger
    }
    val front = if (kind == ButtonKind.QUIET) colors.text else colors.onAccent
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(12.dp))
            .background(back)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Glyph(icon, front, 18.dp)
        Txt(label, style = Look.type.strong, color = front)
    }
}

/** A small action beside a heading, without a box of its own. */
@Composable
fun TextBtn(label: String, onClick: () -> Unit) {
    Txt(
        label,
        Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        Look.type.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), Look.colors.computer,
    )
}

/** Buttons side by side, continuing on the next line when they do not fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Buttons(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** A button that is only a picture. [label] says what it does to those who cannot see it. */
@Composable
fun IconBtn(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    color: Color = Look.colors.muted,
    enabled: Boolean = true,
    size: Dp = 22.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, if (enabled) color else color.copy(alpha = 0.35f), size) }
}

/**
 * A button above the keyboard. Unlike the others it never takes the focus, so the keyboard
 * stays open and the cursor stays where it is.
 */
@Composable
fun ToolBtn(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val action by rememberUpdatedState(onClick)
    val active by rememberUpdatedState(enabled)
    val back by animateColorAsState(if (on) Look.colors.computer else Color.Transparent)
    Box(
        Modifier
            .size(width = 42.dp, height = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(back)
            .pointerInput(Unit) { detectTapGestures(onTap = { if (active) action() }) }
            .semantics {
                contentDescription = label
                role = Role.Button
                selected = on
                onClick {
                    if (active) action()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val color = if (on) Look.colors.onAccent else Look.colors.text
        Glyph(icon, if (enabled) color else color.copy(alpha = 0.3f), 20.dp)
    }
}

/** A group of things that belong together. */
@Composable
fun Panel(modifier: Modifier = Modifier, accent: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = Look.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.panel)
            .border(1.dp, accent?.copy(alpha = 0.55f) ?: colors.line, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/** Something the user has to know or decide, marked with a colour and a sign. */
@Composable
fun Alert(title: String, color: Color = Look.colors.warning, icon: ImageVector = Icons.Warning, content: @Composable ColumnScope.() -> Unit) {
    Panel(accent = color) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph(icon, color, 20.dp)
            Txt(title, style = Look.type.section, color = color)
        }
        content()
    }
}

@Composable
fun Divider(modifier: Modifier = Modifier) = Spacer(modifier.fillMaxWidth().height(1.dp).background(Look.colors.line))

@Composable
fun Bar(fraction: Float, modifier: Modifier = Modifier) {
    val colors = Look.colors
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.raised)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(colors.between))
    }
}

@Composable
fun Toggle(label: String, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val colors = Look.colors
    val back by animateColorAsState(if (on) colors.computer else colors.raised)
    val shift by animateDpAsState(if (on) 20.dp else 0.dp)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Switch) { onChange(!on) }
            .semantics { selected = on }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(label, Modifier.weight(1f))
        Box(Modifier.size(width = 48.dp, height = 28.dp).clip(CircleShape).background(back).padding(4.dp)) {
            Box(Modifier.offset(x = shift).size(20.dp).clip(CircleShape).background(if (on) colors.onAccent else colors.muted))
        }
    }
}

/** One of a row of choices. The chosen one is filled. */
@Composable
fun Choice(label: String, chosen: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = Look.colors
    Box(
        Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(if (chosen) colors.computer else colors.raised)
            .clickable(enabled = enabled && !chosen, role = Role.RadioButton, onClick = onClick)
            .semantics { selected = chosen }
            .heightIn(min = 40.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, style = Look.type.small, color = if (chosen) colors.onAccent else colors.text) }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    look: VisualTransformation = VisualTransformation.None,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    /** Shows a button that empties the field while there is something in it. */
    clearable: Boolean = false,
) {
    val colors = Look.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    BasicTextField(
        value, onChange,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = hint },
        singleLine = true,
        textStyle = Look.type.body.copy(color = colors.text),
        cursorBrush = SolidColor(colors.phone),
        visualTransformation = look,
        keyboardOptions = keyboard,
        keyboardActions = actions,
        interactionSource = interaction,
    ) { inner ->
        Row(
            Modifier.clip(shape).background(colors.panel).border(1.dp, if (focused) colors.computer else colors.line, shape)
                .heightIn(min = 46.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) Glyph(icon, colors.muted, 18.dp)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Txt(hint, color = colors.muted, maxLines = 1)
                inner()
            }
            if (clearable && value.isNotEmpty()) {
                Box(
                    Modifier.size(26.dp).clip(CircleShape).clickable(role = Role.Button) { onChange("") }.semantics { contentDescription = "Tyhjennä kenttä" },
                    contentAlignment = Alignment.Center,
                ) { Glyph(Icons.Close, colors.muted, 16.dp) }
            }
        }
    }
}

/** A question on top of everything else. A press outside it is the same as cancelling. */
@Composable
fun Overlay(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val close by rememberUpdatedState(onClose)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { close() } }.imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        // The keyboard may leave less room than the question needs.
        Panel(Modifier.verticalScroll(rememberScrollState()).padding(20.dp).widthIn(max = 420.dp).pointerInput(Unit) { detectTapGestures { } }, content = content)
    }
}

/** A round mark with a number in it, for a tab where something waits. */
@Composable
fun BoxScope.Badge(count: Int) {
    if (count <= 0) return
    Box(
        Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-4).dp).heightIn(min = 16.dp).widthIn(min = 16.dp)
            .clip(CircleShape).background(Look.colors.warning).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(if (count > 9) "9+" else "$count", style = Look.type.tiny, color = Look.colors.onAccent) }
}

@Composable
fun Gap(height: Dp) = Spacer(Modifier.height(height))

@Composable
fun GapWide(width: Dp) = Spacer(Modifier.width(width))
