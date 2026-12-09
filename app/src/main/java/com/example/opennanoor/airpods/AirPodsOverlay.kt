package com.example.opennanoor.airpods

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.opennanoor.airpods.AirPodsState
import com.example.opennanoor.ui.theme.OpenNaNoorTheme
import com.example.opennanoor.airpods.PodsPopup

/** Draws the AirPods card in a window over other apps (needs "Display over other apps"). */
class AirPodsOverlay(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var view: ComposeView? = null
    private var owner: Owner? = null

    val isShowing get() = view != null

    private val current = mutableStateOf<AirPodsState?>(null)

    /** Refresh the numbers on a card that is already visible. */
    fun update(state: AirPodsState) {
        if (view != null) current.value = state
    }

    fun show(state: AirPodsState, durationMs: Long = 15_000) {
        if (view != null) {
            current.value = state
            return
        }
        current.value = state
        val owner = Owner().also { this.owner = it }
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                OpenNaNoorTheme {
                    current.value?.let { state ->
                        var dragY by androidx.compose.runtime.remember { mutableStateOf(0f) }
                        val animatedY by androidx.compose.animation.core.animateFloatAsState(dragY, label = "swipe")
                        var dragging by androidx.compose.runtime.remember { mutableStateOf(false) }
                        val shownY = if (dragging) dragY else animatedY
                        PodsPopup(
                            state,
                            Modifier
                                .graphicsLayer { translationY = shownY }
                                .pointerInput(Unit) {
                                    detectVerticalDragGestures(
                                        onDragStart = { dragging = true },
                                        onVerticalDrag = { change, amount ->
                                            change.consume()
                                            dragY = (dragY + amount).coerceAtLeast(0f)
                                        },
                                        onDragEnd = {
                                            dragging = false
                                            if (dragY > 120.dp.toPx()) {
                                                // Fling the card off the bottom, then close.
                                                dragY = size.height.toFloat() + 400f
                                                handler.postDelayed({ dismiss() }, 220)
                                            } else dragY = 0f
                                        },
                                        onDragCancel = { dragging = false; dragY = 0f },
                                    )
                                }
                                .clickable { openApp() }
                        )
                    }
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM }
        wm.addView(v, lp)
        view = v
        android.util.Log.d("AirPodsAssist", "overlay added to window")
        handler.postDelayed({ dismiss() }, durationMs)
    }

    /** Tap on the card: close it and open the AirPods page in the app. */
    private fun openApp() {
        dismiss()
        runCatching {
            context.startActivity(
                android.content.Intent(context, com.example.opennanoor.MainActivity::class.java)
                    .putExtra(com.example.opennanoor.MainActivity.EXTRA_OPEN_AIRPODS, true)
                    .addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        }
    }

    fun dismiss() {
        handler.removeCallbacksAndMessages(null)
        view?.let { runCatching { wm.removeView(it) } }
        view = null
        owner?.destroy()
        owner = null
    }

    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

        init {
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
