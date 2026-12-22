package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import io.github.joonaduuniagentti.myfolder.core.tasks.Board
import io.github.joonaduuniagentti.myfolder.core.tasks.Repeat
import io.github.joonaduuniagentti.myfolder.core.tasks.Task
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskDates
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskList
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskTag
import io.github.joonaduuniagentti.myfolder.core.tasks.Urgency
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val LIST_WIDTH = 312.dp
private val GAP = 8.dp

// ---------------------------------------------------------------------- small helpers

/** A list's or a tag's colour as it is shown: light enough on dark, dark enough on light. */
@Composable
internal fun tone(color: Int): Color {
    val base = Color(0xFF000000L or color.toLong())
    return if (Look.colors.dark) lerp(base, Color.White, 0.22f) else lerp(base, Color.Black, 0.28f)
}

internal fun Modifier.anchor(anchor: Anchor): Modifier = onGloballyPositioned { anchor.rect = Rect(it.positionInRoot(), it.size.toSize()) }

/** A press that leaves the keyboard where it is: the field that is being written in stays open. */
@Composable
internal fun Modifier.quietClick(label: String? = null, onClick: () -> Unit): Modifier {
    val action by rememberUpdatedState(onClick)
    return pointerInput(Unit) { detectTapGestures(onTap = { action() }) }.semantics(mergeDescendants = true) {
        role = Role.Button
        if (label != null) contentDescription = label
        onClick {
            action()
            true
        }
    }
}

/**
 * Marks a field that is written in: a press outside it (or outside [area], if more belongs to
 * the field) closes it, and the shortcuts leave its keys alone.
 */
@Composable
internal fun Modifier.writing(ui: TasksUi, area: Anchor? = null): Modifier {
    val own = remember { Anchor() }
    val me = area ?: own
    DisposableEffect(me) { onDispose { if (ui.writingIn === me) ui.writingIn = null } }
    return (if (area == null) anchor(own) else this).onFocusChanged {
        if (it.isFocused) ui.writingIn = me else if (ui.writingIn === me) ui.writingIn = null
    }
}

/** A small button that is only a picture, for places where there are several beside each other. */
@Composable
private fun SmallBtn(icon: ImageVector, label: String, color: Color = Look.colors.muted, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, color, 17.dp) }
}

// ---------------------------------------------------------------------- the screen

/** The tasks: lists side by side on the computer, one at a time on the phone, or a calendar of the tasks that have a day. */
@Composable
internal fun TasksScreen(state: AppState, actions: AppActions, nav: Navigator, wide: Boolean, visible: Boolean) {
    val store = actions.tasks()
    if (store == null) {
        Page("Tehtävät", wide) { Hint(if (state.error != null) "Tehtäviä ei voi lukea: ${state.error}" else "Luetaan…") }
        return
    }
    val ui = remember(store) { nav.tasksOf(store) }
    ui.onPhone = state.onPhone
    LaunchedEffect(ui, visible) {
        while (visible) {
            ui.tick() // "Tänään" turns into "Eilen" by itself
            delay(20_000)
        }
    }
    val wanted = nav.taskWanted
    LaunchedEffect(ui, wanted) {
        if (wanted == null) return@LaunchedEffect
        nav.taskWanted = null
        if (wanted.id == null) ui.writeNew() else ui.reveal(wanted.id)
    }
    actions.OnBack(ui.calendar) { ui.showCalendar(false) }
    actions.OnBack(ui.searching || ui.search.isNotEmpty()) { ui.endSearch() }
    actions.OnBack(ui.menu != null) { ui.menu = null }

    val focus = LocalFocusManager.current
    // The button that brought the user here does not keep the keyboard: a space is not a press on it.
    LaunchedEffect(Unit) { if (wide && wanted == null && nav.taskWanted == null) focus.clearFocus() }
    val origin = remember { Anchor() }
    Box(
        Modifier.fillMaxSize().anchor(origin).pointerInput(ui) {
            // A press outside the field that is written in closes it, as people expect: an edited task is stored then.
            // Otherwise a press on an empty place takes the keyboard from the button that was pressed last.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val area = ui.writingIn
                if (ui.menu != null || area?.rect?.contains(origin.rect.topLeft + down.position) == true) return@awaitEachGesture
                if (area == null) {
                    if (waitForUpOrCancellation() != null) focus.clearFocus()
                    return@awaitEachGesture
                }
                val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
                if ((up.position - down.position).getDistance() < viewConfiguration.touchSlop) focus.clearFocus()
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            TasksHead(ui, nav, wide)
            store.problem?.let { Txt(it, Modifier.padding(horizontal = if (wide) 28.dp else 20.dp, vertical = 6.dp), Look.type.small, Look.colors.danger) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (ui.calendar) TasksCalendar(ui, wide) else if (wide) WideBoard(ui, nav, actions) else NarrowBoard(ui, nav, actions)
            }
        }
        TaskMenus(ui, actions, wide, origin)
    }
}

