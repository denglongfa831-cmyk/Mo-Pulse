package com.moqiu.monex.pulse.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.moqiu.monex.pulse.display.DisplaySession
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.ui.QuickPanel

/** One main-thread owner per attachment. The overlay never owns monitoring or recording. */
internal class QuickWindow(
    private val context: Context,
    private val record: (Long?, String?) -> Unit,
) {
    private var active: Attachment? = null

    fun show() {
        active?.let { it.visible.value = true; return }
        runCatching {
            val display = requireNotNull(context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
            val window = context.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val attachment = Attachment(window)
            active = attachment
            attachment.mount()
        }.onFailure {
            close()
            MonitorDiagnostics.event("quick/window", it.javaClass.simpleName)
            Toast.makeText(context, "无法显示快捷控制，请检查悬浮窗权限", Toast.LENGTH_SHORT).show()
        }
    }

    fun close() {
        val previous = active ?: return
        active = null
        previous.release()
    }

    private inner class Attachment(window: Context) : SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = saved.savedStateRegistry
        private val manager = window.getSystemService(WindowManager::class.java)
        val visible = mutableStateOf(true)
        private val root = object : FrameLayout(window) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    visible.value = false
                    return true
                }
                return super.dispatchTouchEvent(event)
            }

            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                if (active === this@Attachment) close()
            }
        }
        private val compose = ComposeView(window)
        private val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = close()
        }

        fun mount() {
            saved.performAttach()
            saved.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
            root.setViewTreeLifecycleOwner(this)
            root.setViewTreeSavedStateRegistryOwner(this)
            root.addView(compose, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            val session = DisplaySession.get(context)
            if (session.preferences.state.value.mode == WorkMode.Root) session.permissions.authorize(WorkMode.Root)
            compose.setContent {
                QuickPanel(session, visible.value, record,
                    dismiss = { visible.value = false },
                    finished = { if (active === this && !visible.value) close() })
            }
            val params = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                LayoutParams.TYPE_APPLICATION_OVERLAY,
                LayoutParams.FLAG_HARDWARE_ACCELERATED or LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.CENTER
                title = "MoPulse Quick"
                windowAnimations = 0
            }
            context.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
            manager.addView(root, params)
        }

        fun release() {
            runCatching { context.unregisterReceiver(screen) }
            runCatching { manager.removeViewImmediate(root) }
            compose.disposeComposition()
            if (lifecycle.currentState != Lifecycle.State.INITIALIZED) lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }
}
