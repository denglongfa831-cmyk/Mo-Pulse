package com.moqiu.monex.pulse.monitor

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.pow
import kotlin.math.roundToInt

internal fun passThroughOpacity(maximum: Float, overlappingWindows: Int): Float =
    (1f - (1f - maximum.coerceIn(0f, 1f)).pow(1f / overlappingWindows.coerceAtLeast(1)) - .004f).coerceIn(0f, 1f)

internal fun miniAnchorOffset(anchor: MiniAnchor, freeWidth: Int): Int = when (anchor) {
    MiniAnchor.Left -> 0
    MiniAnchor.Center -> freeWidth / 2
    MiniAnchor.Right -> freeWidth
}

internal fun miniCoordinates(position: MiniPosition, width: Int, height: Int, density: Float): Pair<Int, Int> =
    (miniAnchorOffset(position.anchor, width) + (position.x * density).roundToInt()).coerceIn(0, width) to
        (position.y * density).roundToInt().coerceIn(0, height)

/** Reconciles saved IDs with native windows. UI toggles never create a second collection service. */
internal class HudWindows(private val context: Context, private val prefs: OverlayPreferences, private val record: () -> Unit) {
    private val windows = mutableMapOf<HudPreset, MonitorOverlay>()

    fun reconcile(state: MonitorState, chart: List<MonitorSample>, capture: CaptureState, suppressed: Boolean, force: Boolean) {
        val permission = Settings.canDrawOverlays(context)
        val game = com.moqiu.monex.pulse.recording.GameProfiles.run { all.value[active.value] }
        val saved = prefs.state.value
        val profiles = if (game?.hud == true && saved.values.none(HudProfile::visible))
            saved + (HudPreset.Numbers to saved.getValue(HudPreset.Numbers).copy(enabled = true, hidden = false))
        else saved
        if (windows.isEmpty() && (!state.running || !permission || suppressed || profiles.values.none(HudProfile::visible))) {
            val current = MonitorRuntime.windows.value
            if (current.allowed != permission || current.suppressed != suppressed || current.mounted.isNotEmpty()) {
                MonitorRuntime.hudStatus(HudStatus(permission, suppressed = suppressed))
            }
            return
        }
        val desired = if (state.running && permission && !suppressed) profiles.filterValues(HudProfile::visible)
            .mapValues { (_, profile) -> profile.copy(options = profile.options.adapted()) }
            .filterValues { it.options.enabled.isNotEmpty() || it.options.charts.isNotEmpty() || it.options.recordControl }
            else emptyMap()
        val removed = windows.filterKeys { it !in desired }.keys.toList()
        removed.forEach { id -> if (windows[id]?.close() != false) windows.remove(id) }
        val passCount = desired.values.count { it.options.passThrough } + windows.keys.count { it !in desired }
        for ((id, profile) in desired) {
            val window = windows[id] ?: runCatching { MonitorOverlay(context, prefs, id, record) }
                .onFailure { MonitorDiagnostics.event("hud/$id", "构建窗口失败 ${it.javaClass.simpleName}", 5000) }
                .getOrNull()?.also { windows[id] = it } ?: continue
            window.update(state, chart, capture, profile.options, passCount, force)
        }
        MonitorRuntime.hudStatus(HudStatus(permission, windows.filterValues { it.visible }.keys.toSet(), suppressed))
    }

    fun close() {
        windows.values.forEach { it.close() }
        windows.clear()
        MonitorRuntime.hudStatus(HudStatus(Settings.canDrawOverlays(context)))
    }
}