@Composable
private fun TasksHead(ui: TasksUi, nav: Navigator, wide: Boolean) {
    val colors = Look.colors
    val anchor = remember { Anchor() }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(ui.searchWish) {
        if (ui.searchWish == null) return@LaunchedEffect
        withFrameNanos { }
        requester.requestFocus()
        ui.searchWish = null
    }

    @Composable
    fun Name() {
        Row(
            Modifier.anchor(anchor).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { ui.menu = TaskMenu.Views(anchor.rect) }
                .semantics { contentDescription = "Näkymä ${ui.view.name}. Vaihda näkymää" }.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Txt(ui.view.name, Modifier.widthIn(max = if (wide) 340.dp else 220.dp), Look.type.title, maxLines = 1)
            Glyph(Icons.Down, colors.muted, 20.dp)
        }
    }

    @Composable
    fun Search(modifier: Modifier) = Field(
        ui.search, { ui.search = it }, "Hae tehtävistä",
        modifier.focusRequester(requester).writing(ui)
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                    ui.endSearch()
                    focus.clearFocus()
                    true
                } else {
                    false
                }
            },
        icon = Icons.Search, clearable = true,
    )

    if (wide) {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 28.dp, top = 18.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Name()
            Segments(listOf("Listat", "Kalenteri"), if (ui.calendar) 1 else 0) { ui.showCalendar(it == 1) }
            Spacer(Modifier.weight(1f))
            if (!ui.calendar) Search(Modifier.widthIn(max = 250.dp))
            IconBtn(Icons.Settings, "Tehtävien asetukset") { nav.showTaskSettings = true }
        }
        return
    }
    if (ui.searching && !ui.calendar) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Back, "Lopeta haku") { ui.endSearch() }
            Search(Modifier.weight(1f))
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Name()
        Spacer(Modifier.weight(1f))
        if (!ui.calendar) IconBtn(Icons.Search, "Hae tehtävistä", color = colors.text) { ui.startSearch() }
        IconBtn(if (ui.calendar) Icons.Tasks else Icons.Calendar, if (ui.calendar) "Näytä listat" else "Näytä kalenteri", color = if (ui.calendar) colors.phone else colors.text) {
            ui.showCalendar(!ui.calendar)
        }
    }
}

/** A few choices in one frame, of which one is always chosen. */
@Composable
internal fun Segments(labels: List<String>, chosen: Int, onChoose: (Int) -> Unit) {
    val colors = Look.colors
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.clip(shape).background(colors.panel).border(1.dp, colors.line, shape).padding(3.dp)) {
        for ((index, label) in labels.withIndex()) {
            val on = index == chosen
            Box(
                Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) colors.raised else Color.Transparent)
                    .clickable(role = Role.RadioButton) { onChoose(index) }.semantics { selected = on }.heightIn(min = 38.dp).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(label, style = Look.type.small.copy(fontWeight = if (on) Look.type.strong.fontWeight else null), color = if (on) colors.text else colors.muted, maxLines = 1) }
        }
    }
}

// ---------------------------------------------------------------------- the lists

/** Stands on the screen for the list that comes to be when the first task is written. */
private fun firstList(ui: TasksUi) = TaskList(TasksUi.NO_LIST, "Tehtävät", Board.COLORS[0], ui.view.id)

@Composable
private fun WideBoard(ui: TasksUi, nav: Navigator, actions: AppActions) {
    val scroll = rememberScrollState()
    val lists = ui.lists
    val haptic = LocalHapticFeedback.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = with(LocalDensity.current) { maxWidth.toPx() }
        // A list that was asked for with the keyboard, or was just made, is brought into sight.
        val wanted = ui.addWish?.id ?: ui.renaming?.listId ?: ui.taskWish?.id?.let { ui.board.task(it)?.listId }
        LaunchedEffect(wanted) {
            if (wanted == null) return@LaunchedEffect
            repeat(2) { withFrameNanos { } }
            val box = ui.spot(wanted).takeIf { it.shown }?.box ?: return@LaunchedEffect
            val left = box.left - ui.boardAt.rect.left
            if (left < 0) scroll.animateScrollBy(left - 28) else if (left + box.width > room) scroll.animateScrollBy(left + box.width - room + 28)
        }
        Row(
            Modifier.fillMaxSize().taskDrag(ui, haptic).horizontalScroll(scroll).padding(start = 28.dp, end = 28.dp, bottom = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            for (list in lists.ifEmpty { listOf(firstList(ui)) }) {
                key(list.id) { ListColumn(ui, list, nav, actions, wide = true, Modifier.width(LIST_WIDTH)) }
            }
            if (lists.isNotEmpty()) {
                val shape = RoundedCornerShape(16.dp)
                Row(
                    Modifier.width(190.dp).clip(shape).border(1.dp, Look.colors.line, shape).clickable(role = Role.Button) { ui.addList() }.padding(horizontal = 16.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Glyph(Icons.Plus, Look.colors.muted, 18.dp)
                    Txt("Uusi lista", color = Look.colors.muted, maxLines = 1)
                }
            }
        }
        SideScroll(scroll)
        DragOverlay(ui, wide = true)
        AutoScroll(ui, sideways = { scroll.dispatchRawDelta(it) }, onEdge = {})
    }
}

/** For a mouse without a sideways wheel: shows how far the lists go, and moves them. */
@Composable
private fun BoxScope.SideScroll(scroll: ScrollState) {
    if (scroll.maxValue <= 0 || scroll.maxValue == Int.MAX_VALUE) return // everything fits, or has not been measured yet
    BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 28.dp, vertical = 5.dp).height(10.dp)) {
        val density = LocalDensity.current
        val track = with(density) { maxWidth.toPx() }
        val whole = track + scroll.maxValue
        val thumb = track * track / whole
        val drag = rememberDraggableState { scroll.dispatchRawDelta(it * whole / track) }
        Box(
            Modifier.offset { IntOffset(((track - thumb) * scroll.value / scroll.maxValue).roundToInt(), 0) }.width(with(density) { thumb.toDp() }).fillMaxHeight()
                .clip(CircleShape).background(Look.colors.line).draggable(drag, Orientation.Horizontal),
        )
    }
}

