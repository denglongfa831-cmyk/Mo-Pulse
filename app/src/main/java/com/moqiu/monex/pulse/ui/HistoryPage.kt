package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.moqiu.monex.pulse.monitor.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class HistorySort(val label: String) {
    Latest("最新记录"), Oldest("最早记录"), Duration("测试时长"),
    Fps("平均 FPS"), Watts("平均功耗"), Temperature("最高温度")
}

private data class HistoryFilters(
    val app: String? = null, val from: String = "", val until: String = "",
    val minimum: String = "", val maximum: String = "", val starred: Boolean = false,
    val sort: HistorySort = HistorySort.Latest,
) {
    val firstDate get() = date(from)
    val lastDate get() = date(until)
    val isValid get() = (from.isBlank() || firstDate != null) && (until.isBlank() || lastDate != null) &&
        (firstDate == null || lastDate == null || firstDate!! <= lastDate!!) &&
        (minimum.isBlank() || minimum.toLongOrNull() != null) && (maximum.isBlank() || maximum.toLongOrNull() != null) &&
        (minimum.toLongOrNull() ?: 0) <= (maximum.toLongOrNull() ?: Long.MAX_VALUE)
}

private val historyFilterSaver = listSaver<HistoryFilters, String>(
    save = { listOf(it.app.orEmpty(), it.from, it.until, it.minimum, it.maximum, it.starred.toString(), it.sort.name) },
    restore = { HistoryFilters(it[0].ifEmpty { null }, it[1], it[2], it[3], it[4], it[5].toBoolean(), HistorySort.valueOf(it[6])) },
)

private fun filterHistory(history: List<CaptureItem>, filters: HistoryFilters, term: String): List<CaptureItem> {
    val zone = ZoneId.systemDefault()
    val dateStart = filters.firstDate
    val dateEnd = filters.lastDate
    val minSeconds = filters.minimum.toLongOrNull()
    val maxSeconds = filters.maximum.toLongOrNull()
    val group = history.filter { item ->
        val day = if (dateStart != null || dateEnd != null || term.isNotEmpty())
            Instant.ofEpochMilli(item.startedAt).atZone(zone).toLocalDate() else null
        (term.isEmpty() || item.label.contains(term, true) || item.packageName?.contains(term, true) == true ||
            item.title.contains(term, true) || item.notes.contains(term, true) ||
            formattedTime(item.startedAt).contains(term, true) || day.toString().contains(term, true)) &&
            (!filters.starred || item.favorite) && (filters.app == null || filters.app == item.packageName) &&
            (dateStart == null || day?.isBefore(dateStart) == false) && (dateEnd == null || day?.isAfter(dateEnd) == false) &&
            (minSeconds == null || item.durationMs / 1000 >= minSeconds) && (maxSeconds == null || item.durationMs / 1000 <= maxSeconds)
    }
    return when (filters.sort) {
        HistorySort.Latest -> group
        HistorySort.Oldest -> group.asReversed()
        HistorySort.Duration -> group.sortedByDescending(CaptureItem::durationMs)
        HistorySort.Fps -> group.sortedByDescending { it.averageFps ?: Double.NEGATIVE_INFINITY }
        HistorySort.Watts -> group.sortedByDescending { it.averageWatts.takeIf { _ -> it.powerDirection == PowerDirection.Discharging } ?: Double.NEGATIVE_INFINITY }
        HistorySort.Temperature -> group.sortedByDescending { it.maxTemp ?: Double.NEGATIVE_INFINITY }
    }
}

@Composable
private fun historyRows(history: List<CaptureItem>, filters: HistoryFilters, term: String): List<CaptureItem>? {
    if (term.isEmpty() && filters == HistoryFilters()) return history
    if (history.size <= 96) return remember(history, filters, term) { filterHistory(history, filters, term) }
    // Never allow "select all" to operate on a previous query while filtering.
    val result = remember(history, filters, term) { mutableStateOf<List<CaptureItem>?>(null) }
    LaunchedEffect(result) {
        if (term.isNotEmpty()) kotlinx.coroutines.delay(130)
        result.value = withContext(Dispatchers.Default) { filterHistory(history, filters, term) }
    }
    return result.value
}

