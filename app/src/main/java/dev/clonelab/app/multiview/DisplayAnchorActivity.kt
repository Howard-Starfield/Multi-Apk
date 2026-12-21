package dev.clonelab.app.multiview

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.View
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An empty CloneLab screen on a multi-view display. Android 12+ only lets an app open activities on its own
 * private display once one of its activities is already there, and only the shell may put the first one
 * there; Shizuku starts this one. It stays underneath the clone.
 */
class DisplayAnchorActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val displayId = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            display?.displayId ?: -1
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.displayId
        }
        // Only for our own multi-view displays; started anywhere else, do nothing.
        if (!MultiViewSession.ownsDisplay(displayId)) {
            finish()
            return
        }
        // Plain black: the tile's own "Open" button sits over it when no clone is shown.
        setContentView(View(this).apply { setBackgroundColor(Color.BLACK) })
        Anchors.onPresent(displayId)
    }

    @Deprecated("Back is ignored")
    @Suppress("MissingSuperCall")
    override fun onBackPressed() {
        // Leaving the anchor would let Android refuse the clone's next start on this display.
    }

    /** Waits for an anchor to appear on a display. Main process. */
    object Anchors {
        private val waiting = mutableMapOf<Int, CompletableDeferred<Unit>>()
        private val present = mutableSetOf<Int>()

        @Synchronized
        fun onPresent(displayId: Int) {
            present += displayId
            waiting.remove(displayId)?.complete(Unit)
        }

        @Synchronized
        fun isPresent(displayId: Int) = displayId in present

        @Synchronized
        fun forget(displayId: Int) {
            present -= displayId
            waiting.remove(displayId)?.cancel()
        }

        suspend fun await(displayId: Int, timeoutMs: Long): Boolean {
            val deferred = synchronized(this) {
                if (displayId in present) return true
                waiting.getOrPut(displayId) { CompletableDeferred() }
            }
            return withTimeoutOrNull(timeoutMs) { deferred.await() } != null
        }
    }
}