@Composable
private fun NarrowBoard(ui: TasksUi, nav: Navigator, actions: AppActions) {
    val lists = ui.lists
    if (lists.isEmpty()) {
        Box(Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp, vertical = 8.dp)) { ListColumn(ui, firstList(ui), nav, actions, wide = false, Modifier.fillMaxWidth()) }
        return
    }
    val current by rememberUpdatedState(lists)
    val pager = rememberPagerState(initialPage = lists.indexOfFirst { it.id == ui.active?.id }.coerceAtLeast(0)) { current.size }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val active = ui.active?.id
    // The page follows the list that was chosen, and the choice follows the page that was swiped to.
    LaunchedEffect(active, lists.map { it.id }) {
        val page = current.indexOfFirst { it.id == active }
        if (page >= 0 && page != pager.currentPage) pager.animateScrollToPage(page)
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page -> if (!pager.isScrollInProgress) current.getOrNull(page)?.let { ui.activate(it.id) } }
    }
    Column(Modifier.fillMaxSize()) {
        ListTabs(ui, lists, pager)
        Box(Modifier.weight(1f).fillMaxWidth().taskDrag(ui, haptic)) {
            HorizontalPager(
                pager, Modifier.fillMaxSize(), key = { current.getOrNull(it)?.id ?: it }, contentPadding = PaddingValues(horizontal = 20.dp), pageSpacing = 12.dp,
                userScrollEnabled = ui.drag == null, verticalAlignment = Alignment.Top,
            ) { page ->
                val list = current.getOrNull(page) ?: return@HorizontalPager
                Box(Modifier.fillMaxSize().imePadding().padding(top = 4.dp, bottom = 10.dp)) { ListColumn(ui, list, nav, actions, wide = false, Modifier.fillMaxWidth()) }
            }
            DragOverlay(ui, wide = false)
            AutoScroll(ui, sideways = {}, onEdge = { step ->
                val target = pager.currentPage + step
                if (target in current.indices) scope.launch { pager.animateScrollToPage(target) }
            })
        }
    }
}

@Composable
private fun ListTabs(ui: TasksUi, lists: List<TaskList>, pager: PagerState) {
    val scroll = rememberScrollState()
    val places = remember { HashMap<String, Rect>() }
    val density = LocalDensity.current
    val shown = lists.getOrNull(pager.currentPage)?.id
    LaunchedEffect(shown) {
        withFrameNanos { }
        val place = places[shown] ?: return@LaunchedEffect
        val margins = with(density) { 40.dp.toPx() } // on both sides together
        if (place.left < scroll.value) scroll.animateScrollTo(place.left.roundToInt())
        else if (place.right + margins > scroll.value + scroll.viewportSize) scroll.animateScrollTo((place.right + margins - scroll.viewportSize).roundToInt())
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val shape = RoundedCornerShape(12.dp)
        for (list in lists) {
            key(list.id) {
                val on = list.id == shown
                Row(
                    Modifier.onGloballyPositioned { places[list.id] = Rect(it.positionInParent(), it.size.toSize()) }.clip(shape).background(Look.colors.panel)
                        .border(if (on) 1.5.dp else 1.dp, if (on) tone(list.color) else Look.colors.line, shape)
                        .clickable(role = Role.Tab) { ui.activate(list.id) }.semantics { selected = on }.heightIn(min = 40.dp).padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(tone(list.color)))
                    Txt(
                        list.name.ifBlank { "Nimetön" } + (if (list.openCount > 0) " ${list.openCount}" else ""), Modifier.widthIn(max = 180.dp),
                        if (on) Look.type.small.copy(fontWeight = Look.type.strong.fontWeight) else Look.type.small, if (on) Look.colors.text else Look.colors.muted, maxLines = 1,
                    )
                }
            }
        }
        Box(
            Modifier.size(40.dp).clip(shape).background(Look.colors.panel).border(1.dp, Look.colors.line, shape).clickable(role = Role.Button) { ui.addList() }
                .semantics { contentDescription = "Uusi lista" },
            contentAlignment = Alignment.Center,
        ) { Glyph(Icons.Plus, Look.colors.muted, 18.dp) }
    }
}