@Composable
internal fun RecordsPage(scroll: androidx.compose.foundation.ScrollState, comparisonSeed: String?, onComparisonSeedConsumed: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by CaptureRecorder.history.pageState()
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable(stateSaver = historyFilterSaver) { mutableStateOf(HistoryFilters()) }
    var filterMenu by remember { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var actions by remember { mutableStateOf(false) }
    var selection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val selected = remember(selection) { selection.toSet() }
    fun select(ids: Collection<String>) { selection = ArrayList(ids) }
    var compare by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var export by remember { mutableStateOf<List<String>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(false) }
    val rows = historyRows(history, filters, query.trim())
    // Keep keyed rows mounted while a replacement is computed. Only a
    // completed result may be used for bulk selection.
    var previous by remember(history) { mutableStateOf(history) }
    if (rows != null) SideEffect { previous = rows }
    val visible = rows ?: previous
    val ids = remember(history) { history.mapTo(HashSet(), CaptureItem::id) }
    val chosen = remember(selected, ids) { selected.intersect(ids) }
    fun toggle(id: String) { select(if (id in selected) selected - id else selected + id) }

    val activePage = LocalPageActive.current
    LaunchedEffect(context, activePage) { if (activePage) CaptureRecorder.loadHistory(context) }
    LaunchedEffect(comparisonSeed, activePage) {
        if (activePage && comparisonSeed != null) {
            offset = 0
            select(listOf(comparisonSeed))
            selecting = true
            query = ""
            filters = HistoryFilters()
            onComparisonSeedConsumed()
        }
    }
    if (!selecting) QuickCapturePanel()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DisplaySectionTitle(if (selecting) "已选 ${chosen.size} 条" else "历史记录", Modifier.weight(1f))
        ReportIconButton(Glyph.Filter, "筛选与排序", selected = filters != HistoryFilters()) { filterMenu = true }
        ReportTextButton(if (selecting) "完成" else "多选", enabled = history.isNotEmpty() || selecting) {
            selecting = !selecting
            select(emptyList())
        }
    }
    ReportField(query, "搜索应用、标题、日期或备注", search = true) { query = it.take(140); offset = 0 }
    if (selecting) {
        DisplayCard {
            LabelRow {
                ReportTextButton(if (chosen.isEmpty()) "全选" else "清空",
                    enabled = chosen.isNotEmpty() || !rows.isNullOrEmpty()) {
                    select(if (chosen.isEmpty()) visible.map(CaptureItem::id) else emptyList())
                }
                ReportTextButton("对比", enabled = chosen.size in 2..4, emphasized = true) {
                    compare = ArrayList(history.map(CaptureItem::id).filter { it in chosen })
                }
                Box {
                    ReportMenu(actions, { actions = it }, 3, "批量操作", enabled = chosen.isNotEmpty()) {
                        ReportRowAction("全选筛选结果", Glyph.Check, enabled = !rows.isNullOrEmpty()) {
                            select(visible.map(CaptureItem::id))
                            actions = false
                        }
                        ReportRowAction("导出", Glyph.Export) {
                            export = history.map(CaptureItem::id).filter { it in chosen }
                            actions = false
                        }
                        ReportRowAction("删除所选", Glyph.Trash, dangerous = true) { actions = false; confirm = true }
                    }
                }
            }
        }
        if (chosen.size !in 2..4) Caption("对比需选 2–4 条记录")
    }
    if (problem) StatusLine(Glyph.Info, "无法删除选中的记录", error = true)
    if (filters != HistoryFilters() || query.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caption("${filters.sort.label} · ${visible.size} / ${history.size} 条", Modifier.weight(1f))
            ReportTextButton("重置") { filters = HistoryFilters(); query = ""; offset = 0 }
        }
    }
    if (rows != null && visible.isEmpty()) {
        if (history.isEmpty()) StatusLine(Glyph.Record, "暂无性能记录")
        else StatusLine(Glyph.Search, "没有匹配项")
    }
    // Keep each sampled surface bounded, including after loading more history.
    val dated = filters.sort == HistorySort.Latest || filters.sort == HistorySort.Oldest
    val zone = ZoneId.systemDefault()
    var priorDay: String? = null
    val pageSize = 24
    val start = minOf(offset, visible.lastIndex.coerceAtLeast(0) / pageSize * pageSize)
    for (index in start until minOf(start + pageSize, visible.size)) {
        val item = visible[index]
        key(item.id) {
            val timestamp = remember(item.startedAt, zone) { formattedTime(item.startedAt) }
            val day = timestamp.substringBefore(' ')
            if (dated && day != priorDay) DisplaySectionTitle(day)
            priorDay = day
            HistoryRow(item, selecting, item.id in chosen, dated, timestamp,
                open = { if (selecting) toggle(item.id) else onOpen(item.id) },
                hold = { selecting = true; toggle(item.id) })
        }
    }
    if (visible.size > pageSize) {
        fun page(index: Int) {
            offset = index
            scope.launch { scroll.scrollTo(0) }
        }
        LabelRow {
            ReportTextButton("上一页", enabled = start > 0 && rows != null) { page(start - pageSize) }
            Caption("${start / pageSize + 1} / ${visible.lastIndex / pageSize + 1}")
            ReportTextButton("下一页", enabled = start + pageSize < visible.size && rows != null) { page(start + pageSize) }
        }
    }
    if (filterMenu) HistoryFilterPage(filters, history, { filterMenu = false }) {
        filters = it; offset = 0; filterMenu = false
    }
    compare?.let { ids -> ComparePage(ids) { compare = null } }
    export?.let { ExportDataDialog(it) { export = null } }
    if (confirm) ConfirmDelete(chosen.size, { confirm = false }) {
        val ids = chosen
        confirm = false
        scope.launch {
            problem = !CaptureRecorder.delete(context, ids)
            if (!problem) { select(emptyList()); selecting = false }
        }
    }
}

