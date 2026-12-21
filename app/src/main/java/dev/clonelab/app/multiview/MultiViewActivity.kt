package dev.clonelab.app.multiview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.clonelab.app.R
import dev.clonelab.app.ServiceLocator
import dev.clonelab.app.model.CloneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows 2 to 4 clones at once, each live in a tile (see [MultiViewSession]). A tile's expand button
 * makes that clone fill the screen; the grid button (here or on the floating switcher) brings the tiles
 * back. Touches on a tile go to its clone.
 */
class MultiViewActivity : AppCompatActivity() {

    private lateinit var container: FrameLayout
    private lateinit var bar: View
    private val forwarder = TouchForwarder(ServiceLocator.engine())
    private val tileViews = mutableListOf<TileView>()
    private var pendingStart: List<CloneId>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Color.BLACK)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container = FrameLayout(this)
        root.addView(container, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        bar = buildBar()
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        setContentView(root)

        // A new set of clones only on a fresh start; a recreated activity re-attaches to the session.
        if (savedInstanceState == null) pendingStart = parseClones(intent)
        if (pendingStart == null && !MultiViewSession.isActive) {
            finish()
            return
        }
        applyIntentAction(intent)

        container.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) onContainerSized(r - l, b - t)
        }
        lifecycleScope.launch {
            MultiViewSession.expanded.collect { layoutTiles() }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { watchTiles() }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val expanded = MultiViewSession.expanded.value
                val tile = expanded?.let { MultiViewSession.tiles.value.getOrNull(it) }
                if (tile != null) {
                    forwarder.key(tile.id, KeyEvent.KEYCODE_BACK, tile.displayId)
                } else {
                    // Leave the clones as they are; the switcher's grid button or Home brings them back.
                    moveTaskToBack(true)
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val clones = parseClones(intent)
        if (clones != null) {
            pendingStart = clones
            if (container.width > 0) onContainerSized(container.width, container.height)
        }
        applyIntentAction(intent)
    }

    private fun applyIntentAction(intent: Intent?) {
        if (intent?.action == ACTION_GRID) MultiViewSession.expand(null)
    }

    override fun onDestroy() {
        tileViews.forEach { it.detach() }
        forwarder.shutdown()
        super.onDestroy()
    }

    private fun onContainerSized(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val start = pendingStart
        val count = start?.size ?: MultiViewSession.tiles.value.size
        if (count < MultiViewGeometry.MIN_TILES) return
        val rects = MultiViewGeometry.tiles(count, width, height, dp(GAP_DP))
        val dpi = resources.displayMetrics.densityDpi
        if (start != null) {
            pendingStart = null
            val specs = rects.map { MultiViewGeometry.displayFor(it.copy(height = it.height - dp(HEADER_DP)), width, dpi) }
            val tiles = MultiViewSession.start(this, start, specs)
            lifecycleScope.launch {
                // One at a time: each clone's cold start is heavy, and starting 3-4 together on a phone
                // with little memory stalls the whole system. The next starts once this one shows a screen.
                for (tile in tiles) {
                    openTile(tile)
                    awaitClone(tile.displayId, STAGGER_MS)
                }
            }
        }
        buildTiles()
        layoutTiles()
    }

    private fun relaunch(tile: MultiViewSession.Tile) {
        if (tile.displayId in opening) return
        lifecycleScope.launch { openTile(tile) }
    }

    /** Displays with a start in progress: their "Open" button stays hidden until it ends. */
    private val opening = mutableSetOf<Int>()

    /** While on screen, shows each tile's "Open" button when no clone screen is on its display. */
    private suspend fun watchTiles() {
        val am = getSystemService(android.app.ActivityManager::class.java)
        while (true) {
            val withClone = withContext(Dispatchers.Default) { CloneTasks.displaysWithClone(am) }
            tileViews.forEach { view ->
                val id = view.tile.displayId
                view.setOpenVisible(withClone != null && id !in withClone && id !in opening)
            }
            kotlinx.coroutines.delay(WATCH_MS)
        }
    }

    /** Opens the clone in its tile; on Android 12+ first has Shizuku put the anchor screen on the tile's display. */
    private suspend fun openTile(tile: MultiViewSession.Tile) {
        opening += tile.displayId
        tileViews.firstOrNull { it.tile === tile }?.setOpenVisible(false)
        try {
            openTileNow(tile)
        } finally {
            // Keep "Open" hidden until the clone's first screen appears (or it clearly did not).
            lifecycleScope.launch {
                awaitClone(tile.displayId, OPEN_GRACE_MS)
                opening -= tile.displayId
            }
        }
    }

    /** Waits until a clone screen is on [displayId], at most [timeoutMs]. */
    private suspend fun awaitClone(displayId: Int, timeoutMs: Long) {
        val am = getSystemService(android.app.ActivityManager::class.java)
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            while (withContext(Dispatchers.Default) { CloneTasks.displaysWithClone(am) }?.contains(displayId) != true) {
                kotlinx.coroutines.delay(POLL_MS)
            }
        }
    }

    private suspend fun openTileNow(tile: MultiViewSession.Tile) {
        val anchors = DisplayAnchorActivity.Anchors
        if (ShizukuShell.needed && !anchors.isPresent(tile.displayId)) {
            val started = withContext(Dispatchers.IO) { ShizukuShell.startAnchor(packageName, tile.displayId) }
            if (!started || !anchors.await(tile.displayId, ANCHOR_TIMEOUT_MS)) {
                Toast.makeText(this, R.string.multiview_shizuku_failed, Toast.LENGTH_LONG).show()
                return
            }
        }
        ServiceLocator.repository(applicationContext).launchOnDisplay(tile.id, tile.displayId).onFailure {
            Toast.makeText(this, getString(R.string.multiview_launch_failed, labelOf(tile.id)), Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildTiles() {
        val tiles = MultiViewSession.tiles.value
        if (tileViews.size == tiles.size && tileViews.indices.all { tileViews[it].tile === tiles[it] }) return
        tileViews.forEach { it.detach() }
        container.removeAllViews()
        tileViews.clear()
        tiles.forEachIndexed { i, tile ->
            val view = TileView(this, i, tile)
            tileViews += view
            container.addView(view)
        }
    }

    /** Places the tiles for the grid, or the expanded one over the whole area (the others keep running beneath). */
    private fun layoutTiles() {
        val width = container.width
        val height = container.height
        if (width <= 0 || height <= 0 || tileViews.isEmpty()) return
        val rects = MultiViewGeometry.tiles(tileViews.size, width, height, dp(GAP_DP))
        val dpi = resources.displayMetrics.densityDpi
        val expanded = MultiViewSession.expanded.value
        tileViews.forEachIndexed { i, view ->
            val full = i == expanded
            val rect = if (full) TileRect(0, 0, width, height) else rects[i]
            view.layoutParams = FrameLayout.LayoutParams(rect.width, rect.height).apply {
                leftMargin = rect.left
                topMargin = rect.top
            }
            view.elevation = if (full) 10f else 0f
            view.setExpanded(full)
            view.applySpec(rect, width, dpi)
        }
        bar.visibility = if (expanded == null) View.VISIBLE else View.GONE
    }

    private fun buildBar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF1E1E1E.toInt())
            setPadding(dp(12), 0, dp(4), 0)
        }
        row.addView(TextView(this).apply {
            setText(R.string.multiview_title)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            setText(R.string.multiview_end)
            setTextColor(0xFFFF8A80.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = selectable()
            setOnClickListener {
                MultiViewSession.end(this@MultiViewActivity)
                finish()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return row
    }

    private fun selectable() = TypedValue().let {
        theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        getDrawable(it.resourceId)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    /** One clone: its display drawn in a TextureView, under a slim header with its name and a button. */
    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private inner class TileView(context: Context, private val index: Int, val tile: MultiViewSession.Tile) :
        LinearLayout(context), TextureView.SurfaceTextureListener {

        private val texture = TextureView(context)
        private val button = ImageButton(context)
        private val openButton = com.google.android.material.button.MaterialButton(context).apply { visibility = View.GONE }
        private var surface: Surface? = null
        private var texSurface: SurfaceTexture? = null

        init {
            orientation = VERTICAL
            setBackgroundColor(0xFF2A2A2A.toInt())
            val header = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, 0, 0)
            }
            header.addView(TextView(context).apply {
                // Tapping the name opens the clone in the tile again (after a failed start or a closed screen).
                setOnClickListener { relaunch(tile) }
                text = labelOf(tile.id)
                setTextColor(0xE6FFFFFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
            }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            button.background = selectable()
            button.setColorFilter(Color.WHITE)
            button.setOnClickListener {
                MultiViewSession.expand(if (MultiViewSession.expanded.value == index) null else index)
            }
            header.addView(button, LayoutParams(dp(HEADER_DP), dp(HEADER_DP)))
            addView(header, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(HEADER_DP)))
            // The clone's screen, with an "Open" button over it while the tile shows no clone.
            val body = FrameLayout(context)
            body.addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            openButton.setText(R.string.multiview_open)
            openButton.setTextColor(Color.WHITE)
            openButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            openButton.setPadding(dp(28), dp(10), dp(28), dp(10))
            openButton.setOnClickListener { relaunch(tile) }
            body.addView(openButton, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
            ))
            addView(body, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            texture.surfaceTextureListener = this
            texture.setOnTouchListener { v, event ->
                forwarder.touch(tile.id, event, v.width, v.height, tile.displayId, tile.spec)
                true
            }
        }

        /** Shows "Open" while the tile has no clone screen; while a start runs the button stays hidden. */
        fun setOpenVisible(show: Boolean) {
            openButton.visibility = if (show) View.VISIBLE else View.GONE
        }

        fun setExpanded(expanded: Boolean) {
            button.setImageResource(if (expanded) R.drawable.ic_multiview_grid else R.drawable.ic_multiview_expand)
            button.contentDescription = getString(if (expanded) R.string.multiview_show_grid else R.string.multiview_expand)
        }

        /** The display gets the part of [rect] under the header, at the width of the screen area. */
        fun applySpec(rect: TileRect, screenWidth: Int, dpi: Int) {
            val spec = MultiViewGeometry.displayFor(
                TileRect(0, 0, rect.width, rect.height - dp(HEADER_DP)), screenWidth, dpi,
            )
            MultiViewSession.resize(index, spec)
            texSurface?.setDefaultBufferSize(spec.width, spec.height)
        }

        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
            texSurface = st
            st.setDefaultBufferSize(tile.spec.width, tile.spec.height)
            surface = Surface(st).also { MultiViewSession.setSurface(index, it) }
        }

        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
            st.setDefaultBufferSize(tile.spec.width, tile.spec.height)
        }

        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            detach()
            return true
        }

        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

        fun detach() {
            if (surface != null && MultiViewSession.tiles.value.getOrNull(index) === tile) {
                MultiViewSession.setSurface(index, null)
            }
            surface?.release()
            surface = null
            texSurface = null
        }
    }

    private fun labelOf(id: CloneId): String {
        val record = ServiceLocator.store(this).get(id) ?: return id.packageName
        return dev.clonelab.app.ui.AppVisuals.label(record)
    }

    companion object {
        private const val EXTRA_CLONES = "dev.clonelab.app.multiview.CLONES"
        const val ACTION_GRID = "dev.clonelab.app.multiview.GRID"
        private const val GAP_DP = 2
        private const val HEADER_DP = 28
        private const val ANCHOR_TIMEOUT_MS = 5_000L
        private const val WATCH_MS = 1_000L
        private const val OPEN_GRACE_MS = 8_000L
        private const val STAGGER_MS = 6_000L
        private const val POLL_MS = 300L

        /** Whether this phone can host clones in private displays (Android 10+: one resumed app per display). */
        val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        fun start(context: Context, clones: List<CloneId>) {
            context.startActivity(
                Intent(context, MultiViewActivity::class.java)
                    .putStringArrayListExtra(EXTRA_CLONES, ArrayList(clones.map { "${it.userId}:${it.packageName}" }))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        /** Back to the grid of the running multi-view. */
        fun showGrid(context: Context) {
            context.startActivity(
                Intent(context, MultiViewActivity::class.java).setAction(ACTION_GRID)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        }

        private fun parseClones(intent: Intent?): List<CloneId>? {
            val raw = intent?.getStringArrayListExtra(EXTRA_CLONES) ?: return null
            val ids = raw.mapNotNull { s ->
                val i = s.indexOf(':')
                if (i <= 0) null else s.substring(0, i).toIntOrNull()?.let { CloneId(s.substring(i + 1), it) }
            }.distinct().take(MultiViewGeometry.MAX_TILES)
            return ids.takeIf { it.size >= MultiViewGeometry.MIN_TILES }
        }
    }
}