@Composable
private fun ListColumn(ui: TasksUi, list: TaskList, nav: Navigator, actions: AppActions, wide: Boolean, modifier: Modifier) {
    val colors = Look.colors
    val color = tone(list.color)
    val real = list.id != TasksUi.NO_LIST
    val spot = ui.spot(list.id)
    DisposableEffect(spot) {
        spot.shown = true
        onDispose { spot.shown = false }
    }
    val shape = RoundedCornerShape(18.dp)
    val lines = if (real) ui.lines(list) else emptyList()

    // A task that was looked for or moved with the keyboard is brought into sight before it takes the keyboard.
    val wish = ui.taskWish
    LaunchedEffect(wish, lines.size) {
        val index = lines.indexOfFirst { it is ListLine.Item && it.task.id == wish?.id }
        if (wish == null || index < 0) return@LaunchedEffect
        val seen = spot.state.layoutInfo.let { info -> info.visibleItemsInfo.any { it.index == index && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset } }
        if (!seen) spot.state.scrollToItem(maxOf(0, index - 1))
    }

    Column(
        modifier.alpha(if (ui.drag?.task == null && ui.drag?.list?.id == list.id) 0.35f else 1f)
            .onGloballyPositioned { spot.box = Rect(it.positionInRoot(), it.size.toSize()) }
            .clip(shape).background(colors.panel).border(1.dp, lerp(colors.line, color, if (ui.active?.id == list.id || !real) 0.6f else 0.3f), shape),
    ) {
        ListHead(ui, list, real)
        AddBox(ui, list, nav, wide)
        LazyColumn(
            Modifier.weight(1f, fill = false).fillMaxWidth().onGloballyPositioned { spot.view = Rect(it.positionInRoot(), it.size.toSize()) },
            state = spot.state, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = GAP, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(GAP),
        ) {
            if (!real) item(key = "start") { FirstSteps(ui, actions) }
            items(lines, key = { it.key }) { line ->
                when (line) {
                    is ListLine.Item -> Box(Modifier.animateItem()) {
                        if (ui.editing?.id == line.task.id) TaskEditor(ui, line.task, list, nav) else TaskCard(ui, line.task, list, wide, underTag = list.groupByTag && !line.task.pinned && !line.task.done)
                    }
                    is ListLine.Group -> {
                        val tint = line.tag?.let { tone(it.color) } ?: colors.muted
                        Row(Modifier.animateItem().padding(start = 4.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Txt(line.tag?.name ?: "Ei tägiä", style = Look.type.small.copy(fontWeight = Look.type.strong.fontWeight), color = tint, maxLines = 1)
                            Txt("${line.count}", style = Look.type.small, color = colors.muted)
                        }
                    }
                    is ListLine.Done -> Row(
                        Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { ui.store.setShowDone(list.id, !list.showDone) }
                            .heightIn(min = 40.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Glyph(Icons.Forward, colors.muted, 15.dp, Modifier.rotate(if (line.open) 90f else 0f))
                        Txt("Valmiit (${line.count})", style = Look.type.small, color = colors.muted)
                    }
                    is ListLine.Nothing -> Hint(line.text, Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
                }
            }
        }
    }
}

/** What is told when there are no tasks at all yet. */
@Composable
private fun FirstSteps(ui: TasksUi, actions: AppActions) {
    var old by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { actions.hasOldTasks() }.let { old = it } }
    Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Hint("Kirjoita ensimmäinen tehtävä yllä olevaan kenttään ja paina Enter. Perään voi lisätä päivän ja kellonajan, esimerkiksi @huomenna tai @pe 14:00.")
        Hint("Tehtävät siirtyvät toiseen laitteeseen, kun yhteys on päällä.")
        if (old) {
            Btn("Tuo vanhan Tehtävät-sovelluksen tiedot", kind = ButtonKind.MAIN) { actions.importOldTasks(choose = false) { ui.toast = Toast(it, undo = false) } }
        }
        TextBtn("Uusi lista") { ui.addList() }
    }
}

@Composable
private fun ListHead(ui: TasksUi, list: TaskList, real: Boolean) {
    val colors = Look.colors
    val color = tone(list.color)
    val anchor = remember { Anchor() }
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(38.dp).clip(CircleShape).then(if (real) Modifier.clickable(role = Role.Button) { ui.menu = TaskMenu.OfList(list.id, anchor.rect) } else Modifier)
                .semantics { contentDescription = "Vaihda listan väriä" },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(14.dp).clip(CircleShape).background(color)) }
        val renaming = ui.renaming?.takeIf { it.listId == list.id }
        if (renaming != null) {
            key(renaming) { ListName(ui, list, renaming, Modifier.weight(1f)) }
        } else {
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                    .then(if (real) Modifier.clickable(role = Role.Button) {
                        ui.activate(list.id)
                        ui.startRename(list.id)
                    } else Modifier).padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) { Txt(list.name.ifBlank { "Nimetön" }, style = Look.type.section, color = if (list.name.isBlank()) colors.muted else colors.text, maxLines = 1) }
        }
        if (list.openCount > 0) Txt("${list.openCount}", Modifier.padding(horizontal = 6.dp), Look.type.small.copy(fontWeight = Look.type.strong.fontWeight), color)
        if (real) {
            Box(
                Modifier.size(40.dp).anchor(anchor).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { ui.menu = TaskMenu.OfList(list.id, anchor.rect) }
                    .semantics { contentDescription = "Listan ${list.name.ifBlank { "Nimetön" }} valikko" },
                contentAlignment = Alignment.Center,
            ) { Glyph(Icons.More, colors.muted, 20.dp) }
        }
    }
}

/** The name of a list while it is written. Enter goes on to the field for the first task. */
@Composable
private fun ListName(ui: TasksUi, list: TaskList, name: NameEdit, modifier: Modifier) {
    val requester = remember { FocusRequester() }
    var had by remember { mutableStateOf(false) }

    fun finish(keep: Boolean) {
        if (ui.renaming === name) ui.finishRename(keep)
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        requester.requestFocus()
    }
    BasicTextField(
        name.text, { name.text = it.copy(text = it.text.take(60)) },
        modifier.focusRequester(requester).writing(ui)
            .onFocusChanged {
                if (it.isFocused) had = true else if (had) finish(keep = true)
            }
            .onPreviewKeyEvent {
                when {
                    it.type != KeyEventType.KeyDown -> false
                    it.key == Key.Escape -> {
                        finish(keep = false)
                        true
                    }
                    it.key == Key.Tab -> {
                        finish(keep = true)
                        ui.writeNew(list.id)
                        true
                    }
                    else -> false
                }
            }.semantics { contentDescription = "Listan nimi" }.padding(horizontal = 4.dp),
        singleLine = true, textStyle = Look.type.section.copy(color = Look.colors.text), cursorBrush = SolidColor(Look.colors.phone),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onAny = {
            finish(keep = true)
            ui.writeNew(list.id)
        }),
    ) { inner ->
        Box {
            if (name.text.text.isEmpty()) Txt("Nimeä lista", style = Look.type.section, color = Look.colors.muted, maxLines = 1)
            inner()
        }
    }
}