@Composable
private fun HistoryFilterPage(
    original: HistoryFilters, history: List<CaptureItem>, close: () -> Unit, save: (HistoryFilters) -> Unit,
) {
    var draft by rememberSaveable(stateSaver = historyFilterSaver) { mutableStateOf(original) }
    var chooseApp by remember { mutableStateOf(false) }
    var chooseSort by remember { mutableStateOf(false) }
    val apps = remember(history) { history.filter { it.packageName != null }.distinctBy(CaptureItem::packageName) }
    val appLabel = apps.firstOrNull { it.packageName == draft.app }?.label ?: "全部应用"
    ReportDialog("筛选与排序", close) {
        DisplayCard {
            ReportRowAction("应用", Glyph.Device, appLabel, expanded = chooseApp) { chooseApp = !chooseApp }
            if (chooseApp) {
                DisplayDivider(Modifier.padding(horizontal = 12.dp))
                ReportRowAction("全部应用", Glyph.Layers, checked = draft.app == null) {
                    draft = draft.copy(app = null); chooseApp = false
                }
                apps.forEach { item ->
                    ReportRowAction(item.label, Glyph.Folder, checked = draft.app == item.packageName) {
                        draft = draft.copy(app = item.packageName); chooseApp = false
                    }
                }
            }
            DisplayDivider(Modifier.padding(horizontal = 12.dp))
            ReportRowAction("排序", Glyph.Filter, draft.sort.label, expanded = chooseSort) { chooseSort = !chooseSort }
            if (chooseSort) HistorySort.entries.forEach { sort ->
                ReportRowAction(sort.label, Glyph.Filter, checked = draft.sort == sort) {
                    draft = draft.copy(sort = sort); chooseSort = false
                }
            }
            DisplayDivider(Modifier.padding(horizontal = 12.dp))
            Box(Modifier.padding(horizontal = 13.dp)) {
                DisplayToggleRow("仅收藏", draft.starred) { draft = draft.copy(starred = !draft.starred) }
            }
        }
        SectionTitle("日期范围", "YYYY-MM-DD")
        ReportField(draft.from, "开始日期") { draft = draft.copy(from = it.take(10)) }
        ReportField(draft.until, "结束日期") { draft = draft.copy(until = it.take(10)) }
        SectionTitle("测试时长")
        AdaptiveColumns {
            Box(Modifier.weight(1f)) {
                ReportField(draft.minimum, "最短（秒）") { draft = draft.copy(minimum = it.filter(Char::isDigit).take(10)) }
            }
            Box(Modifier.weight(1f)) {
                ReportField(draft.maximum, "最长（秒）") { draft = draft.copy(maximum = it.filter(Char::isDigit).take(10)) }
            }
        }
        if (!draft.isValid) StatusLine(Glyph.Info, "检查日期格式及区间起止", error = true)
        AdaptiveColumns {
            ReportTextButton("重置", Modifier.weight(1f)) { draft = HistoryFilters() }
            ReportTextButton("应用", Modifier.weight(1f), enabled = draft.isValid, emphasized = true) { save(draft) }
        }
    }
}

