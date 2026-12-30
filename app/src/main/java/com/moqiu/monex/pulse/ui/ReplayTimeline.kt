package com.moqiu.monex.pulse.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.recording.*
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.roundToInt

private val thumbnailWorker = Dispatchers.IO.limitedParallelism(1)

@Composable
private fun Filmstrip(uri: Uri, duration: Int, count: Int) {
    val app = LocalContext.current.applicationContext
    val images = remember(uri, count) { mutableStateMapOf<Int, Bitmap>() }
    LaunchedEffect(uri, count) {
        withContext(thumbnailWorker) {
            try {
                MediaMetadataRetriever().use { decoder ->
                    decoder.setDataSource(app, uri)
                    repeat(count) { i ->
                        ensureActive()
                        val time = (2L * i + 1) * 500 * duration / count
                        val bitmap = decoder.getScaledFrameAtTime(time,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 100) ?: return@repeat
                        withContext(Dispatchers.Main) { images[i] = bitmap }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Seeking and export remain available for clips without a decodable cover.
            }
        }
    }
    Row(Modifier.fillMaxSize().clip(ControlShape).background(palette.stroke)) {
        repeat(count) { i ->
            val cell = Modifier.weight(1f).fillMaxHeight()
            images[i]?.let { Image(it.asImageBitmap(), null, cell, contentScale = ContentScale.Crop) }
                ?: Spacer(cell)
        }
    }
}

@Composable
private fun SelectionTrack(
    uri: Uri, range: ClipRange, position: Int, left: Boolean,
    adjust: (Boolean, Int) -> Unit, seek: (Int) -> Unit,
) {
    val selection by rememberUpdatedState(range)
    val onAdjust by rememberUpdatedState(adjust)
    val onSeek by rememberUpdatedState(seek)
    val tint = palette.accent
    BoxWithConstraints(Modifier.fillMaxWidth().height(54.dp).semantics {
        contentDescription = "裁剪时间轴，拖动两端选择范围"
    }.pointerInput(uri) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val inset = 10.dp.toPx()
            val width = (size.width - inset * 2).coerceAtLeast(1f)
            val initial = selection
            fun x(ms: Int) = inset + width * ms / initial.duration
            val dx = down.position.x - x(initial.start)
            val dy = down.position.x - x(initial.end)
            val handle = minOf(abs(dx), abs(dy)) <= 22.dp.toPx()
            val start = abs(dx) <= abs(dy)
            fun drag(at: Float) {
                if (handle) {
                    val origin = if (start) initial.start else initial.end
                    onAdjust(start, origin + ((at - down.position.x) * initial.duration / width).roundToInt())
                } else onSeek(((at - inset) * initial.duration / width).roundToInt()
                    .coerceIn(initial.start, initial.end))
            }
            down.consume()
            drag(down.position.x)
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.find { it.id == down.id } ?: break
                if (!change.pressed) break
                change.consume()
                drag(change.position.x)
            }
        }
    }) {
        Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 3.dp)) {
            Filmstrip(uri, range.duration, (this@BoxWithConstraints.maxWidth / 54.dp).roundToInt().coerceIn(4, 14))
        }
        Canvas(Modifier.matchParentSize()) {
            val inset = 10.dp.toPx()
            fun x(ms: Int) = inset + (size.width - 2 * inset) * ms / range.duration
            val a = x(range.start)
            val b = x(range.end)
            val dim = Color.Black.copy(.62f)
            drawRect(dim, size = Size(a, size.height))
            drawRect(dim, Offset(b, 0f), Size(size.width - b, size.height))
            val edge = 2.dp.toPx()
            drawRect(tint, size = Size(b - a, edge), topLeft = Offset(a, 0f))
            drawRect(tint, size = Size(b - a, edge), topLeft = Offset(a, size.height - edge))
            val cursor = x(position.coerceIn(range.start, range.end))
            drawLine(Color.White, Offset(cursor, 0f), Offset(cursor, size.height), edge)
            fun handle(at: Float, active: Boolean) {
                val color = if (active) tint else Color.White
                drawRoundRect(color, Offset(at - inset * .7f, 0f), Size(inset * 1.4f, size.height),
                    androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
                drawLine(Color.Black, Offset(at, size.height * .32f), Offset(at, size.height * .68f), edge)
            }
            handle(a - 4.dp.toPx(), left)
            handle(b + 4.dp.toPx(), !left)
        }
    }
}

@Composable
internal fun TrimControls(
    uri: Uri, selection: ClipRange, position: Int, playing: Boolean, toggle: () -> Unit,
    seek: (Int) -> Unit, update: (ClipRange) -> Unit,
) {
    var left by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(selection)
    var aligning by remember { mutableStateOf(false) }
    fun adjust(start: Boolean, ms: Int) {
        left = start
        val next = selection.move(start, ms)
        update(next)
        seek(if (start) next.start else next.end)
    }
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().surfaceMaterial(LargeShape)
        .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LabelRow {
            Txt("已选 ${clipTime(selection.length)}", Type.Label)
            Caption(clipTime(position))
            val enabled = selection.start > 0 && !aligning
            Txt("起点对齐关键帧", Type.Detail, Modifier.clickable(enabled = enabled) {
                aligning = true
                scope.launch {
                    try {
                        val sync = context.previousSync(uri, selection.start)
                        if (current == selection) adjust(true, sync)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(context, "未找到可用关键帧", Toast.LENGTH_SHORT).show()
                    } finally {
                        aligning = false
                    }
                }
            }.padding(vertical = 6.dp), color = if (enabled) palette.link else palette.muted)

        }
        SelectionTrack(uri, selection, position, left, ::adjust, seek)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            ToolbarButton(if (playing) Glyph.Pause else Glyph.Play, if (playing) "暂停" else "预览", toggle)
            for (start in listOf(true, false)) {
                val time = if (start) selection.start else selection.end
                Column(Modifier.clickable { adjust(start, time) }.padding(4.dp)) {
                    Txt(if (start) "起点" else "终点", Type.Detail, color = if (start == left) palette.link else palette.muted)
                    Txt(clipTime(time), Type.Label)
                }
            }
            Row {
                for (step in listOf(-10, 10)) {
                    val title = if (step < 0) "−10" else "+10"
                    Box(Modifier.size(44.dp).semantics { contentDescription = "$title 毫秒" }
                        .clickable { adjust(left, (if (left) selection.start else selection.end) + step) },
                        contentAlignment = Alignment.Center) { Txt(title, Type.Label, color = palette.link) }
                }
            }
        }
    }
}