/** The field at the top of each list. Enter adds the task, and the field is ready for the next one. */
@Composable
private fun AddBox(ui: TasksUi, list: TaskList, nav: Navigator, wide: Boolean) {
    val colors = Look.colors
    val color = tone(list.color)
    val draft = ui.drafts[list.id] ?: TextFieldValue()
    var focused by remember { mutableStateOf(false) }
    val area = remember { Anchor() }
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val field = remember { FieldText() }
    SideEffect { field.drawn(draft) }
    val wish = ui.addWish
    LaunchedEffect(wish) {
        if (wish?.id != list.id) return@LaunchedEffect
        withFrameNanos { }
        requester.requestFocus()
        ui.addWish = null
    }

    fun add() {
        if (!ui.add(list.id)) return
        field.added()
        scope.launch { ui.spot(list.id).state.scrollToItem(0) }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).anchor(area)
            .clip(RoundedCornerShape(12.dp)).background(lerp(colors.panel, color, if (focused) 0.2f else 0.13f)),
    ) {
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph(Icons.Plus, color, 18.dp, Modifier.offset(y = 12.dp))
            BasicTextField(
                draft,
                { now ->
                    val new = field.changed(now)
                    // What the field had a moment ago, which may be newer than what was last drawn.
                    val entered = if (ui.onPhone) enterPressed(ui.drafts[list.id] ?: TextFieldValue(), new) else null
                    if (entered != null) {
                        ui.drafts[list.id] = entered
                        add()
                    } else {
                        ui.drafts[list.id] = new
                    }
                },
                Modifier.weight(1f).focusRequester(requester).writing(ui, area)
                    .onFocusChanged {
                        focused = it.isFocused
                        if (it.isFocused && list.id != TasksUi.NO_LIST) ui.activate(list.id)
                    }
                    .onPreviewKeyEvent {
                        when {
                            it.type != KeyEventType.KeyDown -> false
                            it.key == Key.Enter || it.key == Key.NumPadEnter -> {
                                if (it.isShiftPressed) ui.drafts[list.id] = withLineBreak(ui.drafts[list.id] ?: TextFieldValue()) else add()
                                true
                            }
                            it.key == Key.Tab -> {
                                focus.moveFocus(if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                                true // a tab in the text would only be an odd gap
                            }
                            it.key == Key.Escape -> {
                                ui.drafts.remove(list.id)
                                focus.clearFocus()
                                true
                            }
                            else -> false
                        }
                    }.semantics { contentDescription = "Lisää tehtävä listaan ${list.name.ifBlank { "Nimetön" }}" },
                textStyle = Look.type.body.copy(color = colors.text), cursorBrush = SolidColor(colors.phone), maxLines = 8,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
            ) { inner ->
                Box(Modifier.heightIn(min = 44.dp).padding(vertical = 11.dp)) {
                    if (draft.text.isEmpty()) Txt(if (focused) "Esim. Soita Matille @pe 14:00" else "Lisää tehtävä", color = if (focused) colors.muted else lerp(color, colors.text, 0.35f), maxLines = 1)
                    inner()
                }
            }
        }
        if (focused && ui.board.tags.isNotEmpty()) {
            TagPicker(ui.board.tags, ui.draftTags[list.id] ?: emptyList(), Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), onEdit = {
                focus.clearFocus()
                nav.showTaskSettings = true
            }) { ui.draftTags[list.id] = it }
        }
    }
}

