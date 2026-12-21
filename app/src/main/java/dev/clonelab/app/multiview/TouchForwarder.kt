package dev.clonelab.app.multiview

import android.graphics.Matrix
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import dev.clonelab.app.engine.CloneEngine
import dev.clonelab.app.model.CloneId
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method
import java.util.concurrent.Executors

/**
 * Sends touches and keys from a tile to the clone shown in it.
 *
 * First choice: real input injected through Shizuku (the shell may inject), tagged with the tile's display.
 * Android then treats it as a touch on that display: the clone's window gets focus (some apps wait for it),
 * the keyboard opens for its text fields, and gestures behave normally.
 * Fallback (Shizuku gone): the engine hands the event to the clone's own window inside its process.
 */
class TouchForwarder(private val engine: CloneEngine) {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "multiview-input") }

    /** Decided at each finger-down, so a gesture never switches path halfway. */
    @Volatile
    private var useShizuku = false

    /** Forwards [event], given in a tile view of [viewW]x[viewH], to the clone's display of size [spec]. */
    fun touch(id: CloneId, event: MotionEvent, viewW: Int, viewH: Int, displayId: Int, spec: DisplaySpec) {
        val copy = MotionEvent.obtain(event)
        val m = Matrix()
        m.setScale(spec.width.toFloat() / viewW.coerceAtLeast(1), spec.height.toFloat() / viewH.coerceAtLeast(1))
        copy.transform(m)
        copy.source = InputDevice.SOURCE_TOUCHSCREEN
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        executor.execute {
            try {
                if (down) useShizuku = ShizukuShell.state() == ShizukuShell.State.READY
                if (!useShizuku || !ShizukuInput.inject(copy, displayId)) {
                    engine.dispatchInput(id, displayId, copy)
                }
            } finally {
                copy.recycle()
            }
        }
    }

    /** Sends a key press (down and up), e.g. Back, to the clone on [displayId]. */
    fun key(id: CloneId, keyCode: Int, displayId: Int) {
        executor.execute {
            val now = SystemClock.uptimeMillis()
            val shizuku = ShizukuShell.state() == ShizukuShell.State.READY
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val event = KeyEvent(now, now, action, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
                if (!shizuku || !ShizukuInput.inject(event, displayId)) engine.dispatchInput(id, displayId, event)
            }
        }
    }

    fun shutdown() = executor.shutdown()

    /** IInputManager.injectInputEvent called with the shell's identity. Hidden APIs; the engine unseals them. */
    private object ShizukuInput {
        private const val TAG = "MultiViewInput"
        private const val INJECT_ASYNC = 0

        private val inputManager: Any? by lazy {
            runCatching {
                val binder: IBinder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("input"))
                Class.forName("android.hardware.input.IInputManager\$Stub")
                    .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            }.onFailure { Log.w(TAG, "IInputManager unavailable: $it") }.getOrNull()
        }

        private val injectMethod: Method? by lazy {
            runCatching {
                inputManager!!.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            }.onFailure { Log.w(TAG, "injectInputEvent unavailable: $it") }.getOrNull()
        }

        private val setDisplayId: Method? by lazy {
            runCatching { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }.getOrNull()
        }

        fun inject(event: InputEvent, displayId: Int): Boolean {
            val im = inputManager ?: return false
            val method = injectMethod ?: return false
            val setter = setDisplayId ?: return false
            return try {
                setter.invoke(event, displayId)
                method.invoke(im, event, INJECT_ASYNC) as Boolean
            } catch (t: Throwable) {
                Log.w(TAG, "Shizuku injection failed: ${t.cause ?: t}")
                false
            }
        }
    }
}
