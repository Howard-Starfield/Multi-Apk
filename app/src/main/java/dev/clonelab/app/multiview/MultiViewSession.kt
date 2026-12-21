package dev.clonelab.app.multiview

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Surface
import dev.clonelab.app.model.CloneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The running multi-view: the chosen clones, each shown in a private [VirtualDisplay] CloneLab owns.
 * Main process, main thread only. Outlives [MultiViewActivity] so leaving the screen does not lose the
 * clones' screens: Android destroys a private display's activities when the display is released, so the
 * displays live until [end]. A display without a surface is off, and its clone is stopped like any app in
 * the background.
 */
object MultiViewSession {

    class Tile(val id: CloneId, val display: VirtualDisplay, var spec: DisplaySpec) {
        val displayId: Int get() = display.display.displayId
    }

    private val _tiles = MutableStateFlow<List<Tile>>(emptyList())
    val tiles: StateFlow<List<Tile>> = _tiles.asStateFlow()

    /** Index of the tile shown full screen, or null for the grid. */
    private val _expanded = MutableStateFlow<Int?>(null)
    val expanded: StateFlow<Int?> = _expanded.asStateFlow()

    val isActive: Boolean get() = _tiles.value.isNotEmpty()

    fun contains(id: CloneId): Boolean = _tiles.value.any { it.id == id }

    fun ownsDisplay(displayId: Int): Boolean = _tiles.value.any { it.displayId == displayId }

    /** Creates one private display per clone. Any running session is ended first. */
    fun start(context: Context, clones: List<CloneId>, specs: List<DisplaySpec>): List<Tile> {
        end(context)
        val dm = context.getSystemService(DisplayManager::class.java)
        val tiles = clones.zip(specs).mapIndexed { i, (id, spec) ->
            // No flags: private (only we may show content on it) and not mirrored anywhere.
            val display = dm.createVirtualDisplay(
                "CloneLab multi-view ${i + 1}", spec.width, spec.height, spec.densityDpi, null, FLAG_SUPPORTS_TOUCH,
            )
            Tile(id, display, spec)
        }
        _tiles.value = tiles
        _expanded.value = null
        return tiles
    }

    fun setSurface(index: Int, surface: Surface?) {
        _tiles.value.getOrNull(index)?.display?.surface = surface
    }

    fun resize(index: Int, spec: DisplaySpec) {
        val tile = _tiles.value.getOrNull(index) ?: return
        if (tile.spec == spec) return
        tile.display.resize(spec.width, spec.height, spec.densityDpi)
        tile.spec = spec
    }

    fun expand(index: Int?) {
        _expanded.value = index?.takeIf { it in _tiles.value.indices }
    }

    /** Releases the displays; Android closes the clones' screens on them. The clones' processes are left alone. */
    fun end(context: Context) {
        val tiles = _tiles.value
        if (tiles.isEmpty()) return
        _tiles.value = emptyList()
        _expanded.value = null
        val engine = dev.clonelab.app.ServiceLocator.engine()
        Thread {
            tiles.forEach { engine.clearLaunchDisplay(it.id) }
        }.start()
        tiles.forEach {
            DisplayAnchorActivity.Anchors.forget(it.displayId)
            runCatching { it.display.release() }
        }
    }

    /** Hidden DisplayManager.VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH: the display takes touch input. */
    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
}