/** The tags as buttons: those that are chosen are filled. A press does not take the keyboard from the field. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagPicker(tags: List<TaskTag>, chosen: List<String>, modifier: Modifier = Modifier, more: (() -> Unit)? = null, onEdit: (() -> Unit)? = null, onChange: (List<String>) -> Unit) {
    val colors = Look.colors
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tag in tags) {
            if (more != null && tag.id !in chosen) continue
            val on = tag.id in chosen
            val tint = tone(tag.color)
            Box(
                Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) tint else tint.copy(alpha = 0.16f))
                    .quietClick { onChange(if (on) chosen - tag.id else chosen + tag.id) }.semantics { selected = on }.heightIn(min = 32.dp).padding(horizontal = 11.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(tag.name, style = Look.type.small, color = if (on) colors.panel else tint, maxLines = 1) }
        }
        if (more != null) {
            Box(Modifier.clip(RoundedCornerShape(9.dp)).quietClick(onClick = more).heightIn(min = 32.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                Txt("Muuta tägejä", style = Look.type.small, color = colors.muted)
            }
        } else if (onEdit != null) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)).quietClick("Muokkaa tägejä", onEdit), contentAlignment = Alignment.Center) { Glyph(Icons.Settings, colors.muted, 17.dp) }
        }
    }
}

// ---------------------------------------------------------------------- a task

private val cardShape = RoundedCornerShape(13.dp)

@Composable
private fun cardColor() = lerp(Look.colors.background, Look.colors.panel, 0.3f)

/** The circle that finishes a task. */
@Composable
internal fun TaskCircle(done: Boolean, color: Color, text: String, onClick: () -> Unit) {
    Box(
        Modifier.size(width = 42.dp, height = 40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Checkbox, onClick = onClick)
            .semantics {
                contentDescription = if (done) "Palauta keskeneräiseksi: $text" else "Merkitse valmiiksi: $text"
                selected = done
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(21.dp).clip(CircleShape).background(if (done) color else Color.Transparent).border(2.dp, color, CircleShape), contentAlignment = Alignment.Center) {
            if (done) Glyph(Icons.Check, Look.colors.panel, 14.dp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskCard(ui: TasksUi, task: Task, list: TaskList, wide: Boolean, lifted: Boolean = false, underTag: Boolean = false) {
    val colors = Look.colors
    val color = tone(list.color)
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val place = remember { Anchor() }
    val wish = ui.taskWish
    if (!lifted) {
        LaunchedEffect(wish) {
            if (wish?.id != task.id) return@LaunchedEffect
            repeat(2) { withFrameNanos { } }
            try {
                requester.requestFocus()
            } catch (_: IllegalStateException) {
                // Out of sight again already.
            }
            ui.taskWish = null
        }
        if (ui.flash == task.id) {
            LaunchedEffect(Unit) {
                delay(1_800)
                if (ui.flash == task.id) ui.flash = null
            }
        }
    }
    val held = !lifted && ui.drag?.task?.id == task.id
    val border = when {
        ui.flash == task.id -> colors.phone
        focused -> colors.computer
        task.pinned && !task.done -> color
        else -> colors.line
    }
    // The tag that is the heading above is not repeated.
    val tags = ui.board.tagsOf(task).drop(if (underTag) 1 else 0)
    val brief = task.text.lineSequence().first().take(80)

    Box(Modifier.fillMaxWidth().alpha(if (held) 0.3f else 1f).anchor(place).hoverable(hover)) {
        Row(
            Modifier.fillMaxWidth().clip(cardShape).background(cardColor()).border(1.dp, border, cardShape)
                .focusRequester(requester).onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused && !lifted) ui.activate(list.id)
                }
                .onPreviewKeyEvent { focused && !lifted && taskKey(ui, task, it) }
                .clickable(enabled = !lifted) { ui.startEdit(task.id) }
                .padding(horizontal = 2.dp, vertical = 2.dp),
        ) {
            if (!ui.circleRight) TaskCircle(task.done, color, brief) { ui.toggle(task.id) }
            Column(Modifier.weight(1f).padding(start = if (ui.circleRight) 12.dp else 0.dp, end = if (ui.circleRight) 0.dp else 10.dp, top = 8.dp, bottom = 9.dp)) {
                if (tags.isNotEmpty()) {
                    FlowRow(Modifier.padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        for (tag in tags) {
                            val tint = tone(tag.color)
                            Txt(tag.name, Modifier.clip(RoundedCornerShape(7.dp)).background(tint.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 2.dp), Look.type.tiny, tint, maxLines = 1)
                        }
                    }
                }
                Txt(task.text, style = if (task.done) Look.type.body.copy(textDecoration = TextDecoration.LineThrough) else Look.type.body, color = if (task.done) colors.muted else colors.text, maxLines = 3)
                if (task.due != null) {
                    FlowRow(Modifier.padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DueChip(ui, task) { ui.menu = TaskMenu.Schedule(task.id, place.rect) }
                        task.repeat?.let { MetaChip(Icons.Repeat, it.label, colors.muted, colors.raised) { ui.menu = TaskMenu.Schedule(task.id, place.rect) } }
                    }
                }
            }
            if (task.pinned && !task.done) Glyph(Icons.Pin, color, 15.dp, Modifier.padding(top = 11.dp, end = if (ui.circleRight) 0.dp else 11.dp))
            if (ui.circleRight) TaskCircle(task.done, color, brief) { ui.toggle(task.id) }
        }
        if (wide && !lifted && hovered && ui.drag == null) {
            val shape = RoundedCornerShape(10.dp)
            Row(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = if (ui.circleRight) 42.dp else 4.dp).clip(shape).background(colors.raised)) {
                if (!task.done) SmallBtn(Icons.Pin, if (task.pinned) "Irrota kiinnitys" else "Kiinnitä listan kärkeen", if (task.pinned) color else colors.muted) { ui.store.togglePin(task.id) }
                SmallBtn(Icons.Calendar, "Päivä, muistutus ja toisto") { ui.menu = TaskMenu.Schedule(task.id, place.rect) }
                SmallBtn(Icons.Trash, "Poista tehtävä") { ui.delete(task.id) }
            }
        }
    }
}

@Composable
private fun DueChip(ui: TasksUi, task: Task, onClick: () -> Unit) {
    val colors = Look.colors
    val due = task.due ?: return
    val tint = if (task.done) colors.muted else when (TaskDates.urgency(due, task.time, ui.now)) {
        Urgency.OVERDUE -> colors.danger
        Urgency.TODAY -> colors.warning
        Urgency.SOON -> colors.computer
        Urgency.LATER -> colors.muted
    }
    MetaChip(if (task.time != null) Icons.Bell else Icons.Calendar, TaskDates.show(due, task.time, ui.today), tint, if (tint == colors.muted) colors.raised else tint.copy(alpha = 0.15f), onClick)
}

@Composable
private fun MetaChip(icon: ImageVector, text: String, color: Color, back: Color, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(back).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Glyph(icon, color, 13.dp)
        Txt(text, style = Look.type.small, color = color, maxLines = 1)
    }
}

