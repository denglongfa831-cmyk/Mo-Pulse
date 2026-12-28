package com.moqiu.monex.pulse.ui

import android.content.Intent
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.moqiu.monex.pulse.monitor.elapsedLabel
import com.moqiu.monex.pulse.recording.*
import io.github.neoruaa.glasmio.scaffold.GlasmioPinnedPage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import java.text.SimpleDateFormat
import java.util.*

private val thumbnails = object : LruCache<ReplayItem, Bitmap>(6 * 1024 * 1024) {
    override fun sizeOf(key: ReplayItem, value: Bitmap) = value.allocationByteCount
}
private val decoder = Dispatchers.IO.limitedParallelism(2)

@Composable
private fun library(recent: Boolean): List<ReplayItem>? {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val live = LocalPageLive.current
    return produceState<List<ReplayItem>?>(null, live, lifecycle, recent) {
        if (live) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            app.videoChanges().collectLatest {
                if (value != null) delay(180)
                value = withContext(Dispatchers.IO) { runCatching { app.replays(recent) }.getOrDefault(emptyList()) }
            }
        }
    }.value
}

@Composable
private fun ReplayCard(item: ReplayItem, recent: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val cover by produceState(thumbnails.get(item), item) {
        if (value == null) value = withContext(decoder) {
            thumbnails.get(item) ?: runCatching {
                context.contentResolver.loadThumbnail(item.uri, Size(480, 270), null).also { thumbnails.put(item, it) }
            }.getOrNull()
        }
    }
    val label by produceState<String?>(null, item.pkg) {
        val pkg = item.pkg ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationInfo(pkg, 0).loadLabel(context.packageManager).toString() }.getOrNull()
        }
    }
    val time = remember(item, recent) {
        SimpleDateFormat(if (recent) "MM月dd日 HH:mm" else "HH:mm", Locale.getDefault()).format(Date(item.saved))
    }
    Column(modifier.clip(CardShape).surfaceMaterial().clickable {
        context.startActivity(Intent(context, ReplayPlayer::class.java).setData(item.uri))
    }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(CardShape).background(Color(0xff222733))) {
            cover?.let { Image(it.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.54f)))))
            Icon(Glyph.Play, Modifier.align(Alignment.Center).size(26.dp), Color.White)
            if (item.duration > 0) Txt(elapsedLabel((item.duration + 500) / 1000), Type.Detail,
                Modifier.align(Alignment.BottomEnd).padding(horizontal = 9.dp, vertical = 5.dp), Color.White)
        }
        Column(Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
            label?.let { Txt(it, Type.Label, maxLines = 1) }
            Txt(time, Type.Detail, color = palette.muted, maxLines = 1)
        }
    }
}

@Composable
internal fun RecentReplays(open: () -> Unit) {
    val items = library(true)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt("最近回放", Type.Section, Modifier.weight(1f))
            ReportTextButton("全部回放", onClick = open)
        }
        if (items?.isEmpty() == true) Caption("暂无回放")
        if (!items.isNullOrEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.uri.toString() }) { ReplayCard(it, true, Modifier.width(178.dp)) }
        }
    }
}

@Composable
internal fun ReplayGrid(scroll: ScrollState, bottom: Dp, back: () -> Unit) {
    val items = library(false)
    val colors = palette
    val groups = remember(items) {
        val date = SimpleDateFormat("yyyy年M月d日", Locale.getDefault())
        items.orEmpty().groupBy { date.format(Date(it.saved)) }
    }
    GlasmioPinnedPage(
        title = "全部回放", scrollBarState = scroll, bottomPadding = bottom,
        backgroundColor = colors.background, backgroundBrush = remember(colors) { colors.wallpaper() },
        onNavigateBack = back, navigateBackContentDescription = "返回",
        collapseProgressProvider = null, topBarBlurProgressProvider = { 1f },
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) { insets ->
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Rhythm.page, end = Rhythm.page,
                top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding() + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (items?.isEmpty() == true) item(span = { GridItemSpan(maxLineSpan) }) { Caption("暂无回放") }
            groups.forEach { (date, clips) ->
                item(key = date, span = { GridItemSpan(maxLineSpan) }) {
                    Txt(date, Type.Section, Modifier.padding(top = 10.dp))
                }
                items(clips, key = { it.uri.toString() }) { ReplayCard(it, false) }
            }
        }
    }
}