@Composable
internal fun ReportField(value: String, hint: String, maxLines: Int = 1, search: Boolean = false, update: (String) -> Unit) {
    var editor by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(value)) }
    io.github.neoruaa.glasmio.ui.GlasmioEditableText(editor.copy(text = value), {
        editor = it
        if (it.text != value) update(it.text)
    }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
        singleLine = maxLines == 1, maxLines = maxLines, cursorBrush = SolidColor(palette.accent),
        textStyle = TextStyle(color = palette.ink, fontSize = 15.sp),
        decorationBox = { inner ->
            Row(Modifier.fillMaxWidth().surfaceMaterial(ControlShape)
                .heightIn(min = Rhythm.tap).padding(start = 12.dp, end = if (search && value.isNotEmpty()) 3.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (search) Icon(Glyph.Search, Modifier.size(17.dp), palette.muted)
                Box(Modifier.weight(1f).padding(vertical = 11.dp)) {
                    if (value.isEmpty()) Caption(hint)
                    inner()
                }
                if (search && value.isNotEmpty()) ReportIconButton(Glyph.Close, "清除搜索") { update("") }
            }
        })
}

@Composable
private fun HistoryRow(item: CaptureItem, selecting: Boolean, selected: Boolean, dated: Boolean, timestamp: String, open: () -> Unit, hold: () -> Unit) {
    io.github.neoruaa.glasmio.glass.GlassSurface(
        modifier = Modifier.fillMaxWidth().semantics { if (selecting) this.selected = selected },
        shape = CardShape, onClick = open, onLongClick = hold,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                RecordedAppIcon(item.packageName, 36.dp)
                Column(Modifier.weight(1f)) {
                    Txt(item.displayTitle, Type.Section, maxLines = 2)
                    Caption(if (dated) timestamp.substringAfter(' ') else timestamp)
                }
                if (item.favorite) Icon(Glyph.Star, Modifier.size(18.dp), palette.link)
                if (selecting) Txt(if (selected) "已选" else "选择", Type.Label, color = if (selected) palette.link else palette.muted)
                else Icon(Glyph.Arrow, Modifier.size(16.dp), palette.muted)
            }
            val watts = item.averageWatts.takeIf { item.powerDirection == PowerDirection.Discharging }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt("${item.averageFps.number(1) ?: "—"} FPS", Type.Label, color = palette.link)
                Txt("${watts.number(2) ?: "—"} W", Type.Label)
                Caption("${elapsedLabel(item.durationMs / 1000)}")
            }
        }
    }
}

@Composable
internal fun RecordedAppIcon(packageName: String?, size: Dp = 38.dp) {
    val context = LocalContext.current
    val live = LocalPageLive.current
    var icon by remember(packageName, context) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(packageName, context, live) {
        if (!live || icon != null) return@LaunchedEffect
        icon = packageName?.let { withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(it).toBitmap(72, 72).asImageBitmap() }.getOrNull()
        } }
    }
    Box(Modifier.size(size).surfaceMaterial(ControlShape), contentAlignment = Alignment.Center) {
        icon?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
            ?: Icon(Glyph.Pulse, Modifier.size(18.dp), palette.accent)
    }
}

@Composable
internal fun EditHistory(item: CaptureItem, close: () -> Unit, save: (String, String) -> Unit) {
    var title by rememberSaveable(item.id) { mutableStateOf(item.title) }
    var notes by rememberSaveable(item.id) { mutableStateOf(item.notes) }
    ReportDialog("名称与备注", close) {
        StatusLine(Glyph.Edit, item.label, formattedTime(item.startedAt))
        ReportField(title, "记录名称") { title = it.take(100) }
        ReportField(notes, "测试备注", maxLines = 8) { notes = it.take(3000) }
        Caption("备注 ${notes.length} / 3000")
        ReportTextButton("保存", Modifier.fillMaxWidth(), emphasized = true) { save(title, notes) }
    }
}

@Composable
internal fun ConfirmDelete(count: Int, close: () -> Unit, delete: () -> Unit) {
    DisplayModal("删除记录", onDismiss = close) { _ ->
        StatusLine(Glyph.Trash, "删除选中的 $count 条性能记录？", "删除后无法恢复。", error = true)
        ReportTextButton("确认删除", Modifier.fillMaxWidth(), emphasized = true, dangerous = true, onClick = delete)
    }
}

internal val CaptureItem.displayTitle get() = title.ifBlank { label }
internal fun coverage(valid: Int, attempts: Int) = if (attempts > 0) "$valid / $attempts · ${(100.0 * valid / attempts).number(1)}%" else "—"
private val datePattern = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
internal fun formattedTime(epochMs: Long) = datePattern.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
private fun date(input: String): LocalDate? = if (input.isBlank()) null else runCatching { LocalDate.parse(input.trim()) }.getOrNull()