/** The keys of a task that has the keyboard. */
private fun taskKey(ui: TasksUi, task: Task, event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (event.isAltPressed && !event.isCtrlPressed) {
        when (event.key) {
            Key.DirectionUp -> ui.nudge(task.id, across = 0, down = -1)
            Key.DirectionDown -> ui.nudge(task.id, across = 0, down = 1)
            Key.DirectionLeft -> ui.nudge(task.id, across = -1, down = 0)
            Key.DirectionRight -> ui.nudge(task.id, across = 1, down = 0)
            else -> return false
        }
        return true
    }
    when (event.key) {
        Key.DirectionUp, Key.DirectionDown -> ui.neighbour(task.id, if (event.key == Key.DirectionUp) -1 else 1)?.let { ui.taskWish = Wish(it) }
        Key.Delete -> {
            val next = ui.neighbour(task.id, 1) ?: ui.neighbour(task.id, -1)
            ui.delete(task.id)
            next?.let { ui.taskWish = Wish(it) }
        }
        Key.Enter, Key.NumPadEnter -> if (event.isCtrlPressed) ui.toggle(task.id) else ui.startEdit(task.id)
        Key.F2 -> ui.startEdit(task.id)
        else -> return false
    }
    return true
}

/** The task while it is edited: the whole text, its tags, and what else can be done to it. */
@Composable
private fun TaskEditor(ui: TasksUi, task: Task, list: TaskList, nav: Navigator) {
    val edit = ui.editing ?: return
    val colors = Look.colors
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val place = remember { Anchor() }
    var had by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        requester.requestFocus()
    }

    fun act(work: () -> Unit) {
        if (ui.commitEdit()) work()
    }
    Column(
        Modifier.fillMaxWidth().anchor(place).clip(cardShape).background(cardColor()).border(1.5.dp, tone(list.color), cardShape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicTextField(
            edit.text,
            { new ->
                val entered = if (ui.onPhone) enterPressed(edit.text, new) else null
                edit.text = entered ?: new
                if (entered != null) ui.commitEdit()
            },
            Modifier.fillMaxWidth().focusRequester(requester).writing(ui, place)
                .onFocusChanged {
                    if (it.isFocused) had = true else if (had && ui.editing === edit) ui.commitEdit()
                }
                .onPreviewKeyEvent {
                    when {
                        it.type != KeyEventType.KeyDown -> false
                        it.key == Key.Enter || it.key == Key.NumPadEnter -> {
                            if (it.isShiftPressed) {
                                edit.text = withLineBreak(edit.text)
                            } else if (ui.commitEdit()) {
                                ui.taskWish = Wish(task.id)
                            }
                            true
                        }
                        it.key == Key.Tab -> {
                                focus.moveFocus(if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                                true // a tab in the text would only be an odd gap
                            }
                        it.key == Key.Escape -> {
                            ui.cancelEdit()
                            ui.taskWish = Wish(task.id)
                            true
                        }
                        else -> false
                    }
                }.semantics { contentDescription = "Tehtävän teksti" },
            textStyle = Look.type.body.copy(color = colors.text), cursorBrush = SolidColor(colors.phone),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { ui.commitEdit() }),
        )
        if (ui.board.tags.isNotEmpty()) {
            TagPicker(ui.board.tags, edit.tags, more = if (edit.allTags) null else ({ edit.allTags = true }), onEdit = { act { nav.showTaskSettings = true } }) { edit.tags = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EditAction(Icons.Calendar, "Ajastus") { act { ui.menu = TaskMenu.Schedule(task.id, place.rect) } }
            if (!task.done) EditAction(Icons.Pin, if (task.pinned) "Irrota" else "Kiinnitä") { act { ui.store.togglePin(task.id) } }
            EditAction(Icons.Trash, "Poista", colors.danger) { act { ui.delete(task.id) } }
        }
    }
}

@Composable
private fun EditAction(icon: ImageVector, label: String, color: Color = Look.colors.text, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Look.colors.raised).quietClick(onClick = onClick).heightIn(min = 38.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Glyph(icon, color, 15.dp)
        Txt(label, style = Look.type.small, color = color, maxLines = 1)
    }
}

// ---------------------------------------------------------------------- dragging

/**
 * Lifts a task (or, with the mouse, a list by its heading) and moves it. A mouse lifts it by
 * moving while pressed; a finger by staying still for a moment, because a moving finger scrolls.
 */
@Composable
private fun Modifier.taskDrag(ui: TasksUi, haptic: HapticFeedback): Modifier = pointerInput(ui) {
    // The places are measured from the corner of the window, the pointer from the corner of this element.
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val corner = ui.boardAt.rect.topLeft
        val start = corner + down.position
        val mouse = down.type == PointerType.Mouse
        val hit = ui.taskAt(start)
        val list = if (hit == null && mouse && ui.renaming == null) ui.listAt(start)?.takeIf { start.y < ui.spot(it.id).box.top + 46.dp.toPx() } else null
        if (hit == null && list == null || ui.menu != null) return@awaitEachGesture

        var now = down.position
        val slop = if (mouse) 5.dp.toPx() else viewConfiguration.touchSlop
        if (mouse) {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                now = change.position
                if ((now - down.position).getDistance() > slop) break
            }
        } else {
            val moved = withTimeoutOrNull(380) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    now = change.position
                    if (!change.pressed || event.changes.size > 1 || (now - down.position).getDistance() > slop) break
                }
                true
            }
            if (moved != null) return@awaitEachGesture
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        ui.commitEdit()
        val drag = if (hit != null) {
            TaskDrag(hit.first, hit.second, start - hit.third.topLeft, hit.third.size, corner + now)
        } else {
            val box = ui.spot(list!!.id).box
            TaskDrag(null, list, start - box.topLeft, box.size, corner + now)
        }
        ui.drag = drag
        ui.aim()
        var landed = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                // When the press is taken away, it looks like a release that somebody has used already.
                val released = !change.pressed && !change.isConsumed
                event.changes.forEach { it.consume() }
                if (!change.pressed) {
                    landed = released
                    break
                }
                drag.at = corner + change.position
                ui.aim()
            }
        } finally {
            // Taken away by the system (a call, the back gesture): the task stays where it was.
            if (ui.drag === drag) if (landed) ui.drop() else ui.drag = null
        }
    }
}.anchor(ui.boardAt)