private class MonitorOverlay(
    private val context: Context,
    private val preferences: OverlayPreferences,
    private val id: HudPreset,
    private val record: () -> Unit,
) {
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val display = requireNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))
    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val manager = windowContext.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var view: HudContent? = null
    private var params: WindowManager.LayoutParams? = null
    private var releasing = false
    private var listening = false
    private var dragging = false
    private var boundsChanged = true
    private var painted: OverlayOptions? = null
    private var lastDraw = 0L
    private var lastApp: ForegroundApp? = null
    private var hadFps = false
    private var safe = Rect()
    private val miniature = id == HudPreset.Mini
    private val landscape get() = safe.width() > safe.height()
    private var dragLandscape = false
    val visible get() = view != null && !releasing

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) boundsChanged = true }
    }

    private fun dp(value: Float) = (value * windowContext.resources.displayMetrics.density).roundToInt()

    fun update(
        state: MonitorState, chart: List<MonitorSample>, capture: CaptureState,
        settings: OverlayOptions, passCount: Int, forced: Boolean,
    ) {
        if (releasing && !close()) return
        releasing = false
        runCatching {
            val changed = painted != settings
            val oldSafe = if (miniature) Rect(safe) else null
            if (miniature) setBounds()
            val adjust = view == null || forced || changed || boundsChanged || (oldSafe != null && oldSafe != safe)
            if (adjust) {
                setBounds()
                if (dragging && dragLandscape != landscape) dragging = false
                boundsChanged = false
            }
            val item = view ?: attach()
            val layout = checkNotNull(params)
            val alpha = if (settings.passThrough && Build.VERSION.SDK_INT >= 31) {
                val maximum = windowContext.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
                passThroughOpacity(maximum, passCount)
            } else 1f
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                (if (settings.passThrough) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
            val flagChange = layout.flags != flags || layout.alpha != alpha
            layout.flags = flags
            layout.alpha = alpha
            if (adjust) {
                val width = dp(settings.width * settings.size / 100f).coerceIn(1, safe.width().coerceAtLeast(1))
                layout.width = if (miniature) WindowManager.LayoutParams.WRAP_CONTENT else width
                item.style(id, settings, if (miniature) safe.width() else width, safe.height(), false)
                painted = settings
            }
            if ((adjust || flagChange) && !dragging) place(settings)
            val now = elapsedMs()
            val hasFps = state.frames.stats.liveFps != null
            if (adjust || lastApp != state.frames.target || hasFps != hadFps ||
                now - lastDraw >= settings.period * 1000L || capture.active != lastCapture) {
                lastApp = state.frames.target
                hadFps = hasFps
                item.render(state, if (settings.charts.isEmpty()) emptyList() else chart, capture)
                lastDraw = now
                lastCapture = capture.active
            }
        }.onFailure {
            MonitorDiagnostics.event("hud/$id", "窗口更新失败 ${it.javaClass.simpleName} ${it.message.orEmpty()}", 5000)
            close()
        }
    }

    private var lastCapture = false

    private fun setBounds() {
        val metrics = manager.currentWindowMetrics
        val insets = if (miniature) view?.rootWindowInsets ?: metrics.windowInsets else metrics.windowInsets
        val cutout = android.graphics.Insets.max(
            metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout()),
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout()),
        )
        val bars = if (miniature) insets.getInsets(WindowInsets.Type.systemBars())
            else insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val inset = android.graphics.Insets.max(cutout, bars)
        safe = Rect(metrics.bounds.left + inset.left, metrics.bounds.top + inset.top,
            metrics.bounds.right - inset.right, metrics.bounds.bottom - inset.bottom)
    }

    private fun attach(): HudContent {
        val item = HudContent(windowContext)
        val layout = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            title = "MoPulse · ${id.name}"
            fitInsetsTypes = 0
            if (miniature) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            x = safe.left
            y = safe.top
        }
        item.actions = HudActions(lock = {
            preferences.options(id) { it.copy(locked = !it.locked, passThrough = false) }
        }, hide = {
            preferences.update(id) { it.copy(hidden = true) }
        }, close = {
            preferences.update(id) { it.copy(enabled = false, hidden = false) }
        }, record = record)
        if (miniature) item.miniLine.setOnTouchListener(drag(item))
        else {
            item.dragHandle.setOnLongClickListener { item.toggleMenu(); true }
            item.dragHandle.setOnTouchListener(drag(item))
        }
        item.addOnLayoutChangeListener { _, l,t,r,b,ol,ot,oright,ob ->
            if (!dragging && (r-l != oright-ol || b-t != ob-ot)) handler.post {
                if (view === item && !releasing && !dragging) runCatching { place(preferences.profile(id).options) }
            }
        }
        view = item
        params = layout
        manager.addView(item, layout)
        displayManager.registerDisplayListener(listener, handler)
        listening = true
        return item
    }

    private fun room(content: HudContent) =
        (safe.width() - (params?.width ?: content.width).coerceAtLeast(content.width)).coerceAtLeast(0) to
            (safe.height() - content.height).coerceAtLeast(0)

    private fun place(options: OverlayOptions) {
        val item = view ?: return
        val layout = params ?: return
        val (dx, dy) = room(item)
        val (x, y) = if (miniature) miniCoordinates(options.miniPosition(landscape), dx, dy,
            windowContext.resources.displayMetrics.density) else options.position(landscape).let { (px, py) ->
                (dx * px).roundToInt() to (dy * py).roundToInt()
            }
        layout.x = safe.left + x
        layout.y = safe.top + y
        manager.updateViewLayout(item, layout)
    }

    private fun drag(content: HudContent): android.view.View.OnTouchListener {
        var firstX = 0f
        var firstY = 0f
        var x = 0
        var y = 0
        val detector = GestureDetector(windowContext, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                val layout = params ?: return false
                firstX = e.rawX
                firstY = e.rawY
                x = layout.x
                y = layout.y
                dragging = false
                dragLandscape = landscape
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!miniature && !dragging) content.dragHandle.performLongClick()
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                val layout = params ?: return false
                if (preferences.profile(id).options.locked || dragLandscape != landscape) return true
                val (dx, dy) = room(content)
                dragging = true
                layout.x = (x + e2.rawX - firstX).roundToInt().coerceIn(safe.left, safe.left + dx)
                layout.y = (y + e2.rawY - firstY).roundToInt().coerceIn(safe.top, safe.top + dy)
                runCatching { manager.updateViewLayout(content, layout) }.onFailure { close() }
                return true
            }
        })
        return android.view.View.OnTouchListener { _, event ->
            detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val layout = params
                if (dragging && layout != null && dragLandscape == landscape) {
                    val (dx, dy) = room(content)
                    val px = if (dx == 0) 0f else (layout.x - safe.left).toFloat() / dx
                    val py = if (dy == 0) 0f else (layout.y - safe.top).toFloat() / dy
                    dragging = false
                    preferences.options(id) { options ->
                        if (miniature) {
                            val current = options.miniPosition(landscape)
                            val density = windowContext.resources.displayMetrics.density
                            options.withMiniPosition(landscape, current.copy(
                                x = ((layout.x - safe.left - miniAnchorOffset(current.anchor, dx)) / density).roundToInt(),
                                y = ((layout.y - safe.top) / density).roundToInt(),
                            ))
                        } else options.withPosition(landscape, if (!options.snap) px else if (px < .5f) 0f else 1f, py)
                    }
                    runCatching { place(preferences.profile(id).options) }
                }
                dragging = false
            }
            true
        }
    }

    fun close(): Boolean {
        releasing = true
        if (listening) {
            runCatching { displayManager.unregisterDisplayListener(listener) }
            listening = false
        }
        view?.let { item ->
            if (runCatching { manager.removeViewImmediate(item) }.isFailure && item.isAttachedToWindow) {
                runCatching { manager.removeView(item) }
                if (item.isAttachedToWindow) return false
            }
        }
        handler.removeCallbacksAndMessages(null)
        view = null
        params = null
        painted = null
        lastDraw = 0
        dragging = false
        return true
    }
}