/** The dragged thing under the pointer, and a line where it would land. */
@Composable
private fun DragOverlay(ui: TasksUi, wide: Boolean) {
    val drag = ui.drag ?: return
    val corner = ui.boardAt.rect.topLeft
    val density = LocalDensity.current
    val color = tone(drag.list.color)
    val place = drag.place
    Box(
        Modifier.offset { (drag.at - drag.grab - corner).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }
            .width(with(density) { drag.size.width.toDp() }).graphicsLayer {
                rotationZ = if (drag.task != null) 1.2f else 0.6f
                alpha = 0.9f
                shadowElevation = 18f
                shape = cardShape
            },
    ) {
        if (drag.task != null) {
            TaskCard(ui, drag.task, drag.list, wide, lifted = true)
        } else {
            Row(
                Modifier.fillMaxWidth().clip(cardShape).background(Look.colors.panel).border(1.dp, color, cardShape).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(color))
                Txt(drag.list.name.ifBlank { "Nimetön" }, style = Look.type.section, maxLines = 1)
            }
        }
    }
    if (place != null) {
        // Reading the pointer's place here keeps the line right also while the list scrolls under it.
        drag.at
        val gap = with(density) { GAP.toPx() }
        val line = if (place.listId != null) {
            val spot = ui.spot(place.listId)
            val rect = spot.tasks().firstOrNull { it.first == place.beforeId }?.second
            val y = (rect?.top?.minus(gap / 2) ?: spot.afterOpen(gap)).coerceIn(spot.view.top, maxOf(spot.view.top, spot.view.bottom))
            Rect(spot.view.left + gap * 1.5f, y - 1.5f * density.density, spot.view.right - gap * 1.5f, y + 1.5f * density.density)
        } else {
            val before = place.beforeId?.let { ui.spot(it).box }
            val last = ui.lists.lastOrNull { it.id != drag.list.id }?.let { ui.spot(it.id).box } ?: Rect.Zero
            val x = before?.left?.minus(gap) ?: (last.right + gap)
            Rect(x - 1.5f * density.density, last.top, x + 1.5f * density.density, last.top + drag.size.height)
        }
        Box(
            Modifier.offset { IntOffset((line.left - corner.x).roundToInt(), (line.top - corner.y).roundToInt()) }
                .size(with(density) { line.width.toDp() }, with(density) { line.height.toDp() }).clip(CircleShape).background(color),
        )
    }
}

/** Near an edge the lists scroll by themselves; on the phone, waiting at the side changes the list. */
@Composable
private fun AutoScroll(ui: TasksUi, sideways: (Float) -> Unit, onEdge: (Int) -> Unit) {
    val drag = ui.drag ?: return
    val density = LocalDensity.current
    LaunchedEffect(drag) {
        val edge: (Dp) -> Float = { with(density) { it.toPx() } }
        var edgeSince = 0L
        while (ui.drag === drag) {
            val time = withFrameNanos { it } / 1_000_000
            val at = drag.at
            val area = ui.boardAt.rect
            if (drag.task != null) {
                val spot = drag.place?.listId?.let { ui.spot(it) }
                if (spot != null) {
                    val step = edge(9.dp)
                    if (at.y < spot.view.top + edge(56.dp)) spot.state.dispatchRawDelta(-step)
                    else if (at.y > spot.view.bottom - edge(56.dp)) spot.state.dispatchRawDelta(step)
                }
            }
            if (at.x > area.right - edge(50.dp)) sideways(edge(11.dp)) else if (at.x < area.left + edge(50.dp)) sideways(-edge(11.dp))
            val side = if (at.x < area.left + edge(28.dp)) -1 else if (at.x > area.right - edge(28.dp)) 1 else 0
            if (side == 0) {
                edgeSince = 0
            } else if (edgeSince == 0L) {
                edgeSince = time
            } else if (time - edgeSince > 550) {
                edgeSince = time + 400
                onEdge(side)
            }
            ui.aim()
        }
    }
}

// ---------------------------------------------------------------------- the keyboard

/**
 * The shortcuts of the tasks, the same as in the old "Tehtävät" app. "@" is written with
 * AltGr, which is the same as Ctrl and Alt together: those are never shortcuts.
 */
internal fun tasksKey(ui: TasksUi, nav: Navigator, event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (event.key == Key.Escape && ui.menu != null) {
        ui.cancelMenu()
        return true
    }
    if (event.key == Key.F1) {
        ui.menu = if (ui.menu is TaskMenu.Help) null else TaskMenu.Help()
        return true
    }
    if (!event.isCtrlPressed || event.isAltPressed) return false
    when (event.key) {
        Key.L -> ui.addList()
        Key.N -> if (event.isShiftPressed) ui.addList() else ui.writeNew()
        Key.K -> ui.showCalendar(!ui.calendar)
        Key.F -> ui.startSearch()
        Key.Z -> if (ui.writingIn == null) ui.undo() else return false
        Key.PageDown -> ui.nextView(1)
        Key.PageUp -> ui.nextView(-1)
        Key.Comma -> nav.showTaskSettings = true
        else -> {
            val number = digits.indexOf(event.key) + 1
            val list = ui.lists.getOrNull(number - 1)
            if (number == 0 || list == null) return false
            ui.writeNew(list.id)
        }
    }
    return true
}

private val digits = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
